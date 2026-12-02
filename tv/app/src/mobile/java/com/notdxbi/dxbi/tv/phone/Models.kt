package com.notdxbi.dxbi.tv.phone

import org.json.JSONArray
import org.json.JSONObject

// What the native screens show, read from the JSON dxbi-engine.js sends (see its views)

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }

/** A string that's really there: null for missing, JSON null and "" */
fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

data class Title(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val wide: Boolean = false,
    val year: String? = null,
    val runtime: String? = null,
    val imdb: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val inLibrary: Boolean = false,
    val watched: Boolean = false,
    val trailer: String? = null,
    /** Scores a list brought with it (Discover anime: MyAnimeList, AniList, Kitsu), shown on the poster */
    val badges: List<Badge> = emptyList(),
) {
    /** Art for a card: the poster, or for titles without one the backdrop */
    val art: String? get() = poster ?: background ?: if (id.startsWith("tt")) "https://images.metahub.space/poster/small/$id/img" else null
    val backdrop: String? get() = background ?: if (id.startsWith("tt")) "https://images.metahub.space/background/medium/$id/img" else poster

    companion object {
        fun from(o: JSONObject) = Title(
            id = o.optString("id"),
            type = o.optString("type"),
            name = o.optString("name"),
            poster = o.text("poster"),
            background = o.text("background"),
            logo = o.text("logo"),
            wide = o.optString("shape") == "landscape",
            year = o.text("year"),
            runtime = o.text("runtime"),
            imdb = o.text("imdb"),
            genres = o.optJSONArray("genres").strings(),
            description = o.text("description"),
            inLibrary = o.optBoolean("inLibrary"),
            watched = o.optBoolean("watched"),
            trailer = o.text("trailer"),
            badges = o.optJSONArray("scores").objects().mapNotNull { b -> b.text("value")?.let { Badge(b.optString("label"), it) } },
        )
    }
}

/** A score on a poster: who gives it ("IMDb", "RT", "MAL"…) and the score as they write it */
data class Badge(val label: String, val value: String)

/** One anime site's lists, for Discover anime (window.__dxbi.phone.animeSources) */
data class AnimeSource(val id: String, val name: String, val lists: List<Pair<String, String>>, val filters: Boolean = false) {
    companion object {
        fun list(a: JSONArray?) = a.objects().map { s ->
            AnimeSource(s.optString("id"), s.optString("name"), s.optJSONArray("lists").objects().map { it.optString("id") to it.optString("name") }, s.optBoolean("filters"))
        }
    }
}

/** Anime Ultra's filters: genres, and kinds of release (id to name) */
data class AnimeFilters(val genres: List<String>, val kinds: List<Pair<String, String>>)

/** A page of one of those lists, or why there's none */
data class AnimePage(val items: List<Title>, val more: Boolean, val error: String?) {
    companion object {
        fun from(o: JSONObject?) = if (o == null) AnimePage(emptyList(), false, "The anime lists didn't answer. Try again.")
        else AnimePage(o.optJSONArray("items").objects().map(Title::from), o.optBoolean("more"), o.text("error"))
    }
}

// ---------------------------------------------------------------------------------------------------
// Simkl (window.__dxbi.simklBrowse): its public lists, every genre, and the viewer's own lists

/** The page's lists of choices, id to name (the id may be "": "Any year") */
private fun simklChoices(a: JSONArray?): List<Pair<String, String>> = a.objects().mapNotNull { o ->
    if (!o.has("id") || o.isNull("id")) null else o.optString("id").let { id -> id to (o.text("name") ?: id) }
}.distinctBy { it.first }

private fun simklChoicesBy(o: JSONObject?): Map<String, List<Pair<String, String>>> =
    if (o == null) emptyMap() else o.keys().asSequence().associateWith { simklChoices(o.optJSONArray(it)) }.filterValues { it.isNotEmpty() }

/**
 * Simkl for this viewer: connected or not, and whether their custom lists can load ([custom] "ok", or
 * why not: "signin", "v2", "premium"). Never the key or the token: those stay in the page.
 */
