import SwiftUI

/**
 * Simkl: its public lists and every genre, and the viewer's own lists there (their status lists and
 * their custom lists), each poster with its scores. All of it is the page's (window.__dxbi.simklBrowse):
 * the tabs, the choices under them, the titles. A tab that needs Simkl connected says so, with the way in.
 */
struct SimklView: View {
    @Environment(Stremio.self) private var stremio
    @Environment(\.horizontalSizeClass) private var sizeClass
    /** What is shown: the tab, the type and the choices under them */
    @State var query = SimklQuery()
    /** The choices as they were left in each tab and type ("tab/type"), for coming back to them */
    @State private var left: [String: SimklQuery] = [:]
    /** The type last shown outside Custom Lists (which has "All" as well) */
    @State private var plainType = "tv"
    @State private var customLists: [SimklCustomList] = []
    @State private var items: [SimklItem] = []
    @State private var page = 0
    @State private var more = false
    @State private var total = 0
    @State private var note: String?
    @State private var loading = false
    @State private var error: String?
    /** A later page that didn't come (the pages before it stay) */
    @State private var pageError: String?
    /** Later pages in a row that brought only titles already shown */
    @State private var idlePages = 0
    @State private var genreError: String?
    /** Why this tab can't load: "signin", "v2", "premium" */
    @State private var needs: String?
    /** Each choice is a new round: an answer for one left behind is dropped */
    @State private var round = 0
    /** What is on screen: coming back from a title doesn't load it again */
    @State private var shown: String?
    /** Try Again and Refresh: the same choice, asked for again */
    @State private var again = 0
    /** Set by Try Again and Refresh: the next first page is asked of Simkl afresh */
    @State private var fresh = false
    @State private var connecting = false
    /** Connect Simkl was opened because Custom Lists needs Simkl's newer sign-in: another client ID is asked for */
    @State private var connectNewer = false
    @State private var disconnecting = false
    /** The title a poster opens (pushed once the page has said what it is in Stremio) */
    @State private var opened: TitleRef?
    /** The poster being looked up */
    @State private var opening: String?

    private var meta: SimklMeta { stremio.simklMeta }
    /** A kids profile: Simkl is off for it, so there's nothing to connect */
    private var kids: Bool { stremio.viewer?.kids == true }
    /** The viewer's own lists (the other two tabs are Simkl's public ones) */
    private var userTab: Bool { query.tab == "mine" || query.tab == "custom" }
    /** Custom Lists before one is picked: their lists show, not a grid */
    private var pickingList: Bool { query.tab == "custom" && query.list.isEmpty }

    private var typeOptions: [SimklOption] {
        query.tab == "custom" ? [SimklOption(id: "all", name: "All")] + meta.types : meta.types
    }

    /** The tab's own choices: Discover's lists, the genres, My Lists' statuses */
    private var listOptions: [SimklOption] {
        switch query.tab {
        case "discover": return meta.lists[query.type] ?? []
        case "genres": return stremio.simklGenreLists[query.type] ?? []
        case "mine": return meta.statuses[query.type] ?? []
        default: return []
        }
    }

    private var sortOptions: [SimklOption] {
        let tab = query.tab == "genres" ? "discover" : query.tab
        return meta.sorts[tab] ?? []
    }

    /** The choice that shows as picked: theirs, or the first there is (what the page gives when none is made) */
    private var listShown: String {
        if query.tab == "custom" { return query.list }
        let options = listOptions
        if options.contains(where: { $0.id == query.list }) { return query.list }
        return options.first?.id ?? ""
    }

    private var sortShown: String {
        let options = sortOptions
        if options.contains(where: { $0.id == query.sort }) { return query.sort }
        return options.first?.id ?? ""
    }

    /** What the page is asked for: their choices, with the first there is for one not made */
    private var asked: SimklQuery {
        var q = query
        q.list = listShown
        q.sort = sortShown
        return q
    }

