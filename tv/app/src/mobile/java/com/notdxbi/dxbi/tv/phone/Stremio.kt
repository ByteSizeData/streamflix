package com.notdxbi.dxbi.tv.phone

import android.content.Context
import com.notdxbi.dxbi.tv.Cast
import com.notdxbi.dxbi.tv.Phone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stremio as the phone app's screens see it: what to show (kept current, and remembered between
 * launches so the app opens on the last Home it showed) and what they can do. All of it through [Engine].
 */
class Stremio(context: Context, val engine: Engine, private val scope: CoroutineScope) {

    private val app = context.applicationContext

    private val cache = context.getSharedPreferences("phone-cache", Context.MODE_PRIVATE)

    // The last of each, from this launch or the one before
    private fun remembered(field: String): StateFlow<JSONObject?> {
        val saved = cache.getString(field, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val flow = MutableStateFlow(saved)
        scope.launch {
            engine.state(field).collect { live ->
                if (live == null) return@collect
                flow.value = live
                cache.edit().putString(field, live.toString()).apply()
            }
        }
        return flow
    }

    private val ctxState = remembered("ctx")
    private val boardState = remembered("board")
    private val continueState = remembered("continue_watching_preview")

    val ready: StateFlow<Boolean> = engine.ready
    val account: StateFlow<Account?> = ctxState.map(Account::from).stateIn(scope, SharingStarted.Eagerly, Account.from(ctxState.value))
    val continueWatching: StateFlow<List<Continue>> = continueState.map { Continue.list(it).orEmpty() }.stateIn(scope, SharingStarted.Eagerly, Continue.list(continueState.value).orEmpty())

    // StreamFlix's own Home pieces, asked for from the plugin and remembered the same way
    private companion object {
        /** Where the page waits, out of sight: a screen Stremio has nothing on */
        const val PARKED = "#/dxbi"
    }

    private fun saved(key: String) = cache.getString(key, null)?.let { runCatching { JSONArray(it) }.getOrNull() }
    val billboard = MutableStateFlow(saved("x.billboard").objects().map(Title::from))
    val myList = MutableStateFlow(saved("x.myList").objects().map { ListRow(it.optString("name"), it.optJSONArray("items").objects().map(Title::from)) })
    val forYou = MutableStateFlow<ListRow?>(saved("x.forYou").objects().firstOrNull()?.let { ListRow(it.optString("name"), it.optJSONArray("items").objects().map(Title::from)) })
    val airing = MutableStateFlow(saved("x.airing").objects().map(Airing::from))
    val layout = MutableStateFlow(HomeLayout.from(cache.getString("x.layout", null)?.let { runCatching { JSONObject(it) }.getOrNull() }))
    val viewers = MutableStateFlow<List<Viewer>>(emptyList())
    val viewer = MutableStateFlow<Viewer?>(null)

    /** Home's catalog rows, in the viewer's order */
    val rows: StateFlow<List<Row>> = combine(boardState, layout) { board, layout -> layout.arrange(Row.list(board).orEmpty()) }
        .stateIn(scope, SharingStarted.Eagerly, layout.value.arrange(Row.list(boardState.value).orEmpty()))

    /** Every catalog Home could show, before the viewer's order and hiding (for Customise Home) */
    val allRows: StateFlow<List<Row>> = boardState.map { Row.list(it).orEmpty() }.stateIn(scope, SharingStarted.Eagerly, Row.list(boardState.value).orEmpty())

    /** Stremio's own settings (ctx.profile.settings): languages, subtitles, streaming server… */
    val profileSettings: StateFlow<JSONObject> = ctxState.map { it?.optJSONObject("settings") ?: JSONObject() }
        .stateIn(scope, SharingStarted.Eagerly, ctxState.value?.optJSONObject("settings") ?: JSONObject())

    val installedAddons: StateFlow<List<Addon>> = engine.state("installed_addons").map { it?.optJSONArray("items").objects().map(Addon::from) }
        .map { it.orEmpty() }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val remoteAddons: StateFlow<JSONObject?> = engine.state("remote_addons")
    val library: StateFlow<List<Title>> = engine.state("library").map { it?.optJSONArray("items").objects().map(Title::from) }
        .map { it.orEmpty() }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val streamingServer: StateFlow<JSONObject?> = engine.state("streaming_server")

    val details: StateFlow<Details?> = engine.state("meta_details").map(Details::from).stateIn(scope, SharingStarted.Eagerly, null)
    val search: StateFlow<List<Row>> = engine.state("search").map { Row.list(it).orEmpty() }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    val discover: StateFlow<Discover?> = engine.state("discover").map(Discover::from).stateIn(scope, SharingStarted.Eagerly, null)

    init {
        // How posters look, as last seen; their scores are asked for as they come into view
        Posters.Look.from(cache.getString("x.look", null)?.let { runCatching { JSONObject(it) }.getOrNull() })?.let { Posters.look.value = it }
        Posters.asker = ::wantScores
        // Every time the page (re)starts: Home's rows, then StreamFlix's pieces
        scope.launch {
            engine.ready.collect { up ->
                if (!up) return@collect
                // The page itself waits on an empty screen: its own Home (billboard, rows, posters) would
                // keep working away out of sight. First, so leaving its Home doesn't unload ours.
                ask("go", JSONObject().put("hash", PARKED))
                delay(400)
                loadHome()
                refreshExtras()
            }
        }
        // The library changing (watched something, added to My List, another device) changes StreamFlix's rows
        scope.launch {
            var last: String? = null
            continueState.collect { now ->
                val sig = now?.toString()
                if (last != null && sig != last && engine.ready.value) refreshExtras()
                last = sig
            }
        }
    }

    private suspend fun ask(op: String, args: JSONObject = JSONObject()): Any? = try {
        engine.call(op, args)
    } catch (e: Exception) {
        android.util.Log.w("dxbi", "engine $op failed: ${e.message}")
        null
    }

    private suspend fun dx(method: String, vararg args: Any?): Any? =
        ask("dx", JSONObject().put("method", method).put("args", JSONArray(args.toList())))

    private suspend fun loadHome() {
        ask("load", JSONObject().put("field", "board").put("model", "CatalogsWithExtra").put("args", JSONObject().put("extra", JSONArray())))
        ask("loadRange", JSONObject().put("field", "board").put("start", 0).put("end", 30))
    }

    private var extrasJob: Job? = null

    fun refreshExtras() {
        extrasJob?.cancel()
        extrasJob = scope.launch {
            (dx("phone.viewers") as? JSONObject)?.let { v ->
                val list = v.optJSONArray("list").objects().map { Viewer(it.optString("id"), it.optString("name"), it.text("colour"), it.optBoolean("kids")) }
                viewers.value = list
                viewer.value = list.firstOrNull { it.id == v.optString("current") } ?: list.firstOrNull()
            }
            (dx("phone.layout") as? JSONObject)?.let {
                layout.value = HomeLayout.from(it)
                cache.edit().putString("x.layout", it.toString()).apply()
            }
            (dx("phone.look") as? JSONObject)?.let {
                Posters.Look.from(it)?.let { look -> Posters.look.value = look }
                cache.edit().putString("x.look", it.toString()).apply()
            }
            (dx("phone.myList") as? JSONArray)?.let {
                myList.value = it.objects().map { r -> ListRow(r.optString("name"), r.optJSONArray("items").objects().map(Title::from)) }
                cache.edit().putString("x.myList", it.toString()).apply()
            }
            (dx("phone.airing") as? JSONArray)?.let {
                airing.value = it.objects().map(Airing::from)
                cache.edit().putString("x.airing", it.toString()).apply()
            }
            // The billboard and Because you watched fetch from the internet: they can take a few seconds
            (dx("phone.billboard") as? JSONArray)?.let {
                if (it.length() > 0 || billboard.value.isEmpty()) {
                    billboard.value = it.objects().map(Title::from)
                    cache.edit().putString("x.billboard", it.toString()).apply()
                }
            }
            repeat(10) {
                val answer = dx("phone.forYou")
                if (answer is JSONObject) {
                    val items = answer.optJSONArray("items").objects()
                    forYou.value = if (items.isEmpty()) null else ListRow(answer.optString("name"), items.map(Title::from))
                    cache.edit().putString("x.forYou", JSONArray().put(answer).toString()).apply()
                    return@launch
                }
                delay(1500)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Ratings on posters: asked for as posters come into view, forty at a time, once a launch each

    private val scoreQueue = LinkedHashMap<String, Title>()
    private val scoresAsked = HashSet<String>()
    private var scoreJob: Job? = null
    /** (two batches at a time: each is up to forty lookups in the page) */
    private val scoreSlots = kotlinx.coroutines.sync.Semaphore(2)

    private fun wantScores(t: Title) {
        if (!Posters.look.value.ratings || t.id.isBlank() || t.type.isBlank()) return
        val key = "${t.type}:${t.id}"
        synchronized(scoreQueue) {
            if (!scoresAsked.add(key)) return
            scoreQueue[key] = t
        }
        if (scoreJob?.isActive == true) return
        scoreJob = scope.launch {
            // (a row's posters come in together: one request for them. Home shows the rows it had last
            // time at once, before the page has started: their posters wait for it)
            delay(250)
            engine.ready.first { it }
            while (true) {
                val batch = synchronized(scoreQueue) {
                    scoreQueue.values.take(40).also { b -> b.forEach { scoreQueue.remove("${it.type}:${it.id}") } }
                }
                if (batch.isEmpty()) break
                scope.launch { scoreSlots.acquire(); try { askScores(batch) } finally { scoreSlots.release() } }
            }
        }
    }

    private suspend fun askScores(batch: List<Title>, again: Boolean = true) {
        val list = JSONArray(batch.map { JSONObject().put("type", it.type).put("id", it.id).put("imdb", it.imdb ?: JSONObject.NULL) })
        val answer = runCatching {
            engine.call("dx", JSONObject().put("method", "phone.scores").put("args", JSONArray().put(list)), 90_000)
        }.getOrNull() as? JSONObject
        if (answer == null) {
            // (the page restarting, or offline: once more in a while, then when they next come into view)
            if (again) {
                delay(8000)
                engine.ready.first { it }
                return askScores(batch, again = false)
            }
            synchronized(scoreQueue) { batch.forEach { scoresAsked.remove("${it.type}:${it.id}") } }
            return
        }
        val got = answer.keys().asSequence().associateWith { k -> Posters.Scores.from(answer.optJSONObject(k)) }
        Posters.scores.value = Posters.scores.value + got
    }

    // ---------------------------------------------------------------------------------------------
    // Discover anime: the big anime sites' lists (StreamFlix's animeDiscover)

    suspend fun animeSources(): List<AnimeSource> = AnimeSource.list(dx("phone.animeSources") as? JSONArray)

    suspend fun anime(source: String, list: String, page: Int, genre: String? = null, kind: String? = null): AnimePage = AnimePage.from(
        runCatching {
            val filters = JSONObject().put("genre", genre ?: JSONObject.NULL).put("kind", kind ?: JSONObject.NULL)
            engine.call("dx", JSONObject().put("method", "phone.anime").put("args", JSONArray().put(source).put(list).put(page).put(filters)), 60_000)
        }.getOrNull() as? JSONObject,
    )

    suspend fun animeFilters(): AnimeFilters? = (dx("phone.animeFilters") as? JSONObject)?.let { o ->
        AnimeFilters(o.optJSONArray("genres").strings(), o.optJSONArray("kinds").objects().map { it.optString("id") to it.optString("name") })
    }

    /** Home's Anime tab: the first page of each of these lists, by "source/list" */
    val animeHome = MutableStateFlow<Map<String, AnimePage>>(emptyMap())
    private var animeHomeAt = 0L
    private val animeHomeLoading = java.util.concurrent.atomic.AtomicInteger(0)

    fun loadAnimeHome(lists: List<Pair<String, String>>) {
        val now = System.currentTimeMillis()
        // (half an hour between asks: the sites' lists change by the day. Not again while they're coming)
        if (animeHomeLoading.get() > 0) return
        if (now - animeHomeAt < 30 * 60_000 && animeHome.value.values.any { it.items.isNotEmpty() }) return
        animeHomeAt = now
        animeHomeLoading.set(lists.size)
        lists.forEach { (source, list) ->
            scope.launch {
                try {
                    val page = anime(source, list, 1)
                    val key = "$source/$list"
                    // (a site not answering this time keeps the row it had)
                    val kept = animeHome.value[key]
                    animeHome.value = animeHome.value + (key to if (page.items.isEmpty() && kept != null && kept.items.isNotEmpty()) kept else page)
                } finally {
                    animeHomeLoading.decrementAndGet()
                }
            }
        }
    }

    /** Discover anime's screen, as it was left: a list's pages so far, by "source/list" (Back from a title comes back to them) */
    data class AnimeBrowse(val items: List<Title>, val page: Int, val more: Boolean)
    val animeBrowse = HashMap<String, AnimeBrowse>()

    // ---------------------------------------------------------------------------------------------
    // Simkl: its public lists, every genre, and the viewer's own lists (StreamFlix's simklBrowse)

    /**
     * One of simklBrowse's calls, once the page is up (Home shows from the last launch before that: a
     * call made then would only time out). Null when the page didn't answer.
     */
    private suspend fun simkl(method: String, timeoutMs: Long, vararg args: Any?): Any? {
        if (withTimeoutOrNull(20_000) { engine.ready.first { it } } == null) return null
        return try {
            engine.call("dx", JSONObject().put("method", "simklBrowse.$method").put("args", JSONArray(args.toList())), timeoutMs)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            // (the screen that asked has gone, or asked for something else: it isn't told anything)
            throw e
        } catch (e: Exception) {
            android.util.Log.w("dxbi", "simklBrowse.$method failed: ${e.message}")
            null
        }
    }

    /** What the Simkl screen offers, and how Simkl stands for this viewer (nothing is asked of Simkl) */
    suspend fun simklMeta(): SimklMeta? = (simkl("meta", 20_000) as? JSONObject)?.let(SimklMeta::from)

    /** Every genre of a type: "tv", "anime" or "movies" */
    suspend fun simklGenres(type: String): SimklGenres = SimklGenres.from(simkl("genres", 40_000, type) as? JSONObject)

    /** The viewer's custom lists of a kind: "all", "tv", "anime" or "movies" */
    // ([refresh]: Simkl is asked again now, past what the page keeps: a list made minutes ago shows)
    suspend fun simklCustomLists(kind: String, refresh: Boolean = false): SimklLists = SimklLists.from(simkl("customLists", 60_000, kind, refresh) as? JSONObject)

    /**
     * One page (60 titles) of a list. [tab] "discover", "genres", "mine" or "custom"; [list] is that
     * tab's own: a list, a genre, a status or a custom list's id. What the page doesn't know falls
     * back to its first choice. [refresh]: asked of Simkl again now, whatever the page has kept.
     */
    suspend fun simklPage(tab: String, type: String, list: String, sort: String, year: String, page: Int, refresh: Boolean = false): SimklPage {
        val asked = JSONObject().put("tab", tab).put("type", type).put("list", list).put("sort", sort).put("year", year).put("page", page)
        // (Refresh and Try again: Simkl is asked now, past what the page has kept of the list)
        if (refresh) asked.put("refresh", true)
        return SimklPage.from(simkl("page", 60_000, asked) as? JSONObject)
    }

    /**
     * Where one of a page's titles opens (the page looks it up on Simkl when the list didn't say). The
     * page is handed the title as the list gave it, not only its key: a page that has started again
     * since has forgotten the keys, and can still find it by its Simkl id.
     */
    suspend fun simklOpen(item: SimklItem): SimklAddress {
        val asked = JSONObject().put("key", item.key).put("kind", item.kind).put("type", item.type).put("id", item.id)
        if (item.simkl > 0) asked.put("simkl", item.simkl)
        return SimklAddress.from(simkl("open", 40_000, asked) as? JSONObject)
    }

    /** Starts signing this viewer in to Simkl: the code to type there ([clientId] "" for the one already saved) */
    suspend fun simklConnect(clientId: String): SimklSignIn = SimklSignIn.started(simkl("connect", 60_000, clientId) as? JSONObject)

    /** Where that sign-in stands (asked about once a second while its sheet is open) */
    suspend fun simklConnecting(): SimklSignIn? = SimklSignIn.from(simkl("connecting", 8_000) as? JSONObject)

    fun simklCancelConnect() = scope.launch { simkl("cancelConnect", 20_000) }

    suspend fun simklDisconnect() {
        simkl("disconnect", 30_000)
    }

    /**
     * The Simkl screen as it was left (Back from a title comes back to it): a list's pages so far, by
     * its tab and filters. Like the rest of what's kept here, only the screen touches it.
     */
    data class SimklBrowse(val items: List<SimklItem>, val page: Int, val more: Boolean, val total: Int, val note: String?, val at: Long)
    val simklBrowse = HashMap<String, SimklBrowse>()

    /** (the viewer's own lists change as they watch: asked for again after ten minutes, Simkl's own after an hour) */
    fun simklKept(key: String): SimklBrowse? = simklBrowse[key]?.takeIf {
        System.currentTimeMillis() - it.at < if (key.startsWith("mine/") || key.startsWith("custom/")) 10 * 60_000 else 60 * 60_000
    }

    /** Each type's genres, as last answered */
    val simklGenresKept = HashMap<String, List<SimklGenre>>()

    /** The viewer's custom lists, by viewer and kind, as last answered (for ten minutes) */
    data class SimklCards(val lists: List<SimklList>, val at: Long = System.currentTimeMillis())
    val simklCards = HashMap<String, SimklCards>()
    fun simklCardsKept(key: String): List<SimklList>? = simklCards[key]?.takeIf { System.currentTimeMillis() - it.at < 10 * 60_000 }?.lists

    var simklMetaKept: SimklMeta? = null

    /** The viewer's own lists as they were: forgotten when Simkl is connected or disconnected */
    fun simklForgetMine() {
        simklBrowse.keys.removeAll { it.startsWith("mine/") || it.startsWith("custom/") }
        simklCards.clear()
    }

    // ---------------------------------------------------------------------------------------------
    // Details

    private fun path(resource: String, type: String, id: String) =
        JSONObject().put("resource", resource).put("type", type).put("id", id).put("extra", JSONArray())

    /** A title's details, and the streams for [videoId] (a film's streams are its own; a series' wait for an episode) */
    fun open(type: String, id: String, videoId: String? = null) {
        val streamsFor = videoId ?: if (type != "series") id else null
        val args = JSONObject()
            .put("metaPath", path("meta", type, id))
            .put("streamPath", streamsFor?.let { path("stream", type, it) } ?: JSONObject.NULL)
            .put("guessStream", streamsFor == null && type != "series")
        scope.launch { ask("load", JSONObject().put("field", "meta_details").put("model", "MetaDetails").put("args", args)) }
    }

    fun setInList(add: Boolean) = scope.launch {
        ask("library", JSONObject().put("add", add))
        refreshExtras()
    }

    fun setWatched(watched: Boolean) = scope.launch { ask("watched", JSONObject().put("value", watched)) }

    /** One video of the open title watched or not (a film: its own id); [upTo]: and the episodes before it in its season */
    fun setWatched(videoId: String, watched: Boolean, upTo: Boolean = false) = scope.launch {
        ask("videoWatched", JSONObject().put("id", videoId).put("value", watched).put("upTo", upTo))
    }

    /**
     * Report a problem, as StreamFlix does everywhere: what they typed, with StreamFlix's version, the phone,
     * settings, addon names and recent errors (no passwords, keys or stream links). The report's code
     * to post in dx.bi's Discord, or what went wrong
     */
    /** Whether a report can be sent at all (a build without a report relay has no Report a problem) */
    suspend fun canReport(): Boolean = (dx("canReport") as? Boolean) == true

    suspend fun report(description: String): Result<String> = runCatching {
        engine.call("dx", JSONObject().put("method", "report.send").put("args", JSONArray().put(description)), 30_000) as? String ?: ""
    }

    fun removeFromContinue(id: String) = scope.launch { ask("dismiss", JSONObject().put("id", id)) }

    /** The open title's streams, described by StreamFlix, with Just press Play's pick */
    suspend fun streams(): StreamChoices? = (dx("phone.streams") as? JSONObject)?.let(StreamChoices::from)

    /**
     * Plays one of [streams] (StreamFlix keeps the next best ready in case it won't play): in StreamFlix's
     * player, another app, on a Chromecast (where Play goes anyway while one is connected) or as a download
     */
    fun play(option: StreamOption, target: Phone.Target = Phone.Target.Player) = scope.launch {
        // a torrent to download: StreamFlix's torrent engine fetches it, no player (or streaming server) needed
        if (target == Phone.Target.Download && option.torrent) {
            val answer = runCatching {
                engine.call("dx", JSONObject().put("method", "phone.downloadOption").put("args", JSONArray().put(option.index)), 60_000) as? JSONObject
            }.getOrNull()
            val stream = answer?.optJSONObject("stream")
            if (stream != null) com.notdxbi.dxbi.tv.Downloads.add(app, stream.toString())
            else com.notdxbi.dxbi.tv.Downloads.toast(app, answer?.optString("error")?.ifEmpty { null } ?: "Couldn't download that one. Try again.", long = true)
            return@launch
        }
        // Play on TV: while a TV is chosen it plays there. The TV is sent Stremio's link to the stream
        // and plays it itself (TvRemote), so nothing opens here
        if (target == Phone.Target.Player && com.notdxbi.dxbi.tv.TvRemote.tv.value != null) {
            val link = option.play.ifBlank { dx("phone.play", option.index) as? String ?: "" }
            com.notdxbi.dxbi.tv.TvRemote.play(app, link)
            return@launch
        }
        Phone.nextTarget = when {
            target == Phone.Target.Here -> Phone.Target.Player
            target != Phone.Target.Player -> target
            !option.torrent && Cast.connected(app) -> Phone.Target.Cast
            playInOtherApp.value -> Phone.Target.External
            else -> target
        }
        val link = dx("phone.play", option.index) as? String ?: option.play
        ask("play", JSONObject().put("link", link))
    }

    /**
     * The stream to download for one film or episode in a quality ("best", "2160", "1080", "720",
     * "small"): StreamFlix picks it from the addons (checking its link is really ready), with subtitles.
     * The details for [com.notdxbi.dxbi.tv.Downloads.add], or why there's none.
     */
    suspend fun downloadStream(type: String, metaId: String, videoId: String, quality: String): Result<JSONObject> = runCatching {
        val args = JSONObject().put("method", "phone.download").put("args", JSONArray(listOf(type, metaId, videoId, quality)))
        val answer = engine.call("dx", args, 60_000) as? JSONObject ?: error("StreamFlix didn't answer. Try again.")
        answer.optJSONObject("stream") ?: error(answer.optString("error").ifEmpty { "Couldn't find a stream to download." })
    }

    /** Plays through Stremio's player route, which dxbi-tv.js hands to the native player */
    fun play(stream: Stream) = scope.launch {
        val link = stream.play ?: return@launch
        if (com.notdxbi.dxbi.tv.TvRemote.tv.value != null) com.notdxbi.dxbi.tv.TvRemote.play(app, link)
        else ask("play", JSONObject().put("link", link))
    }

    // ---------------------------------------------------------------------------------------------
    // Search and See All

    fun search(query: String) = scope.launch {
        val extra = JSONArray().put(JSONArray().put("search").put(query))
        ask("load", JSONObject().put("field", "search").put("model", "CatalogsWithExtra").put("args", JSONObject().put("extra", extra)))
        ask("loadRange", JSONObject().put("field", "search").put("start", 0).put("end", 20))
    }

    /** A Discover link (a row's See All: #/discover/<addon>/<type>/<catalog>?genre=…) */
    fun discover(link: String) {
        val m = Regex("""#/discover/([^/]+)/([^/]+)/([^/?]+)(?:\?(.*))?""").find(link)
        if (m == null) {
            // (the link itself isn't logged: it can hold an addon's keys)
            android.util.Log.w("dxbi", "not a Discover link")
            return
        }
        val (base, type, catalog, query) = m.destructured
        val extra = JSONArray()
        query.split('&').filter { it.contains('=') }.forEach { pair ->
            val (k, v) = pair.split('=', limit = 2)
            extra.put(JSONArray().put(android.net.Uri.decode(k)).put(android.net.Uri.decode(v)))
        }
        discover(android.net.Uri.decode(base), android.net.Uri.decode(type), android.net.Uri.decode(catalog), extra)
    }

    private val discoverAsks = java.util.concurrent.atomic.AtomicInteger()

    fun discover(base: String, type: String, catalog: String, extra: JSONArray = JSONArray()): Job {
        val mine = discoverAsks.incrementAndGet()
        return scope.launch {
            // (Home shows last time's rows before the page has started: a See All tapped then waits for
            // it rather than being lost. Of two asked for while it waited, the last one counts)
            engine.ready.first { it }
            if (mine != discoverAsks.get()) return@launch
            val request = JSONObject().put("base", base).put("path", JSONObject().put("resource", "catalog").put("type", type).put("id", catalog).put("extra", extra))
            ask("load", JSONObject().put("field", "discover").put("model", "CatalogWithFilters").put("args", JSONObject().put("request", request)))
        }
    }

    /** The same catalog with another genre (null: all) */
    fun discoverGenre(genre: String?) {
        val request = discover.value?.request ?: return
        val path = request.optJSONObject("path") ?: return
        val extra = JSONArray()
        path.optJSONArray("extra")?.let { old -> (0 until old.length()).mapNotNull { old.optJSONArray(it) }.filter { it.optString(0) != "genre" }.forEach { extra.put(it) } }
        if (genre != null) extra.put(JSONArray().put("genre").put(genre))
        discover(request.optString("base"), path.optString("type"), path.optString("id"), extra)
    }

    fun discoverMore() = scope.launch {
        ask("dispatch", JSONObject().put("field", "discover").put("action", JSONObject().put("action", "CatalogWithFilters").put("args", JSONObject().put("action", "LoadNextPage"))))
    }

    // ---------------------------------------------------------------------------------------------
    // Account and viewers

    /** Signs in; null when it worked, else what went wrong */
    suspend fun signIn(email: String, password: String): String? {
        ask("signIn", JSONObject().put("email", email).put("password", password))
        val answer = withTimeoutOrNull(20_000) {
            engine.events.filter { it.first == "UserAuthenticated" || it.first == "Error" }.first()
        } ?: return "StreamFlix couldn't connect. Check your connection and try again."
        if (answer.first == "UserAuthenticated") return null
        return answer.second?.optJSONObject("error")?.text("message") ?: "That email and password didn't work."
    }

    /**
     * Signs in with Facebook (accounts made with Facebook have no password), Stremio's own way:
     * [open] shows strem.io's Facebook page in the browser, and StreamFlix asks strem.io every 2 seconds,
     * for 5 minutes, whether it's done. Null when it worked, else what went wrong
     */
    suspend fun signInFacebook(open: (String) -> Unit): String? {
        val link = ask("facebookLink") as? JSONObject ?: return "StreamFlix couldn't connect. Check your connection and try again."
        open(link.optString("url"))
        val check = JSONObject().put("code", link.optString("code"))
        repeat(150) {
            delay(2_000)
            if (ask("facebookCheck", check) == true) {
                val signedIn = withTimeoutOrNull(20_000) { account.first { it?.signedIn == true } } != null
                return if (signedIn) null else "Facebook said yes, but Stremio didn't sign you in. Try again."
            }
        }
        return "Facebook didn't finish signing in. Try again."
    }

    fun signOut() = scope.launch {
        guest.value = false
        cache.edit().putBoolean("guest", false).apply()
        ask("signOut")
    }

    /** StreamFlix settings → Play videos in: another app (VLC, mpv…) rather than StreamFlix's player */
    val playInOtherApp = MutableStateFlow(cache.getBoolean("playInOtherApp", false))

    fun setPlayInOtherApp(on: Boolean) {
        playInOtherApp.value = on
        cache.edit().putBoolean("playInOtherApp", on).apply()
    }

    /** StreamFlix settings → Player → Turn with my phone (off: the player is always full screen, sideways) */
    val playerTurns = MutableStateFlow(cache.getBoolean("playerTurns", false))

    fun setPlayerTurns(on: Boolean) {
        playerTurns.value = on
        cache.edit().putBoolean("playerTurns", on).apply()
    }

    /** StreamFlix settings → Library in the tab bar: a Library tab beside Home, Discover… (off: it's under Profile) */
    val libraryTab = MutableStateFlow(cache.getBoolean("libraryTab", false))

    fun setLibraryTab(on: Boolean) {
        libraryTab.value = on
        cache.edit().putBoolean("libraryTab", on).apply()
    }

    /** Browsing without an account (Stremio allows it: no sync, no library on other devices) */
    val guest = MutableStateFlow(cache.getBoolean("guest", false))

    fun continueAsGuest() {
        guest.value = true
        cache.edit().putBoolean("guest", true).apply()
    }

    // ---------------------------------------------------------------------------------------------
    // Addons

    fun loadAddons() = scope.launch {
        ask("load", JSONObject().put("field", "installed_addons").put("model", "InstalledAddonsWithFilters").put("args", JSONObject().put("request", JSONObject().put("type", JSONObject.NULL))))
    }

    /** Stremio's addon lists: "official" or "community" */
    fun loadRemoteAddons(catalog: String) = scope.launch {
        val request = JSONObject().put("base", "https://v3-cinemeta.strem.io/manifest.json")
            .put("path", JSONObject().put("resource", "addon_catalog").put("type", "all").put("id", catalog).put("extra", JSONArray()))
        ask("load", JSONObject().put("field", "remote_addons").put("model", "CatalogWithFilters").put("args", JSONObject().put("request", request)))
    }

    /** Each returns null when it worked, else what went wrong */
    suspend fun install(addon: Addon): String? = attempt("addonInstall", JSONObject().put("transportUrl", addon.transportUrl)) { loadHome() }
    suspend fun uninstall(addon: Addon): String? = attempt("addonUninstall", JSONObject().put("transportUrl", addon.transportUrl)) { loadHome() }
    suspend fun installFromLink(url: String): String? = attempt("addonFromUrl", JSONObject().put("url", url)) { loadHome() }

    private suspend fun attempt(op: String, args: JSONObject, after: suspend () -> Unit): String? = try {
        engine.call(op, args)
        after()
        null
    } catch (e: Exception) {
        e.message ?: "That didn't work"
    }

    // ---------------------------------------------------------------------------------------------
    // Library (My List's See All)

    private val libraryAsks = java.util.concurrent.atomic.AtomicInteger()

    fun loadLibrary(type: String?): Job {
        val mine = libraryAsks.incrementAndGet()
        return scope.launch {
            // (as a See All: it waits for the page, and the last one asked for counts)
            engine.ready.first { it }
            if (mine != libraryAsks.get()) return@launch
            val request = JSONObject().put("type", type ?: JSONObject.NULL).put("sort", "lastwatched")
            ask("load", JSONObject().put("field", "library").put("model", "LibraryWithFilters").put("args", JSONObject().put("request", request)))
        }
    }

    fun libraryMore() = scope.launch {
        ask("dispatch", JSONObject().put("field", "library").put("action", JSONObject().put("action", "LibraryWithFilters").put("args", JSONObject().put("action", "LoadNextPage"))))
    }

    // ---------------------------------------------------------------------------------------------
    // Stremio's settings, Customise Home, reviews

    fun updateSettings(changes: JSONObject) = scope.launch { ask("updateSettings", JSONObject().put("changes", changes)) }

    fun saveLayout(layout: HomeLayout) = scope.launch {
        val data = JSONObject()
            .put("order", JSONArray(layout.order))
            .put("hidden", JSONArray(layout.hidden.toList()))
            .put("names", JSONObject(layout.names))
        this@Stremio.layout.value = layout
        dx("homeLayout.save", data)
        refreshExtras()
    }

    /** A title's scores and reviews (StreamFlix's Reviews: MDBList, Wikidata, Wikipedia, TMDB with the keys set) */
    suspend fun reviews(type: String, id: String): Reviews? =
        (engine.runCatching { call("dx", JSONObject().put("method", "phone.reviews").put("args", JSONArray().put(type).put(id)), 40_000) }.getOrNull() as? JSONObject)?.let(Reviews::from)

    // ---------------------------------------------------------------------------------------------
    // Watch party (StreamFlix's own: end-to-end encrypted, everyone streams from their own addons)

    suspend fun party(): JSONObject? = dx("phone.party.state") as? JSONObject

    /** Each returns null when it worked, else what went wrong */
    suspend fun startParty(name: String): String? = attempt("dx", JSONObject().put("method", "phone.party.start").put("args", JSONArray().put(name))) {}
    suspend fun joinParty(code: String, name: String): String? = attempt("dx", JSONObject().put("method", "phone.party.join").put("args", JSONArray().put(code).put(name))) {}
    fun rejoinParty() = scope.launch { dx("phone.party.rejoin") }
    fun leaveParty() = scope.launch { dx("phone.party.leave") }
    fun sayInParty(text: String) = scope.launch { dx("phone.party.say", text) }

    /** StreamFlix settings, as the TV lists them */
    suspend fun settings(): List<Setting> = (ask("settings") as? JSONArray).objects().map(Setting::from)

    /** Your stats (StreamFlix's Watch stats), or null when they're switched off */
    suspend fun stats(): JSONObject? = dx("phone.stats") as? JSONObject

    suspend fun saveSetting(key: String, value: Any?) {
        ask("saveSetting", JSONObject().put("key", key).put("value", value ?: JSONObject.NULL))
        refreshExtras()
    }

    fun chooseViewer(id: String) = scope.launch {
        dx("viewers.select", id)
        refreshExtras()
    }

    /** A new viewer (their own library, progress and stats), who's then watching */
    fun addViewer(name: String) = scope.launch {
        val added = dx("viewers.add", name.trim().take(20)) as? JSONObject
        added?.optString("id")?.takeIf { it.isNotEmpty() }?.let { dx("viewers.select", it) }
        refreshExtras()
    }

    /** (never the last one: StreamFlix always has someone watching) */
    fun removeViewer(id: String) = scope.launch {
        dx("viewers.remove", id)
        refreshExtras()
    }
}