data class SimklAccount(val connected: Boolean = false, val name: String = "", val plan: String = "", val custom: String = "signin", val hasClientId: Boolean = false) {
    companion object {
        fun from(o: JSONObject?) = if (o == null) SimklAccount() else SimklAccount(
            connected = o.optBoolean("connected"),
            name = o.text("name").orEmpty(),
            plan = o.text("plan").orEmpty(),
            custom = o.text("custom") ?: if (o.optBoolean("connected")) "ok" else "signin",
            hasClientId = o.optBoolean("hasClientId"),
        )
    }
}

/** What the Simkl screen offers, each choice id to name: its tabs, the types, each type's lists and statuses, each tab's sorts, the years */
data class SimklMeta(
    val tabs: List<Pair<String, String>>,
    val types: List<Pair<String, String>>,
    val lists: Map<String, List<Pair<String, String>>>,
    val statuses: Map<String, List<Pair<String, String>>>,
    val sorts: Map<String, List<Pair<String, String>>>,
    val years: List<Pair<String, String>>,
    val account: SimklAccount = SimklAccount(),
) {
    companion object {
        private val TRENDING = listOf("today" to "Trending today", "week" to "Trending this week", "month" to "Trending this month")
        private val SHOWS = TRENDING + listOf("airing" to "Airing next", "premieres" to "Premieres", "aired" to "Last aired")
        private val WATCHED = listOf("watching" to "Watching", "plantowatch" to "Plan to Watch", "completed" to "Completed", "hold" to "On Hold", "dropped" to "Dropped")

        /** As StreamFlix has them: shown until the page says, and for anything it leaves out */
        val BUILT_IN = SimklMeta(
            tabs = listOf("discover" to "Discover", "genres" to "Genres", "mine" to "My Lists", "custom" to "Custom Lists"),
            types = listOf("tv" to "TV Shows", "anime" to "Anime", "movies" to "Movies"),
            lists = mapOf("tv" to SHOWS, "anime" to SHOWS, "movies" to TRENDING + listOf("upcoming" to "Coming soon", "dvd" to "New on disc")),
            statuses = mapOf("tv" to WATCHED, "anime" to WATCHED, "movies" to listOf("plantowatch" to "Plan to Watch", "completed" to "Completed", "dropped" to "Dropped")),
            sorts = mapOf(
                "discover" to listOf("popular" to "Most watched", "rating" to "Top rated", "rank" to "Simkl rank", "newest" to "Newest", "az" to "A to Z"),
                "mine" to listOf("recent" to "Last watched", "added" to "Date added", "myrating" to "My rating", "rating" to "Top rated", "newest" to "Newest", "az" to "A to Z"),
                "custom" to listOf("order" to "List order", "rating" to "Top rated", "newest" to "Newest", "az" to "A to Z"),
            ),
            years = listOf("" to "Any year", "2020s" to "2020s", "2010s" to "2010s", "2000s" to "2000s", "1990s" to "1990s", "older" to "Before 1990"),
        )

        fun from(o: JSONObject) = SimklMeta(
            tabs = simklChoices(o.optJSONArray("tabs")).ifEmpty { BUILT_IN.tabs },
            types = simklChoices(o.optJSONArray("types")).ifEmpty { BUILT_IN.types },
            lists = BUILT_IN.lists + simklChoicesBy(o.optJSONObject("lists")),
            statuses = BUILT_IN.statuses + simklChoicesBy(o.optJSONObject("statuses")),
            sorts = BUILT_IN.sorts + simklChoicesBy(o.optJSONObject("sorts")),
            years = simklChoices(o.optJSONArray("years")).ifEmpty { BUILT_IN.years },
            account = SimklAccount.from(o.optJSONObject("account")),
        )
    }
}

/** One of a type's genres on Simkl: [slug] is what a page is asked for */
data class SimklGenre(val slug: String, val name: String, val count: Int)

