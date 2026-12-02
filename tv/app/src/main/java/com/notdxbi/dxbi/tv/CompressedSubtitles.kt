package com.notdxbi.dxbi.tv

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Some MKV files keep a subtitle track zlib-compressed (ContentCompAlgo 0: mkvmerge does it for picture
 * subtitles, and some release groups for every subtitle track). Media3's MKV reader only knows the
 * other kind (header stripping) and turned the whole file down at once, "ContentCompAlgo 0 not
 * supported", the video with it. For a subtitle track the compression is now let through, and each of
 * its blocks is unpacked as it comes off the file, before Media3's reader sees it: to the reader the
 * track is an ordinary one. (Not where the lines are read, later: the reader cuts a text line at its
 * first zero byte, and packed data is full of them.) Compressed video or sound is still turned down.
 */
@OptIn(UnstableApi::class)
class MkvExtractors(private val inner: DefaultExtractorsFactory = DefaultExtractorsFactory()) : ExtractorsFactory {
    private var parsers: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcoding = true

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        parsers = subtitleParserFactory
        inner.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        transcoding = textTrackTranscodingEnabled
        inner.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> = swap(inner.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        swap(inner.createExtractors(uri, responseHeaders))

    // (Media3's own MKV reader is swapped for one that unpacks a compressed subtitle track, set up as
    // Media3 sets up its own: subtitles read as the file loads, unless that's switched off)
    private fun swap(all: Array<Extractor>): Array<Extractor> = Array(all.size) { i ->
        if (all[i] is MatroskaExtractor) ZlibSubtitlesMkv(parsers, if (transcoding) 0 else MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA) else all[i]
    }
}

@OptIn(UnstableApi::class)
private class ZlibSubtitlesMkv(parsers: SubtitleParser.Factory, flags: Int) : MatroskaExtractor(parsers, flags) {
    // The track being described (a TrackEntry), and the tracks found to be zlib-compressed subtitles
    private var number = -1
    private var type = -1
    private var compressed = false
    private var algorithm = ZLIB
    private val zlibTracks = HashSet<Int>()

    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
        when (id) {
            TRACK_ENTRY -> { number = -1; type = -1; compressed = false; algorithm = ZLIB }
            // (zlib is what a ContentCompression means when it doesn't name its algorithm)
            CONTENT_COMPRESSION -> { compressed = true; algorithm = ZLIB }
        }
        super.startMasterElement(id, contentPosition, contentSize)
    }

    override fun integerElement(id: Int, value: Long) {
        when (id) {
            TRACK_NUMBER -> number = value.toInt()
            TRACK_TYPE -> type = value.toInt()
            CONTENT_COMPRESSION_ALGORITHM -> {
                algorithm = value
                // (Media3 turns the file down here: a subtitle track's zlib is ours to unpack)
                if (value == ZLIB && type == SUBTITLE) return
            }
        }
        super.integerElement(id, value)
    }

    override fun endMasterElement(id: Int) {
        if (id == TRACK_ENTRY && compressed && algorithm == ZLIB && type == SUBTITLE && number >= 0) {
            if (zlibTracks.add(number)) Diary.note("subtitles: track $number is kept compressed in the file (zlib), unpacked as it's read")
        }
        super.endMasterElement(id)
    }

    // A block of a compressed subtitle track: read whole, its one frame unpacked, and handed on as the
    // block it would have been uncompressed. (Nothing is kept between calls: a read that fails part
    // way is started again from the block's beginning, as the reader starts any element again.)
    override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
        if ((id != SIMPLE_BLOCK && id != BLOCK) || zlibTracks.isEmpty() || contentSize < 4 || contentSize > MAX_BLOCK) {
            super.binaryElement(id, contentSize, input)
            return
        }
        // (a block starts with its track's number: one byte for tracks up to 126, two up to 16382)
        val head = ByteArray(2)
        input.peekFully(head, 0, 2)
        input.resetPeekPosition()
        val first = head[0].toInt() and 0xFF
        val track: Int
        val numberLength: Int
        when {
            first and 0x80 != 0 -> { track = first and 0x7F; numberLength = 1 }
            first and 0x40 != 0 -> { track = ((first and 0x3F) shl 8) or (head[1].toInt() and 0xFF); numberLength = 2 }
            else -> { track = -1; numberLength = 0 }
        }
        if (track !in zlibTracks) {
            super.binaryElement(id, contentSize, input)
            return
        }
        val block = ByteArray(contentSize)
        input.readFully(block, 0, contentSize)
        // (after the number: two bytes of time and one of flags; frames laced together aren't unpacked)
        val header = numberLength + 3
        val laced = block[header - 1].toInt() and 0x06 != 0
        val unpacked = if (laced || contentSize <= header) null else Zlib.inflate(block, header, contentSize - header)
        val whole = if (unpacked == null) block else block.copyOf(header) + unpacked
        super.binaryElement(id, whole.size, DefaultExtractorInput(Bytes(whole), 0, whole.size.toLong()))
    }

    private class Bytes(private val data: ByteArray) : DataReader {
        private var at = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= data.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, data.size - at)
            System.arraycopy(data, at, buffer, offset, n)
            at += n
            return n
        }
    }

    private companion object {
        // (Matroska's element IDs and values)
        const val TRACK_ENTRY = 0xAE
        const val TRACK_NUMBER = 0xD7
        const val TRACK_TYPE = 0x83
        const val CONTENT_COMPRESSION = 0x5034
        const val CONTENT_COMPRESSION_ALGORITHM = 0x4254
        const val SIMPLE_BLOCK = 0xA3
        const val BLOCK = 0xA1
        const val ZLIB = 0L
        const val SUBTITLE = 17
        // (a subtitle block is a line of text or a picture: nothing near this size)
        const val MAX_BLOCK = 4 shl 20
    }
}

internal object Zlib {
    private const val MAX = 16 shl 20

    /** What whole zlib data unpacks to, or null when it isn't that (zlib checks its own sum) */
    fun inflate(data: ByteArray, offset: Int, length: Int): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data, offset, length)
            val out = ByteArrayOutputStream(length * 4)
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, n)
                if (out.size() > MAX) return null
            }
            out.toByteArray()
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }
}