    /** Genres, before the page has said which there are: nothing to ask for yet */
    private var awaitingGenres: Bool { query.tab == "genres" && listShown.isEmpty }
    /** The type whose genres are wanted ("": none, another tab is open) */
    private var genresFor: String { query.tab == "genres" ? query.type : "" }
    /** What is shown, as the kept grids go by (their own lists are kept apart each time their Simkl changes) */
    private var key: String { userTab ? "\(asked.key)#\(stremio.simklEpoch)" : asked.key }
    private var listsKey: String { "\(query.type)#\(stremio.simklEpoch)" }
    private var mark: String { "\(key)|\(again)" }

    /** The custom list that is open, when its name is known */
    private var openList: SimklCustomList? {
        guard query.tab == "custom", !query.list.isEmpty else { return nil }
        return customLists.first(where: { $0.id == query.list })
    }

    /** "500 titles · Updated 2 hours ago" */
    private var summary: String {
        let count: String? = total > 0 ? (total == 1 ? "1 title" : "\(total) titles") : nil
        return [count, note].compactMap { $0 }.joined(separator: " · ")
    }

    private var connectedAs: String {
        let plan = meta.plan == "vip" ? " (VIP)" : meta.plan == "pro" ? " (PRO)" : ""
        return (meta.name.isEmpty ? "Simkl is connected" : "Connected as \(meta.name)") + plan
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                pills(meta.tabs, selected: query.tab) { setTab($0) }
                pills(typeOptions, selected: query.type) { setType($0) }
                if query.tab != "custom", !listOptions.isEmpty {
                    pills(listOptions, selected: listShown) { setList($0) }
                }
                if let list = openList {
                    Text(list.name).font(.title3.bold()).lineLimit(1).padding(.horizontal, 16)
                }
                if !pickingList { filters }
                content
            }
            .padding(.bottom, 40)
        }
        .screenBackground()
        .navigationTitle("Simkl")
        .navigationDestination(item: $opened) { TitleView(ref: $0) }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { account }
        }
        .sheet(isPresented: $connecting) { SimklConnect(newerKey: connectNewer) }
        .alert("Disconnect Simkl?", isPresented: $disconnecting) {
            Button("Disconnect", role: .destructive) { disconnect() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("StreamFlix forgets this viewer's Simkl sign-in. Nothing changes on Simkl itself.")
        }
        // (the sheet closed: whether Simkl is connected now is the page's to say)
        .onChange(of: connecting) { _, open in
            if !open { Task { _ = await stremio.loadSimklMeta() } }
        }
        .task { _ = await stremio.loadSimklMeta() }
        .task(id: "\(genresFor)|\(again)") { await loadGenres() }
        .task(id: mark) { showChoice() }
    }

    // MARK: What it draws

    /// The overflow: Refresh, and who is connected with Disconnect, or the way in
    private var account: some View {
        Menu {
            Button { reload() } label: { Label("Refresh", systemImage: "arrow.clockwise") }
            // (Simkl is off for a kids profile: nothing to connect or disconnect)
            if !kids {
                if meta.connected {
                    Section(connectedAs) {
                        Button(role: .destructive) { disconnecting = true } label: { Label("Disconnect Simkl", systemImage: "xmark.circle") }
                    }
                } else {
                    Button {
                        connectNewer = meta.custom == "v2"
                        connecting = true
                    } label: { Label("Connect Simkl", systemImage: "link") }
                }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("Simkl account")
    }

    /// A row of choices, one of them picked (the tabs, the types, a tab's lists)
    private func pills(_ options: [SimklOption], selected: String, pick: @escaping (String) -> Void) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(options) { option in
                    Button { pick(option.id) } label: {
                        Text(option.name).font(.subheadline.weight(.semibold)).padding(.horizontal, 6)
                    }
                    .dxGlassButton()
                    .tint(option.id == selected ? .white : nil)
                    .opacity(option.id == selected ? 1 : 0.75)
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
    }

    /// Sort and Year; inside one of their custom lists, the way back to all of them first
    private var filters: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                if query.tab == "custom" {
                    Button { openCustom("") } label: {
                        Label("All lists", systemImage: "chevron.left").font(.subheadline.weight(.semibold)).padding(.horizontal, 6)
                    }
                    .dxGlassButton()
                }
                if !sortOptions.isEmpty {
                    menu("Sort", icon: "arrow.up.arrow.down", options: sortOptions, selected: sortShown) { query.sort = $0 }
                }
                if !meta.years.isEmpty {
                    menu("Year", icon: "calendar", options: meta.years, selected: query.year) { query.year = $0 }
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
    }

    /// One menu: its choices, a tick on the one chosen
    private func menu(_ title: String, icon: String, options: [SimklOption], selected: String, choose: @escaping (String) -> Void) -> some View {
        let name: String = options.first(where: { $0.id == selected })?.name ?? title
        return Menu {
            ForEach(options) { option in
                Button { choose(option.id) } label: {
                    if option.id == selected { Label(option.name, systemImage: "checkmark") } else { Text(option.name) }
                }
            }
        } label: {
            Label(name, systemImage: icon).font(.subheadline.weight(.semibold)).padding(.horizontal, 6)
        }
        .dxGlassButton()
    }

    @ViewBuilder
    private var content: some View {
        if let needs {
            SimklNeeds(needs: needs, sentence: error, kids: kids) {
                connectNewer = needs == "v2"
                connecting = true
            }
                .padding(.horizontal, 16)
        } else if pickingList {
            listCards
        } else if awaitingGenres {
            if let genreError {
                failure(genreError) { reload() }
            } else {
                spinner
            }
        } else if let error, items.isEmpty, !loading {
            failure(error) { reload() }
        } else if items.isEmpty, !loading, page > 0 {
            Text("Nothing in this list yet").font(.subheadline).foregroundStyle(Dx.muted).padding(16)
        } else {
            if !summary.isEmpty {
                Text(summary).font(.footnote).foregroundStyle(Dx.faint).padding(.horizontal, 16)
            }
            grid
            if loading {
                spinner
            } else if let pageError {
                failure(pageError) { load(page + 1) }
            }
        }
    }

    private var spinner: some View {
        ProgressView().frame(maxWidth: .infinity).padding(24)
    }

    /// What went wrong, as the page says it, and the way to ask again
    private func failure(_ words: String, retry: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(words).font(.subheadline).foregroundStyle(Dx.muted)
            Button("Try Again", action: retry).dxGlassButton()
        }
        .padding(16)
    }

    /// The posters, as many to a line as fit (PosterGrid's sizes), the next page asked for at the last one
    private var grid: some View {
        let least = Posters.shared.gridWidth(regular: sizeClass == .regular)
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: least, maximum: least * 1.55), spacing: 12, alignment: .top)], spacing: 14) {
            ForEach(items) { item in
                Button { open(item) } label: { SimklPoster(item: item, width: least, busy: opening == item.id) }
                    .buttonStyle(.plain)
                    .onAppear {
                        if item.id == items.last?.id, more, !loading, pageError == nil, page > 0 { load(page + 1) }
                    }
            }
        }
        .padding(.horizontal, 16)
    }

    /// Custom Lists: each of their lists as a card; one tapped shows its titles
    @ViewBuilder
    private var listCards: some View {
        if loading {
            spinner
        } else if customLists.isEmpty {
            if let error {
                failure(error) { reload() }
            } else {
                Text("No custom lists here yet").font(.subheadline).foregroundStyle(Dx.muted).padding(16)
            }
        } else {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 280), spacing: 12, alignment: .top)], spacing: 12) {
                ForEach(customLists) { list in
                    Button { openCustom(list.id) } label: { SimklListCard(list: list) }
                        .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
    }

    // MARK: What it does

    /// Another tab: the same type where it has one (Custom Lists starts on every kind of list)
    private func setTab(_ tab: String) {
        guard tab != query.tab else { return }
        if tab == "custom" {
            go(tab, "all")
        } else if query.tab == "custom" {
            go(tab, plainType)
        } else {
            go(tab, query.type)
        }
    }

    private func setType(_ type: String) {
        // (inside one of their lists, a type goes back to the lists, of that type)
        guard type != query.type || (query.tab == "custom" && !query.list.isEmpty) else { return }
        go(query.tab, type)
    }

    /// A tab and type: with the choices that were left there, else from their start
    private func go(_ tab: String, _ type: String) {
        left["\(query.tab)/\(query.type)"] = query
        var next = SimklQuery(tab: tab, type: type)
        // (Custom Lists opens on the lists, not inside the one that was open)
        if tab != "custom", let was = left["\(tab)/\(type)"] { next = was }
        query = next
    }

    /// A list of Discover's, a genre, a status (the sort and the year stay as they are)
    private func setList(_ id: String) {
        guard id != listShown else { return }
        query.list = id
    }

    /// Custom Lists: into one of their lists, or ("") back to all of them
    private func openCustom(_ id: String) {
        var next = query
        next.list = id
        next.sort = ""
        next.year = ""
        query = next
    }

    /// The choice on screen changed, or was asked for again: as it was left when it was open before, else from its start
    private func showChoice() {
        let mark = self.mark
        if shown == mark { return }
        shown = mark
        round += 1
        idlePages = 0
        loading = false
        error = nil
        pageError = nil
        needs = nil
        let refresh = fresh
        fresh = false
        if query.tab != "custom", query.type != "all" { plainType = query.type }
        if pickingList {
            clear()
            if let kept = stremio.simklLists[listsKey] {
                customLists = kept
            } else {
                customLists = []
                loadLists(refresh: refresh)
            }
        } else if awaitingGenres {
            clear()
        } else if let kept = stremio.simklBrowse[key] {
            items = kept.items
            page = kept.page
            more = kept.more
            total = kept.total
            note = kept.note
        } else {
            clear()
            load(1, refresh: refresh)
        }
    }

    private func clear() {
        items = []
        page = 0
        more = false
        total = 0
        note = nil
    }

    private func load(_ next: Int, refresh: Bool = false) {
        guard !loading else { return }
        loading = true
        pageError = nil
        let mine = round
        let key = self.key
        let want = asked
        Task {
            let got = await stremio.simklPage(want, page: next, refresh: refresh)
            // (a newer round owns `loading` now)
            guard mine == round else { return }
            loading = false
            if next > 1, got.items.isEmpty, let problem = got.error {
                // (a later page that didn't come: what is shown stays, with the way to ask for it again)
                pageError = problem
                return
            }
            let before = next == 1 ? 0 : items.count
            var seen = Set<String>()
            items = (next == 1 ? got.items : items + got.items).filter { seen.insert($0.id).inserted }
            page = next
            // (a later page of titles already shown: no new poster comes into view to ask for the one after,
            // so it is asked for here, three such pages in a row at most)
            let grew = next == 1 || items.count > before
            idlePages = grew ? 0 : idlePages + 1
            more = got.more && !got.items.isEmpty && idlePages < 3
            if next == 1 {
                total = got.total
                note = got.note
            }
            needs = items.isEmpty ? got.needs : nil
            error = items.isEmpty ? got.error : nil
            if !items.isEmpty { stremio.simklBrowse[key] = SimklGrid(items: items, page: page, more: more, total: total, note: note) }
            if !grew, more { load(next + 1) }
        }
    }

    private func loadLists(refresh: Bool = false) {
        guard !loading else { return }
        loading = true
        let mine = round
        let kind = query.type
        let key = listsKey
        Task {
            let got = await stremio.simklCustomLists(kind, refresh: refresh)
            guard mine == round else { return }
            loading = false
            customLists = got.lists
            needs = got.lists.isEmpty ? got.needs : nil
            error = got.lists.isEmpty ? got.error : nil
            if !got.lists.isEmpty { stremio.simklLists[key] = got.lists }
        }
    }

    /// The genres of the type that is open, when the Genres tab is
    private func loadGenres() async {
        let type = genresFor
        genreError = nil
        guard !type.isEmpty, (stremio.simklGenreLists[type] ?? []).isEmpty else { return }
        let got = await stremio.simklGenres(type)
        if Task.isCancelled { return }
        if got.genres.isEmpty { genreError = got.error ?? "Simkl's genres didn't load. Try again." }
    }

    /// Try Again and Refresh: what is on screen from its start, whatever was kept of it
    private func reload() {
        stremio.simklBrowse[key] = nil
        if pickingList { stremio.simklLists[listsKey] = nil }
        fresh = true
        again += 1
    }

    /// A poster: the page says what the title is in Stremio (it looks it up when the list didn't have it), then it opens
    private func open(_ item: SimklItem) {
        guard opening == nil else { return }
        opening = item.id
        let mine = round
        Task {
            let found = await stremio.simklOpen(item)
            opening = nil
            // (they went on to another list meanwhile)
            guard mine == round else { return }
            if let ref = found.ref {
                opened = ref
            } else {
                stremio.show(found.error ?? "Simkl couldn't find that title.")
            }
        }
    }

    private func disconnect() {
        Task { await stremio.simklDisconnect() }
    }
}