/** A type's genres, or why there are none */
data class SimklGenres(val genres: List<SimklGenre>, val error: String?) {
    companion object {
        fun from(o: JSONObject?) = if (o == null) SimklGenres(emptyList(), "Simkl didn't answer. Try again.")
        else SimklGenres(
            o.optJSONArray("genres").objects().mapNotNull { g -> g.text("slug")?.let { SimklGenre(it, g.text("name") ?: it, g.optInt("count")) } }.distinctBy { it.slug },
            o.text("error"),
        )
    }
}

/** One of the viewer's custom lists on Simkl: its name, how many titles, and a few of their posters */
data class SimklList(val id: String, val name: String, val count: Int, val kind: String, val posters: List<String>)

/** The viewer's custom lists, why there are none, or what they need first ([needs] "signin", "v2", "premium") */
data class SimklLists(val lists: List<SimklList>, val error: String?, val needs: String?) {
    companion object {
        fun from(o: JSONObject?) = if (o == null) SimklLists(emptyList(), "Simkl didn't answer. Try again.", null)
        else SimklLists(
            o.optJSONArray("lists").objects().mapNotNull { l ->
                l.text("id")?.let { id -> SimklList(id, l.text("name") ?: "Untitled list", l.optInt("count"), l.optString("kind"), l.optJSONArray("posters").strings().filter { it.startsWith("http") }) }
            }.distinctBy { it.id },
            o.text("error"),
            o.text("needs"),
        )
    }
}

/**
 * A title in one of Simkl's lists. [key] and [simkl] (its Simkl id, 0 when the page didn't say) name
 * it to the page ([Stremio.simklOpen]); [id] is where it opens in Stremio, or "" until the page has
 * looked it up; [sub] is its one line under the name.
 */
data class SimklItem(
    val key: String,
    val simkl: Long,
    val kind: String,
    val type: String,
    val id: String,
    val name: String,
    val poster: String?,
    val year: Int?,
    val sub: String,
    val scores: List<Badge>,
) {
    /** As a poster: its art and Simkl's scores on it */
    val title: Title = Title(id = id, type = type, name = name, poster = poster, year = year?.toString(), badges = scores)

    companion object {
        /** (a title opens as a film or a series, nothing else: "anime" or "tv" would open as a film) */
        fun opensAs(type: String, kind: String = "") = when (type) {
            "movie", "series" -> type
            "movies", "film" -> "movie"
            else -> if (kind == "movies") "movie" else "series"
        }

        fun from(o: JSONObject): SimklItem? {
            val kind = o.optString("kind")
            val type = opensAs(o.optString("type"), kind)
            val id = o.text("id").orEmpty()
            val simkl = o.optLong("simkl")
            val key = o.text("key") ?: if (simkl > 0) "simkl:$simkl" else if (id.isNotEmpty()) "$type:$id" else return null
            return SimklItem(
                key = key,
                simkl = simkl,
                kind = kind,
                type = type,
                id = id,
                name = o.optString("name"),
                poster = o.text("poster")?.takeIf { it.startsWith("http") },
                year = if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 },
                sub = o.text("sub").orEmpty(),
                scores = o.optJSONArray("scores").objects().mapNotNull { b -> b.text("value")?.let { Badge(b.optString("label"), it) } },
            )
        }
    }
}

/** A page of a Simkl list, why there's none, or what the tab needs first ([needs] "signin", "v2", "premium") */
data class SimklPage(val items: List<SimklItem>, val more: Boolean, val total: Int, val error: String?, val needs: String?, val note: String?) {
    companion object {
        fun from(o: JSONObject?) = if (o == null) SimklPage(emptyList(), false, 0, "Simkl didn't answer. Try again.", null, null)
        else SimklPage(
            // (the grid's keys: the same one twice would crash it)
            o.optJSONArray("items").objects().mapNotNull(SimklItem::from).distinctBy { it.key },
            o.optBoolean("more"),
            o.optInt("total"),
            o.text("error"),
            o.text("needs"),
            o.text("note"),
        )
    }
}

