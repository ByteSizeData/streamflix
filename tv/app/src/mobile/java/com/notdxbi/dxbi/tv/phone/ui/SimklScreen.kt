package com.notdxbi.dxbi.tv.phone.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notdxbi.dxbi.tv.phone.SimklAccount
import com.notdxbi.dxbi.tv.phone.SimklItem
import com.notdxbi.dxbi.tv.phone.SimklList
import com.notdxbi.dxbi.tv.phone.SimklMeta
import com.notdxbi.dxbi.tv.phone.SimklSignIn
import com.notdxbi.dxbi.tv.phone.Stremio
import com.notdxbi.dxbi.tv.phone.Title
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Custom Lists' own first choice of type: every kind of list */
private val SIMKL_ALL = listOf("all" to "All")

/**
 * Simkl: its public lists and every genre (Discover, Genres), and with Simkl connected the viewer's
 * status lists and custom lists (My Lists, Custom Lists), by type, list, sort and year, with Simkl's
 * scores on the posters. All of it comes from the page's simklBrowse; a poster opens the title here.
 *
 * The tabs and filters are the first rows of the grid, so they scroll away with it: on a phone held
 * sideways there'd be no room left for posters under them otherwise.
 */
@Composable
fun SimklScreen(stremio: Stremio, startTab: String, startType: String, startList: String, onBack: () -> Unit, onOpen: (Title) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account by stremio.account.collectAsState()
    val viewer by stremio.viewer.collectAsState()
    val kids = viewer?.kids == true

    var meta by remember { mutableStateOf(stremio.simklMetaKept ?: SimklMeta.BUILT_IN) }
    // (whether the page has said how Simkl stands for this viewer: Connect and Disconnect wait for it)
    var known by remember { mutableStateOf(stremio.simklMetaKept != null) }

    // What's picked. Each tab keeps its own list, and its own sort where the sorts differ
    var tab by rememberSaveable { mutableStateOf(startTab.takeIf { id -> SimklMeta.BUILT_IN.tabs.any { it.first == id } } ?: "discover") }
    var type by rememberSaveable { mutableStateOf(startType.takeIf { id -> SimklMeta.BUILT_IN.types.any { it.first == id } } ?: "tv") }
    var kind by rememberSaveable { mutableStateOf(if (tab == "custom" && startType.isNotEmpty()) startType else "all") }
    var list by rememberSaveable { mutableStateOf(if (tab == "discover") startList else "") }
    var genre by rememberSaveable { mutableStateOf(if (tab == "genres") startList else "") }
    var status by rememberSaveable { mutableStateOf(if (tab == "mine") startList else "") }
    var customId by rememberSaveable { mutableStateOf(if (tab == "custom") startList else "") }
    var customName by rememberSaveable { mutableStateOf("") }
    var sortBrowse by rememberSaveable { mutableStateOf("") }
    var sortMine by rememberSaveable { mutableStateOf("") }
    var sortCustom by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }

    var genresBy by remember { mutableStateOf(stremio.simklGenresKept.toMap()) }
    var genresError by remember { mutableStateOf<String?>(null) }

    // What's in effect: only what the tab and type really offer (anything else is their first choice)
    val kinds = SIMKL_ALL + meta.types
    val lists = meta.lists[type].orEmpty()
    val statuses = meta.statuses[type].orEmpty()
    val genres = genresBy[type].orEmpty()
    val sorts = meta.sorts[if (tab == "genres") "discover" else tab].orEmpty()
    val l = list.takeIf { id -> lists.any { it.first == id } } ?: lists.firstOrNull()?.first.orEmpty()
    val st = status.takeIf { id -> statuses.any { it.first == id } } ?: statuses.firstOrNull()?.first.orEmpty()
    val g = genre.takeIf { slug -> genres.any { it.slug == slug } } ?: genres.firstOrNull()?.slug.orEmpty()
    val k = kind.takeIf { id -> kinds.any { it.first == id } } ?: "all"
    val sortPicked = when (tab) {
        "mine" -> sortMine
        "custom" -> sortCustom
        else -> sortBrowse
    }
    val s = sortPicked.takeIf { id -> sorts.any { it.first == id } } ?: sorts.firstOrNull()?.first.orEmpty()
    val y = year.takeIf { id -> meta.years.any { it.first == id } }.orEmpty()
    // Custom Lists: the lists as cards, then one of them as posters
    val inList = tab == "custom" && customId.isNotEmpty()
    val cardsView = tab == "custom" && !inList
    val shownType = if (tab == "custom") k else type
    // (nothing to ask for yet: Genres before its genres have come, Custom Lists before one is picked)
    val wanted: String? = when (tab) {
        "discover" -> l
        "genres" -> g.ifEmpty { null }
        "mine" -> st
        else -> customId.ifEmpty { null }
    }
    // (the viewer's own lists are theirs: kept apart from another viewer's)
    val key = wanted?.let { "$tab/$shownType/$it/$s/$y" + if (tab == "mine" || tab == "custom") "/${viewer?.id}" else "" }

    // What's shown. Back from a title finds it here from the first frame, so the grid is where it was left.
    // (the list on screen when the screen was last left: back from a title shows it again however old it
    // is, and only Refresh or another choice asks Simkl again. A list picked anew goes by simklKept's age)
    var left by rememberSaveable { mutableStateOf<String?>(null) }
    val first = remember { key?.let { if (it == left) stremio.simklBrowse[it] else stremio.simklKept(it) } }
    var shownKey by remember { mutableStateOf(if (first != null) key else null) }
    var items by remember { mutableStateOf<List<SimklItem>>(first?.items ?: emptyList()) }
    var page by remember { mutableIntStateOf(first?.page ?: 0) }
    var more by remember { mutableStateOf(first?.more ?: false) }
    var total by remember { mutableIntStateOf(first?.total ?: 0) }
    var note by remember { mutableStateOf(first?.note) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var needs by remember { mutableStateOf<String?>(null) }
    // (a later page that didn't come: what's there stays, with Try again under it)
    var moreError by remember { mutableStateOf<String?>(null) }
    // (bumped to ask again: Try again, Refresh, Simkl connected or disconnected)
    var again by remember { mutableIntStateOf(0) }
    // (each list picked is a new round: an answer for one left behind is dropped)
    var round by remember { mutableIntStateOf(0) }
    // (set by Refresh and Try again: the next first page is asked of Simkl afresh, past what the page keeps)
    var fresh by remember { mutableStateOf(false) }

    fun load(next: Int, refresh: Boolean = false) {
        val k0 = key ?: return
        val q = wanted ?: return
        if (loading) return
        loading = true
        moreError = null
        val mine = round
        val askTab = tab
        val askType = shownType
        val askSort = s
        val askYear = y
        scope.launch {
            val got = stremio.simklPage(askTab, askType, q, askSort, askYear, next, refresh)
            if (mine != round) return@launch
            loading = false
            if (next > 1 && got.items.isEmpty() && got.error != null) {
                moreError = got.error
                return@launch
            }
            val before = if (next == 1) 0 else items.size
            items = (if (next == 1) got.items else items + got.items).distinctBy { it.key }
            page = next
            // (a page with nothing new is the end: the grid only asks again when it grows)
            more = got.more && items.size > before
            if (next == 1) {
                total = got.total
                note = got.note
                needs = got.needs
            }
            error = if (items.isEmpty()) got.error else null
            if (items.isNotEmpty()) {
                val since = if (next == 1) System.currentTimeMillis() else stremio.simklBrowse[k0]?.at ?: System.currentTimeMillis()
                stremio.simklBrowse[k0] = Stremio.SimklBrowse(items, page, more, total, note, since)
            }
        }
    }

    LaunchedEffect(key, again) {
        round++
        loading = false
        error = null
        needs = null
        moreError = null
        val refresh = fresh
        fresh = false
        // (the first run after coming back: what was left on screen, however old)
        val kept = key?.let { if (again == 0 && it == left) stremio.simklBrowse[it] else stremio.simklKept(it) }
        shownKey = key
        left = key
        if (kept != null) {
            items = kept.items
            page = kept.page
            more = kept.more
            total = kept.total
            note = kept.note
        } else {
            items = emptyList()
            page = 0
            more = false
            total = 0
            note = null
            load(1, refresh)
        }
    }

    // What the screen offers, and how Simkl stands for this viewer (it's connected per viewer)
    LaunchedEffect(viewer?.id, again) {
        stremio.simklMeta()?.let {
            meta = it
            known = true
            stremio.simklMetaKept = it
        }
    }

    // A type's genres, the first time its Genres tab is opened
    LaunchedEffect(tab, type, again) {
        val asked = type
        if (tab != "genres" || !genresBy[asked].isNullOrEmpty()) return@LaunchedEffect
        genresError = null
        val got = stremio.simklGenres(asked)
        if (got.genres.isNotEmpty()) {
            stremio.simklGenresKept[asked] = got.genres
            genresBy = genresBy + (asked to got.genres)
        } else {
            genresError = got.error ?: "Simkl's genres didn't load. Try again."
        }
    }

    // The viewer's custom lists (null until they've come)
    val cardsKey = "${viewer?.id}/$k"
    var cards by remember { mutableStateOf(stremio.simklCardsKept(cardsKey)) }
    var cardsFor by remember { mutableStateOf(if (cards != null) cardsKey else null) }
    var cardsError by remember { mutableStateOf<String?>(null) }
    // (set by Refresh on Custom Lists: the cards are asked of Simkl afresh)
    var cardsFresh by remember { mutableStateOf(false) }
    var cardsNeeds by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab, cardsKey, again) {
        if (tab != "custom") return@LaunchedEffect
        val asked = cardsKey
        cardsError = null
        cardsNeeds = null
        val refresh = cardsFresh
        cardsFresh = false
        val kept = stremio.simklCardsKept(asked)
        cards = kept
        cardsFor = asked
        if (kept != null) return@LaunchedEffect
        val got = stremio.simklCustomLists(k, refresh)
        cardsNeeds = got.needs
        cardsError = got.error
        cards = got.lists
        if (got.needs == null && got.error == null) stremio.simklCards[asked] = Stremio.SimklCards(got.lists)
    }
    val cardsShown = cards.takeIf { cardsFor == cardsKey }
    // (a list opened by its id alone: its name comes with the cards)
    val listName = customName.ifEmpty { cardsShown?.firstOrNull { it.id == customId }?.name.orEmpty() }

    // A poster: the page says where the title opens (it looks that up on Simkl when the list didn't)
    var opening by remember { mutableStateOf<String?>(null) }
    val openJob = remember { arrayOfNulls<Job>(1) }
    fun open(item: SimklItem) {
        // (another poster tapped meanwhile: that one, not this)
        openJob[0]?.cancel()
        opening = item.key
        val mine = round
        openJob[0] = scope.launch {
            val got = stremio.simklOpen(item)
            opening = null
            // (they went on to another tab or list meanwhile: it isn't opened out of nowhere)
            if (mine != round) return@launch
            // (the page couldn't say, but the list had: that still opens it)
            val id = got.id.ifEmpty { item.id }
            if (id.isEmpty()) {
                Toast.makeText(context, got.error ?: "Couldn't open this title. Try again.", Toast.LENGTH_LONG).show()
                return@launch
            }
            onOpen(item.title.copy(id = id, type = got.type?.takeIf { got.id.isNotEmpty() } ?: item.type))
        }
    }

    fun refresh() {
        key?.let { stremio.simklBrowse.remove(it) }
        if (tab == "custom") { stremio.simklCards.remove(cardsKey); cardsFresh = true }
        fresh = true
        again++
    }

    var connecting by rememberSaveable { mutableStateOf(false) }
    // (opened because Custom Lists needs Simkl's newer sign-in: the saved client ID is an older app's)
    var connectNewer by rememberSaveable { mutableStateOf(false) }
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    if (connecting) SimklConnectSheet(stremio, meta.account.hasClientId, connectNewer) { connected ->
        connecting = false
        if (connected) {
            Toast.makeText(context, "Simkl is connected", Toast.LENGTH_SHORT).show()
            stremio.simklForgetMine()
            again++
        }
    }
    if (disconnecting) AlertDialog(
        onDismissRequest = { disconnecting = false },
        title = { Text("Disconnect Simkl?") },
        text = { Text("Your lists and custom lists leave StreamFlix, and what you watch is no longer marked on Simkl, until you connect again. Nothing on Simkl is deleted.", color = Dx.Muted) },
        confirmButton = {
            TextButton(onClick = {
                disconnecting = false
                scope.launch {
                    stremio.simklDisconnect()
                    stremio.simklForgetMine()
                    meta = meta.copy(account = SimklAccount(hasClientId = meta.account.hasClientId))
                    stremio.simklMetaKept = stremio.simklMetaKept?.copy(account = SimklAccount(hasClientId = meta.account.hasClientId))
                    again++
                }
            }) { Text("Disconnect") }
        },
        dismissButton = { TextButton(onClick = { disconnecting = false }) { Text("Cancel") } },
    )

    // Back, inside a custom list: to the lists
    BackHandler(enabled = inList) { customId = "" }

    val grid = rememberLazyGridState()
    val cardsGrid = rememberLazyGridState()
    val genreRow = rememberLazyListState()
    // (for a frame after another list is picked, the last one's posters are still held: they aren't shown)
    val settled = shownKey == key
    val shown = if (settled) items else emptyList()
    // More as the end comes near
    val nearEnd by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= grid.layoutInfo.totalItemsCount - 6 } == true } }
    LaunchedEffect(nearEnd, items.size, key, settled, more) {
        if (nearEnd && settled && items.isNotEmpty() && more && !loading && page > 0 && moreError == null) load(page + 1)
    }

    Column(Modifier.fillMaxSize().background(Dx.Background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScreenTitle("Simkl", onBack = { if (inList) customId = "" else onBack() }) {
            SimklMenu(meta.account.takeIf { known && !kids }, onRefresh = { refresh() }, onConnect = { connectNewer = meta.account.custom == "v2"; connecting = true }, onDisconnect = { disconnecting = true })
        }

        // The tabs and filters: the grid's first rows
        val header: LazyGridScope.() -> Unit = {
            simklRow("h:tabs") {
                Box(Modifier.simklEdgeToEdge()) {
                    Choices(meta.tabs.map { it.second }, meta.tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)) { i ->
                        val id = meta.tabs[i].first
                        // (Custom Lists again from inside one of them: back to all of them)
                        if (id == tab && inList) customId = "" else tab = id
                    }
                }
            }
            if (!inList) simklRow("h:types") {
                SimklPills(if (tab == "custom") kinds else meta.types, shownType) { id -> if (tab == "custom") kind = id else type = id }
            }
            when (tab) {
                "discover" -> if (lists.size > 1) simklRow("h:lists") { SimklPills(lists, l) { list = it } }
                "mine" -> if (statuses.size > 1) simklRow("h:statuses") { SimklPills(statuses, st) { status = it } }
                // (every genre of the type, in a row that slides sideways)
                "genres" -> if (genres.isNotEmpty()) simklRow("h:genres") { SimklPills(genres.map { it.slug to it.name }, g, genreRow) { genre = it } }
            }
            if (!cardsView && (tab != "genres" || genres.isNotEmpty())) simklRow("h:sort") {
                LazyRow(Modifier.simklEdgeToEdge(), contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (inList) item {
                        Pill(selected = false, onClick = { customId = "" }) { Text("‹ All lists", color = Dx.Text, style = MaterialTheme.typography.labelMedium) }
                    }
                    // (PickMenu's options are text to value: the choices' pairs the other way round)
                    if (sorts.isNotEmpty()) item {
                        PickMenu(sorts.firstOrNull { it.first == s }?.second ?: "Sort", sorts.map { it.second to it.first }) { pick ->
                            when (tab) {
                                "mine" -> sortMine = pick
                                "custom" -> sortCustom = pick
                                else -> sortBrowse = pick
                            }
                        }
                    }
                    if (meta.years.isNotEmpty()) item {
                        PickMenu(meta.years.firstOrNull { it.first == y }?.second ?: "Any year", meta.years.map { it.second to it.first }) { year = it }
                    }
                }
            }
            // (anime open by their Kitsu id, as in Anime Ultra)
            if (shownType == "anime" && account != null && !hasAnimeAddon(account?.addons.orEmpty())) simklRow("h:addon") {
                Box(Modifier.simklEdgeToEdge()) { AddAnimeAddon(stremio) }
            }
            val count = total.takeIf { settled && it > 0 }?.let { if (it == 1) "1 title" else "$it titles" }
            val line = listOfNotNull(count, note.takeIf { settled && shown.isNotEmpty() }).joinToString(" · ")
            if (!cardsView && (inList || line.isNotEmpty())) simklRow("h:about") {
                Column {
                    if (inList) Text(listName.ifEmpty { "Custom list" }, color = Dx.Text, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (line.isNotEmpty()) Text(line, color = Dx.Faint, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        val padding = PaddingValues(Gutter, 4.dp, Gutter, 24.dp + LocalBarSpace.current)
        if (cardsView) {
            val lists0 = cardsShown
            val need = cardsNeeds
            val problem = cardsError
            LazyVerticalGrid(
                state = cardsGrid,
                columns = GridCells.Adaptive(300.dp),
                contentPadding = padding,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                header()
                when {
                    need != null -> simklRow("s:needs") { SimklNeeds(need, problem, kids) { connectNewer = need == "v2"; connecting = true } }
                    lists0 == null -> simklRow("s:loading") { SimklLoading() }
                    lists0.isEmpty() && problem != null -> simklRow("s:error") { SimklNotice(problem, "Try again") { refresh() } }
                    lists0.isEmpty() -> simklRow("s:empty") { SimklNotice(if (k == "all") "No custom lists on Simkl yet" else "No custom lists of this kind yet") }
                    else -> items(lists0, key = { "list:${it.id}" }) { card ->
                        SimklListCard(card) {
                            customName = card.name
                            customId = card.id
                        }
                    }
                }
            }
        } else {
            val need = needs
            val problem = error
            val failed = moreError
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Adaptive(gridPosterWidth()),
                contentPadding = padding,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                header()
                when {
                    tab == "genres" && genres.isEmpty() -> {
                        val why = genresError
                        if (why != null) simklRow("s:error") { SimklNotice(why, "Try again") { refresh() } }
                        else simklRow("s:loading") { SimklLoading() }
                    }
                    !settled -> simklRow("s:loading") { SimklLoading() }
                    need != null -> simklRow("s:needs") { SimklNeeds(need, problem, kids) { connectNewer = need == "v2"; connecting = true } }
                    shown.isEmpty() && (loading || page == 0) -> simklRow("s:loading") { SimklLoading() }
                    shown.isEmpty() && problem != null -> simklRow("s:error") { SimklNotice(problem, "Try again") { refresh() } }
                    shown.isEmpty() -> simklRow("s:empty") { SimklNotice("Nothing in this list yet") }
                    else -> {
                        items(shown, key = { it.key }) { item -> SimklTile(item, busy = opening == item.key) { open(item) } }
                        if (loading) simklRow("s:more") { SimklLoading() }
                        if (failed != null) simklRow("s:moreError") { SimklNotice(failed, "Try again") { load(page + 1) } }
                    }
                }
            }
        }
    }
}

/** One of the grid's rows that runs its whole width (the tabs and filters, and what's said instead of posters) */
private fun LazyGridScope.simklRow(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

/**
 * A heading row runs from edge to edge, past the gutters the grid keeps for its posters: its pills
 * slide under the screen's edge, and its own padding brings the gutter back.
 */
private fun Modifier.simklEdgeToEdge(): Modifier = layout { measurable, constraints ->
    if (!constraints.hasBoundedWidth) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val gutter = Gutter.roundToPx()
    val wide = constraints.maxWidth + gutter * 2
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-gutter, 0) }
}

/** A row of pills where one is chosen (id to name), sliding sideways when they don't all fit */
@Composable
private fun SimklPills(options: List<Pair<String, String>>, selected: String, state: LazyListState = rememberLazyListState(), onPick: (String) -> Unit) {
    LazyRow(Modifier.simklEdgeToEdge(), state = state, contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options) { (id, name) ->
            Pill(selected = id == selected, onClick = { onPick(id) }) { Text(name, color = Dx.Text, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
        }
    }
}

/** A poster with its name, and its year and Simkl's line about it under that; [busy] while the page finds where it opens */
@Composable
private fun SimklTile(item: SimklItem, busy: Boolean, onClick: () -> Unit) {
    Column(Modifier.padding(bottom = 4.dp)) {
        Box {
            PosterTile(item.title, onClick = onClick)
            if (busy) Box(Modifier.matchParentSize().clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Dx.Text, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        Text(item.name, color = Dx.Text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        val under = listOfNotNull(item.year?.toString(), item.sub.ifEmpty { null }).joinToString(" · ")
        if (under.isNotEmpty()) Text(under, color = Dx.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** One of the viewer's custom lists: its name, how many titles, and a strip of their posters */
@Composable
private fun SimklListCard(list: SimklList, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Dx.Surface).clickable(onClick = onClick).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(list.name, color = Dx.Text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val of = when (list.kind) {
                    "tv" -> "TV Shows"
                    "anime" -> "Anime"
                    "movies" -> "Movies"
                    "mixed" -> "Mixed"
                    else -> null
                }
                Text(listOfNotNull(if (list.count == 1) "1 title" else "${list.count} titles", of).joinToString(" · "), color = Dx.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Dx.Faint)
        }
        val posters = list.posters.take(5)
        if (posters.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                posters.forEach { url -> Art(url, "", Modifier.weight(1f, fill = false).widthIn(max = 64.dp).aspectRatio(2f / 3f), RoundedCornerShape(4.dp)) }
            }
        }
    }
}

/** What's said where the posters would be, with a button when there's something to do about it */
@Composable
private fun SimklNotice(text: String, button: String? = null, filled: Boolean = false, onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = Dx.Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        if (button != null) {
            Spacer(Modifier.height(14.dp))
            OutlineButton(button, Modifier.width(200.dp), filled = filled, onClick = onClick)
        }
    }
}

/** A tab that can't load yet, and why: Simkl not connected, an older sign-in, or a free Simkl account */
@Composable
private fun SimklNeeds(needs: String, said: String?, kids: Boolean, onConnect: () -> Unit) {
    // (Simkl is off for a kids viewer: nothing to connect)
    val connect = if (kids) null else "Connect Simkl"
    when (needs) {
        "signin" -> SimklNotice(said ?: "Connect Simkl to see your lists", connect, filled = true, onClick = onConnect)
        "v2" -> SimklNotice(said ?: "Custom lists need Simkl's newer sign-in. Reconnect Simkl to see them.", connect, filled = true, onClick = onConnect)
        "premium" -> SimklNotice(said ?: "Simkl only shares custom lists with PRO and VIP accounts.")
        else -> SimklNotice(said ?: "This list can't be shown right now.")
    }
}

@Composable
private fun SimklLoading() {
    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = Dx.Accent, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

/** The screen's menu: Refresh, and connecting or disconnecting Simkl ([account] null until the page has said how it stands) */
@Composable
private fun SimklMenu(account: SimklAccount?, onRefresh: () -> Unit, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = Dx.Text) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (account != null && account.connected && account.name.isNotEmpty()) {
                val plan = if (account.plan == "pro" || account.plan == "vip") " (${account.plan.uppercase()})" else ""
                DropdownMenuItem(text = { Text("Connected as ${account.name}$plan", color = Dx.Muted) }, onClick = {}, enabled = false)
            }
            DropdownMenuItem(text = { Text("Refresh") }, onClick = { open = false; onRefresh() })
            if (account != null) {
                if (account.connected) DropdownMenuItem(text = { Text("Disconnect Simkl") }, onClick = { open = false; onDisconnect() })
                else DropdownMenuItem(text = { Text("Connect Simkl") }, onClick = { open = false; onConnect() })
            }
        }
    }
}

/**
 * Connect Simkl, as a sheet: the viewer's own Simkl client ID when none is saved, then a code to type
 * on Simkl's own site (so the Simkl password never comes near StreamFlix). The page does the signing in
 * and keeps the key; this shows where it has got to, asking about once a second while a code waits.
 * [newerKey]: opened because Custom Lists needs Simkl's newer sign-in, which an older app's client ID
 * can't give (another is asked for). [onClose] is told whether Simkl is now connected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimklConnectSheet(stremio: Stremio, hasClientId: Boolean, newerKey: Boolean, onClose: (connected: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var clientId by rememberSaveable { mutableStateOf("") }
    // (a saved client ID that Simkl turned down: another can be pasted)
    var askId by rememberSaveable { mutableStateOf(!hasClientId || newerKey) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // the code to type, while Simkl waits for it
    var waiting by remember { mutableStateOf<SimklSignIn?>(null) }

    // (a sign-in begun before that's still waiting: its code again)
    LaunchedEffect(Unit) {
        val now = stremio.simklConnecting()
        if (waiting == null && !busy && now != null && now.state == "waiting" && now.code.isNotEmpty()) waiting = now
    }
    val isWaiting = waiting != null
    LaunchedEffect(isWaiting) {
        if (!isWaiting) return@LaunchedEffect
        var idle = 0
        while (true) {
            delay(1000)
            // (no answer this time: asked again)
            val now = stremio.simklConnecting() ?: continue
            when (now.state) {
                "connected" -> {
                    onClose(true)
                    return@LaunchedEffect
                }
                "failed" -> {
                    waiting = null
                    problem = now.error ?: "Simkl didn't finish signing in. Try again."
                    return@LaunchedEffect
                }
                "waiting" -> {
                    idle = 0
                    if (now.code.isNotEmpty() && now.code != waiting?.code) waiting = now
                }
                // (stopped somewhere else, or the page started again and has forgotten it)
                else -> if (++idle >= 3) {
                    waiting = null
                    problem = "The sign-in stopped. Try again."
                    return@LaunchedEffect
                }
            }
        }
    }

    fun close() {
        if (waiting != null || busy) stremio.simklCancelConnect()
        onClose(false)
    }

    fun start() {
        if (busy) return
        val id = clientId.trim()
        if (!hasClientId && id.isEmpty()) {
            problem = "Paste your Simkl client ID first."
            return
        }
        busy = true
        problem = null
        scope.launch {
            val got = stremio.simklConnect(id)
            busy = false
            if (got.state == "waiting") {
                waiting = got
            } else {
                problem = got.error ?: "Simkl didn't give a code. Try again."
                askId = true
            }
        }
    }

    val code = waiting
    ModalBottomSheet(onDismissRequest = { close() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Dx.Surface) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = Gutter)
                .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 20.dp),
        ) {
            Text("Connect Simkl", style = MaterialTheme.typography.headlineMedium, color = Dx.Text)
            Text("Your lists and custom lists from Simkl, here in StreamFlix", color = Dx.Muted, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(18.dp))
            if (code != null) {
                val address = code.url.removePrefix("https://").removePrefix("www.").substringBefore('?').trimEnd('/')
                Text("Enter this code at $address, signed in to your Simkl account:", color = Dx.Muted, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(code.code, color = Dx.Text, fontWeight = FontWeight.Black, fontSize = 32.sp, letterSpacing = 3.sp, modifier = Modifier.weight(1f))
                    OutlineButton("Copy", Modifier.width(80.dp)) {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Simkl code", code.code))
                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Dx.Accent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Waiting for Simkl… the code is good for 15 minutes.", color = Dx.Faint, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(16.dp))
                OutlineButton("Open $address", Modifier.fillMaxWidth(), filled = true) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.url))) }
                }
                Spacer(Modifier.height(10.dp))
                OutlineButton("Cancel", Modifier.fillMaxWidth()) { close() }
            } else {
                if (askId) {
                    if (newerKey && hasClientId) Text(
                        "Custom lists need a Simkl app made for its newer sign-in, and the saved client ID is an older app's. Create a new app as below and paste its Client ID (left empty, the saved one is tried again).",
                        color = Dx.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Text(
                        "Simkl needs a free app key of your own. Sign in at simkl.com/settings/developer, create a new app (any name, say \"StreamFlix\"; choose a TV, device or command-line type if it asks; if it wants a redirect address, use urn:ietf:wg:oauth:2.0:oob), and paste its Client ID here.",
                        color = Dx.Muted, style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("It only ever goes to Simkl.", color = Dx.Muted, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.padding(top = 4.dp)) {
                        TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://simkl.com/settings/developer/"))) } }) {
                            Text("Open simkl.com/settings/developer", color = Dx.Text)
                        }
                        TextButton(onClick = {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Redirect address", "urn:ietf:wg:oauth:2.0:oob"))
                            Toast.makeText(context, "Redirect address copied", Toast.LENGTH_SHORT).show()
                        }) { Text("Copy the redirect address", color = Dx.Muted) }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        clientId, { clientId = it.trim() },
                        label = { Text(if (hasClientId) "Another Simkl client ID (empty: the one saved)" else "Simkl client ID") },
                        singleLine = true,
                        // (a key: not for the keyboard to learn or correct)
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("You sign in on Simkl's own site, with a code to type there: your Simkl password never comes near StreamFlix.", color = Dx.Muted, style = MaterialTheme.typography.bodyMedium)
                }
                problem?.let { Text(it, color = Dx.Accent, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp)) }
                Spacer(Modifier.height(16.dp))
                OutlineButton(if (busy) "Asking Simkl for a code…" else if (problem != null) "Try again" else "Connect", Modifier.fillMaxWidth(), filled = true) { start() }
                Spacer(Modifier.height(10.dp))
                OutlineButton("Cancel", Modifier.fillMaxWidth()) { close() }
            }
        }
    }
}