/** A poster on a Simkl grid: the art with its scores, then the name, the year and a line about it */
struct SimklPoster: View {
    var item: SimklItem
    var width: CGFloat
    var busy = false

    /// "2024 · Ended · 26 eps": the year, then what the page says about it
    private var line: String {
        let sub: String? = item.sub.isEmpty ? nil : item.sub
        return [item.title.year, sub].compactMap { $0 }.joined(separator: " · ")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Color.clear
                .aspectRatio(2 / 3, contentMode: .fit)
                .overlay { Art(url: item.title.art) }
                .clipShape(.rect(cornerRadius: 14))
                .overlay(alignment: .topLeading) { PosterBadges(title: item.title, width: width) }
                .overlay {
                    if busy {
                        ProgressView().padding(14).background(.black.opacity(0.6), in: .circle)
                    }
                }
            Text(item.title.name).font(.footnote.weight(.semibold)).lineLimit(1)
            Text(line.isEmpty ? " " : line).font(.caption2).foregroundStyle(Dx.muted).lineLimit(1).minimumScaleFactor(0.8)
        }
        .contentShape(.rect)
    }
}

/** One of their custom lists: its name, how many titles, and the first of its posters */
struct SimklListCard: View {
    var list: SimklCustomList

    /// "24 titles · Anime"
    private var about: String {
        let count = list.count == 1 ? "1 title" : "\(list.count) titles"
        switch list.kind {
        case "tv": return "\(count) · TV Shows"
        case "anime": return "\(count) · Anime"
        case "movies": return "\(count) · Movies"
        default: return count
        }
    }