/** Where a Simkl title opens in Stremio ([type] "movie" or "series", null when the page didn't say, and its id), or why it can't */
data class SimklAddress(val type: String?, val id: String, val error: String?) {
    companion object {
        fun from(o: JSONObject?): SimklAddress {
            val id = o?.text("id").orEmpty()
            return SimklAddress(
                o?.optString("type")?.takeIf { it == "movie" || it == "series" },
                id,
                if (o == null) "Simkl didn't answer. Try again." else o.text("error") ?: if (id.isEmpty()) "Couldn't find where this title opens. Try again." else null,
            )
        }
    }
}

/**
 * A Simkl sign-in as it stands: [state] "idle", "waiting" (a [code] to type at [url]), "connected" or
 * "failed" (with [error]). The page does the asking and keeps the key.
 */
data class SimklSignIn(val state: String, val code: String, val url: String, val error: String?) {
    companion object {
        /** (only Simkl's own site is ever opened, whatever came back) */
        private fun pinUrl(u: String?) = u?.takeIf { Regex("^https://(www\\.)?simkl\\.com/", RegexOption.IGNORE_CASE).containsMatchIn(it) } ?: "https://simkl.com/pin"

        fun from(o: JSONObject?) = if (o == null) null else SimklSignIn(o.text("state") ?: "idle", o.text("code").orEmpty(), pinUrl(o.text("url")), o.text("error"))

        /** What starting a sign-in answers: the code to type, or why none came */
        fun started(o: JSONObject?): SimklSignIn {
            val code = o?.text("code")
            return when {
                o == null -> SimklSignIn("failed", "", "", "Simkl didn't answer. Try again.")
                o.text("error") != null || code == null -> SimklSignIn("failed", "", "", o.text("error") ?: "Simkl didn't give a code. Try again.")
                else -> SimklSignIn("waiting", code, pinUrl(o.text("url")), null)
            }
        }
    }
}

enum class Load { None, Loading, Ready, Err }

private fun load(o: JSONObject, key: String = "state") = when (o.optString(key)) {
    "Ready" -> Load.Ready
    "Loading" -> Load.Loading
    "Err" -> Load.Err
    else -> Load.None
}

data class Row(val index: Int, val key: String, val name: String, val type: String, val addon: String, val discover: String?, val state: Load, val items: List<Title>) {
    companion object {
        fun from(o: JSONObject) = Row(
            index = o.optInt("index"),
            key = o.optString("key"),
            name = o.optString("name"),
            type = o.optString("type"),
            addon = o.optString("addon"),
            discover = o.text("discover"),
            state = load(o),
            items = o.optJSONArray("items").objects().map(Title::from),
        )

        fun list(state: JSONObject?) = state?.optJSONArray("catalogs").objects().map(::from)
    }
}

data class Continue(val title: Title, val progress: Float, val videoId: String?, val newEpisodes: Int) {
    companion object {
        fun list(state: JSONObject?) = state?.optJSONArray("items").objects().map { o ->
            Continue(Title.from(o), (o.optDouble("progress", 0.0) / 100.0).toFloat().coerceIn(0f, 1f), o.text("videoId"), o.optInt("notifications"))
        }
    }
}

data class Video(
    val id: String,
    val title: String,
    val season: Int?,
    val episode: Int?,
    val thumbnail: String?,
    val released: String?,
    val overview: String?,
    val watched: Boolean,
    val progress: Float?,
    val upcoming: Boolean,
) {
    companion object {
        fun from(o: JSONObject) = Video(
            id = o.optString("id"),
            title = o.optString("title"),
            season = if (o.isNull("season")) null else o.optInt("season"),
            episode = if (o.isNull("episode")) null else o.optInt("episode"),
            thumbnail = o.text("thumbnail"),
            released = o.text("released"),
            overview = o.text("overview"),
            watched = o.optBoolean("watched"),
            progress = if (o.isNull("progress")) null else (o.optDouble("progress", 0.0) / 100.0).toFloat(),
            upcoming = o.optBoolean("upcoming"),
        )
    }
}

data class Stream(
    val name: String,
    val description: String,
    val url: String?,
    val torrent: Boolean,
    val trailer: Boolean,
    val externalUrl: String?,
    val filename: String?,
    val headers: Map<String, String>,
    val play: String?,
) {
    companion object {
        fun from(o: JSONObject) = Stream(
            name = o.optString("name"),
            description = o.optString("description"),
            url = o.text("url"),
            torrent = o.text("infoHash") != null,
            trailer = o.text("ytId") != null,
            externalUrl = o.text("externalUrl"),
            filename = o.text("filename"),
            headers = o.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } } ?: emptyMap(),
            play = o.text("play"),
        )
    }
}

/** A stream as StreamFlix's stream list reads it (api.phone.streams: describeStream in the plugin) */
data class StreamOption(
    val index: Int,
    val play: String,
    val addon: String,
    val filename: String,
    val label: String,
    val torrent: Boolean,
    val provider: String,
    val site: String,
    val codec: String,
    val instant: Boolean,
    val pending: Boolean,
    val lesser: Boolean,
    val res: Int,
    val hdr: Boolean,
    val dv: Boolean,
    val size: Double,
    val seeds: Int,
    val source: String,
    val langs: List<String>,
    /** Each language's flag as a two-letter country code, in the same order as [langs] ("" for none) */
    val flags: List<String> = emptyList(),
    /** An English dub of the title open (an anime, or a title not in English) */
    val englishDub: Boolean = false,
) {
    val quality: String get() = when (res) { 2160 -> "4K"; 1440 -> "1440p"; 1080 -> "1080p"; 720 -> "720p"; 0 -> "?"; else -> "SD" }
    val sizeText: String? get() = if (size <= 0) null else if (size >= 1e9) "%.1f GB".format(size / 1e9) else "%.0f MB".format(size / 1e6)

    /** The languages with their flags: "🇬🇧 English · 🇯🇵 Japanese" (nothing when the release lists none) */
    val languages: String get() = langs.mapIndexedNotNull { i, lang ->
        if (lang.startsWith("Not listed")) null else (flagEmoji(flags.getOrNull(i).orEmpty()) + " " + lang).trim()
    }.joinToString(" · ")

    /** The picture's quality, as the desktop's Best quality sort scores it: resolution, then Dolby Vision or HDR, then the source */
    val score: Int get() = res * 10 + (if (dv) 3 else if (hdr) 2 else 0) + (SOURCE_RANK[source] ?: 0)

    companion object {
        /** A two-letter country code as its flag */
        fun flagEmoji(code: String): String =
            if (code.length == 2 && code.all { it in 'A'..'Z' }) code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("") else ""

        private val SOURCE_RANK = mapOf("Remux" to 4, "BluRay" to 3, "WEB" to 2, "HDTV" to 1, "CAM" to -10)

        /** Best quality first; of the same quality, ready to play, then most seeds, then largest */
        val BEST: Comparator<StreamOption> = compareByDescending<StreamOption> { it.score }
            .thenByDescending { it.instant }.thenByDescending { it.seeds }.thenByDescending { it.size }
        fun from(i: Int, o: JSONObject) = StreamOption(
            i, o.optString("play"), o.optString("addon"), o.optString("filename"), o.optString("label"), o.optBoolean("torrent"), o.optString("provider"), o.optString("site"),
            o.optString("codec"), o.optBoolean("instant"), o.optBoolean("pending"), o.optBoolean("lesser"), o.optInt("res"), o.optBoolean("hdr"),
            o.optBoolean("dv"), o.optDouble("size", 0.0), o.optInt("seeds", -1), o.optString("source"), o.optJSONArray("langs").strings(),
            o.optJSONArray("flags").strings(), o.optBoolean("englishDub"),
        )
    }
}

data class StreamChoices(val justPlay: Boolean, val settled: Boolean, val videoId: String?, val pick: Int, val sameAsLastTime: Boolean, val items: List<StreamOption>) {
    val picked: StreamOption? get() = items.getOrNull(pick)