    var body: some View {
        let posters = Array(list.posters.prefix(5))
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(list.name).font(.headline).lineLimit(1)
                    Text(about).font(.footnote).foregroundStyle(Dx.muted).lineLimit(1)
                }
                Spacer(minLength: 8)
                Image(systemName: "chevron.right").font(.footnote.weight(.bold)).foregroundStyle(Dx.muted)
            }
            if !posters.isEmpty {
                // (five places, so a list with fewer posters has them the same size)
                HStack(spacing: 6) {
                    ForEach(0..<5, id: \.self) { i in
                        Color.clear
                            .aspectRatio(2 / 3, contentMode: .fit)
                            .overlay {
                                if i < posters.count { Art(url: URL(string: posters[i])) }
                            }
                            .clipShape(.rect(cornerRadius: 8))
                            .frame(maxWidth: 72)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .dxGlass(in: .rect(cornerRadius: 18))
        .contentShape(.rect(cornerRadius: 18))
    }
}

/** A tab that can't load, and why; with the way in when connecting Simkl would mend it */
struct SimklNeeds: View {
    /** "signin", "v2" or "premium" */
    var needs: String
    /** The page's own sentence, when it sent one */
    var sentence: String?
    /** A kids profile: Simkl is off for it, so no Connect */
    var kids = false
    var connect: () -> Void

    private var words: String {
        if let sentence { return sentence }
        switch needs {
        case "v2": return "Custom lists need Simkl's newer sign-in. Reconnect Simkl to see them."
        case "premium": return "Simkl only shares custom lists with PRO and VIP accounts."
        default: return "Connect Simkl to see your lists."
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(words).font(.subheadline).foregroundStyle(Dx.muted)
            if needs == "signin" || needs == "v2", !kids {
                PrimaryPill(label: "Connect Simkl", icon: "link", action: connect).frame(maxWidth: 320)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .dxGlass(in: .rect(cornerRadius: 18))
    }
}

/**
 * Connecting Simkl: the viewer's own Simkl client ID when none is kept, then a code to type at
 * simkl.com/pin in the browser (the Simkl password never comes near StreamFlix). The page does the signing
 * in (simklBrowse.connect) and is asked where it stands about once a second (simklBrowse.connecting).
 */
struct SimklConnect: View {
    /** Opened because Custom Lists needs Simkl's newer sign-in, which the kept client ID (an older Simkl app's) can't give */
    var newerKey = false
    @Environment(Stremio.self) private var stremio
    @Environment(\.dismiss) private var dismiss
    @State private var clientId = ""
    @State private var busy = false
    @State private var signIn = SimklSignIn()
    /** They asked to give another client ID (the one kept may be why the last try failed) */
    @State private var otherKey = false
    @State private var copied = false

    private var typed: String { clientId.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var hasKey: Bool { stremio.simklMeta.hasClientId }
    private var asksKey: Bool { !hasKey || otherKey || newerKey }
    /** The client ID kept is an older Simkl app's: a new app's is wanted */
    private var newerApp: Bool { newerKey && hasKey }
    private var keyHeader: String { newerApp ? "A newer Simkl client ID" : "Your Simkl client ID" }
    private var keyFooter: String {
        let how = "create a new app (any name; choose a TV, device or command-line type if it asks; if it wants a redirect address, use urn:ietf:wg:oauth:2.0:oob)"
        if newerApp {
            return "Custom lists need a Simkl app made for its newer sign-in, and the client ID kept is an older app's. Sign in at simkl.com/settings/developer, \(how), then paste its Client ID here. Left empty, the one kept is tried again. It only ever goes to Simkl."
        }
        return "Simkl needs a free app key of your own. Sign in at simkl.com/settings/developer and \(how), then paste its Client ID here. It only ever goes to Simkl."
    }
    private var waiting: Bool { signIn.state == "waiting" }
    private var failed: Bool { signIn.state == "failed" }
    private var connectLabel: String { busy ? "Asking Simkl for a code…" : failed ? "Try Again" : "Connect Simkl" }

    /** Where the code is typed: the address Simkl gave when it is one of Simkl's own, else simkl.com/pin */
    private var pinLink: URL? {
        if let given = URL(string: signIn.url), given.scheme == "https", let host = given.host, host == "simkl.com" || host.hasSuffix(".simkl.com") {
            return given
        }
        return URL(string: "https://simkl.com/pin")
    }

    var body: some View {
        NavigationStack {
            List {
                if waiting { codeForm } else { startForm }
            }
            .navigationTitle("Connect Simkl")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { cancel() } }
            }
        }
        .presentationDetents([.medium, .large])
        // (while Simkl is being asked or waited for, Cancel is the way out: it stops the sign-in too)
        .interactiveDismissDisabled(busy || waiting)
        .task { await pickUp() }
        .task(id: signIn.state) { await watch() }
    }

    /// The client ID when one is needed, what went wrong last time, and Connect
    @ViewBuilder
    private var startForm: some View {
        if asksKey {
            Section {
                TextField("Client ID", text: $clientId)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                if let link = URL(string: "https://simkl.com/settings/developer/") {
                    Link(destination: link) { Label("Open Simkl's developer settings", systemImage: "safari") }
                }
            } header: {
                Text(keyHeader)
            } footer: {
                Text(keyFooter)
            }
        }
        if let problem = signIn.error {
            Section { Text(problem).foregroundStyle(.red) }
        }
        Section {
            Button { connect() } label: { Label(connectLabel, systemImage: "link") }
                .disabled(busy || (!hasKey && typed.isEmpty))
            if failed, !asksKey {
                Button("Use Another Client ID") { otherKey = true }
            }
        } footer: {
            Text("You get a code to type at simkl.com/pin. Your Simkl password never comes near StreamFlix.")
        }
    }

    /// The code in large type, where to type it, and the wait for Simkl
    @ViewBuilder
    private var codeForm: some View {
        Section {
            VStack(spacing: 8) {
                Text(signIn.code).font(.system(size: 34, weight: .bold, design: .monospaced))
                HStack(spacing: 8) {
                    ProgressView()
                    Text("Waiting for Simkl…").font(.footnote).foregroundStyle(Dx.muted)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 6)
            if let link = pinLink {
                Link(destination: link) { Label("Open simkl.com/pin", systemImage: "safari") }
            }
            Button {
                UIPasteboard.general.string = signIn.code
                copied = true
            } label: {
                Label(copied ? "Copied" : "Copy the Code", systemImage: "doc.on.doc")
            }
        } header: {
            Text("Enter this code at simkl.com/pin")
        } footer: {
            Text("Sign in to your Simkl account there, then come back: this closes by itself. The code is good for 15 minutes.")
        }
    }

    private func connect() {
        guard !busy else { return }
        busy = true
        copied = false
        signIn = SimklSignIn()
        let id = asksKey ? typed : ""
        Task {
            let answer = await stremio.simklConnect(clientId: id)
            busy = false
            signIn = answer
        }
    }

    /// Opened while a code is still out (the sheet went away some other way than Cancel): back to that code
    private func pickUp() async {
        _ = await stremio.loadSimklMeta()
        guard signIn.state == "idle", !busy else { return }
        guard let now = await stremio.simklConnecting(), now.state == "waiting", !now.code.isEmpty else { return }
        if signIn.state == "idle", !busy { signIn = now }
    }

    /// While the code is out: where the sign-in stands, about once a second
    private func watch() async {
        if signIn.state == "connected" {
            // (Simkl took the sign-in without a code to type)
            await stremio.simklChanged()
            dismiss()
            return
        }
        guard waiting else { return }
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(1))
            if Task.isCancelled { return }
            guard let now = await stremio.simklConnecting() else { continue }
            if Task.isCancelled { return }
            if now.state == "connected" {
                // (their lists are asked for again, and the screen under this one draws them)
                await stremio.simklChanged()
                dismiss()
                return
            }
            if now.state != "waiting" {
                var stopped = now
                stopped.state = "failed"
                if stopped.error == nil { stopped.error = "The sign-in stopped. Try again." }
                signIn = stopped
                return
            }
            // (Simkl can give another code while it waits)
            if !now.code.isEmpty, now != signIn { signIn = now }
        }
    }

    private func cancel() {
        // (whatever was going on: a code being asked for, or one waiting to be typed)
        Task { await stremio.simklCancelConnect() }
        dismiss()
    }
}