    companion object {
        fun from(o: JSONObject) = StreamChoices(
            o.optBoolean("justPlay"), o.optBoolean("settled"), o.text("videoId"), o.optInt("pick", -1), o.optString("how") == "same",
            o.optJSONArray("items").objects().mapIndexed(StreamOption::from),
        )
    }
}

data class StreamGroup(val addon: String, val state: Load, val streams: List<Stream>)

data class Details(
    val state: Load,
    val metaId: String?,
    val videoId: String?,
    val title: Title?,
    val cast: List<String>,
    val directors: List<String>,
    val videos: List<Video>,
    val resumeVideoId: String?,
    val resumeMs: Long,
    val durationMs: Long,
    val streams: List<StreamGroup>,
) {
    val seasons: List<Int> get() = videos.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

    companion object {
        fun from(o: JSONObject?): Details? {
            if (o == null) return null
            val meta = o.optJSONObject("meta")
            val selected = o.optJSONObject("selected")
            val resume = o.optJSONObject("resume")
            return Details(
                state = load(o),
                metaId = selected?.optJSONObject("metaPath")?.text("id"),
                videoId = selected?.optJSONObject("streamPath")?.text("id"),
                title = meta?.let(Title::from),
                cast = meta?.optJSONArray("cast").strings(),
                directors = meta?.optJSONArray("directors").strings(),
                videos = meta?.optJSONArray("videos").objects().map(Video::from),
                resumeVideoId = resume?.text("videoId"),
                resumeMs = resume?.optLong("timeOffset") ?: 0,
                durationMs = resume?.optLong("duration") ?: 0,
                streams = o.optJSONArray("streams").objects().map { g ->
                    StreamGroup(g.optString("addon"), load(g), g.optJSONArray("items").objects().map(Stream::from))
                },
            )
        }
    }
}

/** Something Discover can switch to: a type or a catalog, with the link that loads it */
data class Pickable(val name: String, val selected: Boolean, val link: String?)

data class Discover(
    val request: JSONObject?, val types: List<Pickable>, val catalogs: List<Pickable>, val genres: List<String>,
    val state: Load, val items: List<Title>, val nextPage: Boolean,
) {
    val genre: String? get() = request?.optJSONObject("path")?.optJSONArray("extra")?.let { extra ->
        (0 until extra.length()).mapNotNull { extra.optJSONArray(it) }.firstOrNull { it.optString(0) == "genre" }?.optString(1)
    }

    companion object {
        fun from(o: JSONObject?) = o?.let {
            Discover(
                it.optJSONObject("request"),
                it.optJSONArray("types").objects().map { t -> Pickable(t.optString("type"), t.optBoolean("selected"), t.text("link")) },
                it.optJSONArray("catalogs").objects().map { c ->
                    val addon = c.optString("addon")
                    Pickable(if (addon.isNotEmpty() && addon != "Cinemeta") "${c.optString("name")} · $addon" else c.optString("name"), c.optBoolean("selected"), c.text("link"))
                },
                it.optJSONArray("genres").strings(),
                load(it),
                it.optJSONArray("items").objects().map(Title::from),
                it.optBoolean("nextPage"),
            )
        }
    }
}

data class Account(val signedIn: Boolean, val email: String?, val avatar: String?, val addons: List<String>) {
    companion object {
        fun from(o: JSONObject?) = o?.let {
            val user = it.optJSONObject("user")
            Account(it.optBoolean("signedIn"), user?.text("email"), user?.text("avatar"), it.optJSONArray("addons").objects().map { a -> a.optString("name") })
        }
    }
}

/** StreamFlix's own Home rows (window.__dxbi.phone) */
data class ListRow(val name: String, val items: List<Title>)

data class Airing(
    val id: String, val name: String, val background: String?, val still: String?, val season: Int, val episode: Int,
    val title: String, val more: Int, val time: Long, val whenText: String, val countdown: String, val out: Boolean,
) {
    companion object {
        fun from(o: JSONObject) = Airing(
            o.optString("id"), o.optString("name"), o.text("background"), o.text("still"), o.optInt("season"), o.optInt("episode"),
            o.optString("title"), o.optInt("more"), o.optLong("time"), o.optString("when"), o.optString("countdown"), o.optBoolean("out"),
        )
    }
}

data class Addon(
    val transportUrl: String, val id: String, val name: String, val version: String, val description: String, val logo: String?,
    val types: List<String>, val official: Boolean, val protected: Boolean, val configurable: Boolean, val configurationRequired: Boolean, val installed: Boolean,
) {
    /** Where the addon lets you set it up (its own web page) */
    val configureUrl: String get() = transportUrl.replace(Regex("""manifest\.json$"""), "configure")

    companion object {
        fun from(o: JSONObject) = Addon(
            o.optString("transportUrl"), o.optString("id"), o.optString("name"), o.optString("version"), o.optString("description"), o.text("logo"),
            o.optJSONArray("types").strings(), o.optBoolean("official"), o.optBoolean("protected"), o.optBoolean("configurable"),
            o.optBoolean("configurationRequired"), o.optBoolean("installed"),
        )
    }
}

data class Score(val source: String, val name: String, val note: String, val value: String, val votes: Int, val url: String?)
data class Review(val author: String, val rating: Double?, val date: String, val text: String, val url: String?)

data class Reviews(
    val scores: List<Score>, val scoresFrom: String?, val problem: String?,
    val critics: List<String>, val criticsUrl: String?,
    val audience: List<Review>, val audienceTotal: Int, val audienceUrl: String?, val audienceProblem: String?,
    val missing: List<String>,
) {
    companion object {
        fun from(o: JSONObject): Reviews {
            val critics = o.optJSONObject("critics")
            val audience = o.optJSONObject("audience")
            return Reviews(
                scores = o.optJSONArray("scores").objects().map { Score(it.optString("source"), it.optString("name"), it.optString("note"), it.optString("value"), it.optInt("votes"), it.text("url")) },
                scoresFrom = o.text("scoresFrom"),
                problem = o.text("mdbError"),
                critics = critics?.optJSONArray("text").strings(),
                criticsUrl = critics?.text("url"),
                audience = audience?.optJSONArray("reviews").objects().map {
                    Review(it.optString("author"), if (it.isNull("rating")) null else it.optDouble("rating"), it.optString("when"), it.optString("text"), it.text("url"))
                },
                audienceTotal = audience?.optInt("total") ?: 0,
                audienceUrl = audience?.text("url"),
                audienceProblem = audience?.text("error"),
                missing = o.optJSONArray("missing").strings(),
            )
        }
    }
}

data class Setting(val key: String, val type: String, val label: String, val description: String, val group: String, val options: List<Pair<Any?, String>>, val value: Any?) {
    companion object {
        fun from(o: JSONObject) = Setting(
            o.optString("key"), o.optString("type"), o.optString("label"), o.optString("description"), o.optString("group"),
            o.optJSONArray("options").objects().map { (if (it.isNull("value")) null else it.opt("value")) to it.optString("label") },
            if (o.isNull("value")) null else o.opt("value"),
        )
    }
}

data class Viewer(val id: String, val name: String, val colour: String?, val kids: Boolean)

data class HomeLayout(val order: List<String>, val hidden: Set<String>, val names: Map<String, String>) {
    companion object {
        val NONE = HomeLayout(emptyList(), emptySet(), emptyMap())
        fun from(o: JSONObject?) = o?.let {
            val names = it.optJSONObject("names")
            HomeLayout(it.optJSONArray("order").strings(), it.optJSONArray("hidden").strings().toSet(), names?.keys()?.asSequence()?.associateWith { k -> names.optString(k) } ?: emptyMap())
        } ?: NONE
    }

    /** Home's rows as the viewer arranged them: their order first, anything new after, hidden ones left out */
    fun arrange(rows: List<Row>): List<Row> {
        val visible = rows.filter { it.key !in hidden }.map { r -> names[r.key]?.let { r.copy(name = it) } ?: r }
        if (order.isEmpty()) return visible
        val place = order.withIndex().associate { (i, k) -> k to i }
        return visible.sortedBy { place[it.key] ?: (order.size + it.index) }
    }
}
