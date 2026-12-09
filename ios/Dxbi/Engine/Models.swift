import Foundation

// What the screens show, read from the JSON dxbi-engine.js sends (see its views). The same shapes
// as the Android app's Models.kt.

struct Title: Identifiable, Hashable {
    var id: String
    var type: String
    var name: String
    var poster: String?
    var background: String?
    var logo: String?
    var wide = false
    var year: String?
    var runtime: String?
    var imdb: String?
    var genres: [String] = []
    var description: String?
    var inLibrary = false
    var watched = false
    var trailer: String?
    /** Scores a list brought with it (Discover anime: MyAnimeList, AniList, Kitsu), shown on the poster */
    var badges: [ScoreBadge] = []

    /** Art for a card: the poster, or for titles without one the backdrop */
    var art: URL? { URL(string: poster ?? background ?? (id.hasPrefix("tt") ? "https://images.metahub.space/poster/medium/\(id)/img" : "")) }
    var backdrop: URL? { URL(string: background ?? (id.hasPrefix("tt") ? "https://images.metahub.space/background/large/\(id)/img" : poster ?? "")) }
    var logoURL: URL? { URL(string: logo ?? (id.hasPrefix("tt") ? "https://images.metahub.space/logo/medium/\(id)/img" : "")) }
    var ref: TitleRef { TitleRef(type: type, id: id, name: name) }

    init(id: String, type: String, name: String) {
        self.id = id
        self.type = type
        self.name = name
    }

    init(_ o: JSON) {
        id = o.string("id")
        type = o.string("type")
        name = o.string("name").unescaped
        poster = o.text("poster")
        background = o.text("background")
        logo = o.text("logo")
        wide = o.string("shape") == "landscape"
        year = o.text("year")
        runtime = o.text("runtime")
        imdb = o.text("imdb")
        genres = o.strings("genres")
        description = o.text("description")?.unescaped
        inLibrary = o.bool("inLibrary")
        watched = o.bool("watched")
        trailer = o.text("trailer")
        badges = o.objects("scores").compactMap { b in b.text("value").map { ScoreBadge(label: b.string("label"), value: $0) } }
    }
}

/** A score on a poster: who gives it ("IMDb", "RT", "MAL"…) and the score as they write it */
struct ScoreBadge: Hashable {
    var label: String
    var value: String
}

/** One anime site's lists, for Discover anime (window.__dxbi.phone.animeSources) */
struct AnimeSource: Hashable, Identifiable {
    var id: String
    var name: String
    var lists: [AnimeList]
    /** Its lists take Anime Ultra's filters (genre, kind of release): AniList's */
    var filters = false

    struct AnimeList: Hashable, Identifiable {
        var id: String
        var name: String
    }

    init(id: String, name: String, lists: [(String, String)], filters: Bool = false) {
        self.id = id
        self.name = name
        self.lists = lists.map { AnimeList(id: $0.0, name: $0.1) }
        self.filters = filters
    }

    init(_ o: JSON) {
        id = o.string("id")
        name = o.string("name")
        lists = o.objects("lists").map { AnimeList(id: $0.string("id"), name: $0.string("name")) }
        filters = o.bool("filters")
    }

    /** Anime Ultra's filters until the page says otherwise: AniList's genres, and kinds of release */
    static let genres = ["Action", "Adventure", "Comedy", "Drama", "Fantasy", "Horror", "Mahou Shoujo", "Mecha", "Music", "Mystery", "Psychological", "Romance", "Sci-Fi", "Slice of Life", "Sports", "Supernatural", "Thriller"]
    static let kinds = [AnimeList(id: "tv", name: "Series"), AnimeList(id: "movie", name: "Films"), AnimeList(id: "ova", name: "OVA, ONA & specials")]

    /** As StreamFlix has them (used until the page says otherwise) */
    static let all = [
        AnimeSource(id: "anilist", name: "AniList", lists: [("trending", "Popular right now"), ("season", "New this season"), ("top", "Best of all time"), ("popular", "Most popular ever"), ("next", "Coming next season"), ("movies", "Best films")], filters: true),
        AnimeSource(id: "mal", name: "MyAnimeList", lists: [("airing", "Top airing"), ("top", "Top anime"), ("popular", "Most popular"), ("movies", "Top films"), ("upcoming", "Most anticipated")]),
        AnimeSource(id: "kitsu", name: "Kitsu", lists: [("trending", "Trending"), ("airing", "Top airing"), ("popular", "Most popular"), ("top", "Highest rated")]),
    ]

    /** Home's Anime: these lists first, each a row */
    static let home = [("anilist", "trending"), ("anilist", "season"), ("mal", "airing"), ("kitsu", "top"), ("anilist", "movies"), ("anilist", "next")]

    static func name(_ source: String, _ list: String) -> String {
        guard let s = all.first(where: { $0.id == source }) else { return list }
        return "\(s.lists.first { $0.id == list }?.name ?? list) · \(s.name)"
    }
}

/** A page of one of those lists, or why there's none */
struct AnimePage: Hashable {
    var items: [Title]
    var more: Bool
    var error: String?

    init(_ o: JSON?) {
        guard let o else {
            items = []
            more = false
            error = "The anime lists didn't answer. Try again."
            return
        }
        items = o.objects("items").map(Title.init)
        more = o.bool("more")
        error = o.text("error")
    }
}

// MARK: - Simkl (window.__dxbi.simklBrowse)

/** Something to pick on the Simkl screen: a tab, a type, a list, a status, a genre, a sort, a year */
struct SimklOption: Hashable, Identifiable {
    var id: String
    var name: String

    /** [{ id, name }] as the page sends them (a genre comes as { slug, name, count }); anything else is left out */
    static func list(_ value: Any?) -> [SimklOption] {
        guard let all = value as? [Any] else { return [] }
        var out: [SimklOption] = []
        var seen = Set<String>()
        for entry in all {
            guard let o = entry as? JSON else { continue }
            // ("Any year" has the id "": it is kept, by its name)
            let id = o.text("id") ?? o.string("slug")
            let name = o.text("name") ?? id
            if name.isEmpty || !seen.insert(id).inserted { continue }
            out.append(SimklOption(id: id, name: name))
        }
        return out
    }

    /** { tv: [...], anime: [...], movies: [...] }; a key with nothing in it is left out */
    static func byKey(_ value: Any?) -> [String: [SimklOption]] {
        guard let o = value as? JSON else { return [:] }
        var out: [String: [SimklOption]] = [:]
        for (key, options) in o {
            let found = list(options)
            if !found.isEmpty { out[key] = found }
        }
        return out
    }

    /** The choices the app ships with, as (id, name) */
    static func of(_ pairs: [(String, String)]) -> [SimklOption] {
        pairs.map { SimklOption(id: $0.0, name: $0.1) }
    }
}

/** What the Simkl screen offers, and the viewer's Simkl account (simklBrowse.meta: it asks nothing of the internet) */
struct SimklMeta: Hashable {
    var tabs: [SimklOption] = SimklMeta.shippedTabs
    var types: [SimklOption] = SimklMeta.shippedTypes
    /** Discover's lists, by type */
    var lists: [String: [SimklOption]] = SimklMeta.shippedLists
    /** My Lists' statuses, by type */
    var statuses: [String: [SimklOption]] = SimklMeta.shippedStatuses
    /** The sorts, by tab: "discover" (Genres uses it too), "mine", "custom" */
    var sorts: [String: [SimklOption]] = SimklMeta.shippedSorts
    var years: [SimklOption] = SimklMeta.shippedYears
    var connected = false
    /** Their Simkl name ("" when it isn't known) */
    var name = ""
    /** "free", "pro", "vip" or "" */
    var plan = ""
    /** Whether Custom Lists can load: "ok", or why not ("signin", "v2", "premium") */
    var custom = ""
    /** A Simkl client ID is kept for this viewer */
    var hasClientId = false

    // What the page offers, as the app ships it (shown until the page has answered, and for anything it leaves out)
    static let shippedTabs: [SimklOption] = SimklOption.of([("discover", "Discover"), ("genres", "Genres"), ("mine", "My Lists"), ("custom", "Custom Lists")])
    static let shippedTypes: [SimklOption] = SimklOption.of([("tv", "TV Shows"), ("anime", "Anime"), ("movies", "Movies")])
    static let shippedShowLists: [SimklOption] = SimklOption.of([("today", "Trending today"), ("week", "Trending this week"), ("month", "Trending this month"), ("airing", "Airing next"), ("premieres", "Premieres"), ("aired", "Last aired")])
    static let shippedMovieLists: [SimklOption] = SimklOption.of([("today", "Trending today"), ("week", "Trending this week"), ("month", "Trending this month"), ("upcoming", "Coming soon"), ("dvd", "New on disc")])
    static let shippedLists: [String: [SimklOption]] = ["tv": SimklMeta.shippedShowLists, "anime": SimklMeta.shippedShowLists, "movies": SimklMeta.shippedMovieLists]
    static let shippedShowStatuses: [SimklOption] = SimklOption.of([("watching", "Watching"), ("plantowatch", "Plan to Watch"), ("completed", "Completed"), ("hold", "On Hold"), ("dropped", "Dropped")])
    static let shippedMovieStatuses: [SimklOption] = SimklOption.of([("plantowatch", "Plan to Watch"), ("completed", "Completed"), ("dropped", "Dropped")])
    static let shippedStatuses: [String: [SimklOption]] = ["tv": SimklMeta.shippedShowStatuses, "anime": SimklMeta.shippedShowStatuses, "movies": SimklMeta.shippedMovieStatuses]
    static let shippedPublicSorts: [SimklOption] = SimklOption.of([("popular", "Most watched"), ("rating", "Top rated"), ("rank", "Simkl rank"), ("newest", "Newest"), ("az", "A to Z")])
    static let shippedMineSorts: [SimklOption] = SimklOption.of([("recent", "Last watched"), ("added", "Date added"), ("myrating", "My rating"), ("rating", "Top rated"), ("newest", "Newest"), ("az", "A to Z")])
    static let shippedCustomSorts: [SimklOption] = SimklOption.of([("order", "List order"), ("rating", "Top rated"), ("newest", "Newest"), ("az", "A to Z")])
    static let shippedSorts: [String: [SimklOption]] = ["discover": SimklMeta.shippedPublicSorts, "mine": SimklMeta.shippedMineSorts, "custom": SimklMeta.shippedCustomSorts]
    static let shippedYears: [SimklOption] = SimklOption.of([("", "Any year"), ("2020s", "2020s"), ("2010s", "2010s"), ("2000s", "2000s"), ("1990s", "1990s"), ("older", "Before 1990")])

    init() {}

    init(_ o: JSON) {
        // (the screen knows these four tabs: one it doesn't know couldn't be drawn)
        let known = Set(SimklMeta.shippedTabs.map { $0.id })
        let givenTabs = SimklOption.list(o["tabs"]).filter { known.contains($0.id) }
        if !givenTabs.isEmpty { tabs = givenTabs }
        // ("All" is Custom Lists' own, added by the screen)
        let givenTypes = SimklOption.list(o["types"]).filter { $0.id != "all" }
        if !givenTypes.isEmpty { types = givenTypes }
        for (key, options) in SimklOption.byKey(o["lists"]) { lists[key] = options }
        for (key, options) in SimklOption.byKey(o["statuses"]) { statuses[key] = options }
        for (key, options) in SimklOption.byKey(o["sorts"]) { sorts[key] = options }
        let givenYears = SimklOption.list(o["years"])
        if !givenYears.isEmpty { years = givenYears }
        let account = o.object("account")
        connected = account?.bool("connected") ?? false
        name = account?.string("name") ?? ""
        plan = (account?.string("plan") ?? "").lowercased()
        custom = account?.string("custom") ?? ""
        hasClientId = account?.bool("hasClientId") ?? false
    }
}

/** What a Simkl grid shows: the query of simklBrowse.page, without its page */
struct SimklQuery: Hashable {
    /** "discover", "genres", "mine" or "custom" */
    var tab = "discover"
    /** "tv", "anime" or "movies" (Custom Lists: "all" too) */
    var type = "tv"
    /** Discover: a list. Genres: a genre's slug. My Lists: a status. Custom Lists: one of their lists ("": none picked yet) */
    var list = ""
    var sort = ""
    var year = ""

    var key: String { "\(tab)/\(type)/\(list)/\(sort)/\(year)" }

    /** As the page takes it: JSON types only. [refresh]: Simkl is asked again now, whatever the page has kept */
    func json(page: Int, refresh: Bool = false) -> JSON {
        var out: JSON = ["tab": tab, "type": type, "list": list, "sort": sort, "year": year, "page": page]
        if refresh { out["refresh"] = true }
        return out
    }
}

/** A title on a Simkl grid. Its Stremio id can be unknown until it is opened (simklBrowse.open looks it up) */
struct SimklItem: Hashable, Identifiable {
    /** The item's key ("simkl:<n>"): what the grid tells its posters apart by */
    var id: String
    /** Simkl's own id */
    var simkl: Int
    /** "tv", "anime" or "movies" */
    var kind: String
    /** The poster, the name, the year and the scores. Its type and id are Stremio's (the id is "" while it isn't known) */
    var title: Title
    /** One line about it: "Ended · 26 eps", "S01E07 · 9 left", "#195" */
    var sub: String

    init(_ o: JSON) {
        let read = Title(o)
        let number = o.int("simkl", Int(o.string("simkl")) ?? 0)
        title = read
        simkl = number
        kind = o.string("kind")
        sub = o.string("sub")
        id = o.text("key") ?? (number > 0 ? "simkl:\(number)" : "\(read.type):\(read.id):\(read.name)")
    }

    /** As simklBrowse.open takes it: the item itself, not only its key (the page may have started again and forgotten the key) */
    var json: JSON {
        ["key": id, "simkl": simkl, "kind": kind, "type": title.type, "id": title.id]
    }
}

/** A page of a Simkl grid (simklBrowse.page), or why there's none */
struct SimklPage: Hashable {
    var items: [SimklItem]
    var more: Bool
    /** How many titles there are after the filters (0: not known) */
    var total: Int
    /** A sentence for the screen */
    var error: String?
    /** Why the tab can't load: "signin", "v2", "premium" (nil: it can) */
    var needs: String?
    /** A line about the list: "Updated 2 hours ago" */
    var note: String?

    init(_ o: JSON?) {
        guard let o else {
            items = []
            more = false
            total = 0
            error = "Simkl didn't answer. Try again."
            return
        }
        items = o.objects("items").map { SimklItem($0) }
        more = o.bool("more")
        total = o.int("total")
        error = o.text("error")
        needs = o.text("needs")
        note = o.text("note")
    }
}

/** A Simkl grid as it was left: its pages so far (Back from a title, or the same choice again, comes back to them) */
struct SimklGrid: Hashable {
    var items: [SimklItem]
    var page: Int
    var more: Bool
    var total: Int
    var note: String?
}

/** One of the viewer's custom lists (simklBrowse.customLists) */
struct SimklCustomList: Hashable, Identifiable {
    var id: String
    var name: String
    var count: Int
    /** "tv", "anime", "movies" or "mixed" */
    var kind: String
    /** The first of its posters */
    var posters: [String]

    init(_ o: JSON) {
        id = o.string("id")
        name = o.string("name")
        count = o.int("count")
        kind = o.string("kind")
        posters = o.strings("posters").filter { !$0.isEmpty }
    }
}

/** Where a Simkl sign-in stands (simklBrowse.connect, simklBrowse.connecting) */
struct SimklSignIn: Hashable {
    /** "idle", "waiting" (the code is out), "connected" or "failed" */
    var state = "idle"
    /** The code to type at Simkl */
    var code = ""
    /** Where to type it */
    var url = ""
    var error: String?

    init() {}

    init(_ o: JSON) {
        state = o.text("state") ?? "idle"
        code = o.string("code")
        url = o.string("url")
        error = o.text("error")
    }
}

/** A title to open (what navigation carries) */
struct TitleRef: Hashable {
    var type: String
    var id: String
    var name: String = ""
    /** Start playing as soon as it's open (Play on Home) */
    var play = false
}

enum Load {
    case none, loading, ready, failed
    init(_ o: JSON, _ key: String = "state") {
        switch o.string(key) {
        case "Ready": self = .ready
        case "Loading": self = .loading
        case "Err": self = .failed
        default: self = .none
        }
    }
}

struct Row: Identifiable {
    var index: Int
    var key: String
    var name: String
    var type: String
    var addon: String
    var discover: String?
    var state: Load
    var items: [Title]
    var id: String { key }

    init(_ o: JSON) {
        index = o.int("index")
        key = o.string("key")
        name = o.string("name")
        type = o.string("type")
        addon = o.string("addon")
        discover = o.text("discover")
        state = Load(o)
        items = o.objects("items").map(Title.init)
    }

    static func list(_ state: JSON?) -> [Row] { state?.objects("catalogs").map(Row.init) ?? [] }

    /** "Popular · Movies": Stremio names rows by catalog and type */
    var heading: String {
        let kind = type == "movie" ? "Movies" : type == "series" ? "Series" : type.capitalized
        return name.localizedCaseInsensitiveContains(kind) || kind.isEmpty ? name : "\(name) \(kind)"
    }
}

struct Continue: Identifiable {
    var title: Title
    var progress: Double
    var videoId: String?
    var newEpisodes: Int
    var id: String { title.id }

    static func list(_ state: JSON?) -> [Continue] {
        state?.objects("items").map { o in
            Continue(title: Title(o), progress: min(max(o.double("progress") / 100, 0), 1), videoId: o.text("videoId"), newEpisodes: o.int("notifications"))
        } ?? []
    }
}

struct Video: Identifiable, Hashable {
    var id: String
    var title: String
    var season: Int?
    var episode: Int?
    var thumbnail: String?
    var released: String?
    var overview: String?
    var watched: Bool
    var progress: Double?
    var upcoming: Bool

    init(_ o: JSON) {
        id = o.string("id")
        title = o.string("title")
        season = o.isNull("season") ? nil : o.int("season")
        episode = o.isNull("episode") ? nil : o.int("episode")
        thumbnail = o.text("thumbnail")
        released = o.text("released")
        overview = o.text("overview")
        watched = o.bool("watched")
        progress = o.isNull("progress") ? nil : o.double("progress") / 100
        upcoming = o.bool("upcoming")
    }

    var releaseDate: Date? {
        guard let released else { return nil }
        return ISO8601DateFormatter.withFraction.date(from: released) ?? ISO8601DateFormatter().date(from: released)
    }
}

extension ISO8601DateFormatter {
    static let withFraction: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
}

/** A stream as StreamFlix's stream list reads it (api.phone.streams: describeStream in the plugin) */
struct StreamOption: Identifiable, Hashable {
    var index: Int
    var play: String
    var addon: String
    var filename: String
    var label: String
    var torrent: Bool
    var provider: String
    var site: String
    var codec: String
    var instant: Bool
    var pending: Bool
    var lesser: Bool
    var res: Int
    var hdr: Bool
    var dv: Bool
    var size: Double
    var seeds: Int
    var source: String
    var langs: [String]
    /// Each language's flag as a two-letter country code, in the same order as `langs` ("" for none)
    var flags: [String]
    /// An English dub of the title open (an anime, or a title not in English)
    var englishDub: Bool
    var id: Int { index }

    init(_ i: Int, _ o: JSON) {
        index = i
        play = o.string("play")
        addon = o.string("addon")
        filename = o.string("filename")
        label = o.string("label")
        torrent = o.bool("torrent")
        provider = o.string("provider")
        site = o.string("site")
        codec = o.string("codec")
        instant = o.bool("instant")
        pending = o.bool("pending")
        lesser = o.bool("lesser")
        res = o.int("res")
        hdr = o.bool("hdr")
        dv = o.bool("dv")
        size = o.double("size")
        seeds = o.int("seeds", -1)
        source = o.string("source")
        langs = o.strings("langs")
        flags = o.strings("flags")
        englishDub = o.bool("englishDub")
    }

    /// The languages with their flags: "🇬🇧 English · 🇯🇵 Japanese" (nothing when the release lists none)
    var languages: String {
        var parts: [String] = []
        for (i, lang) in langs.enumerated() where !lang.hasPrefix("Not listed") {
            let flag = i < flags.count ? StreamOption.flagEmoji(flags[i]) : ""
            parts.append(flag.isEmpty ? lang : flag + " " + lang)
        }
        return parts.joined(separator: " · ")
    }

    /// A two-letter country code as its flag
    static func flagEmoji(_ code: String) -> String {
        let letters = Array(code.unicodeScalars)
        guard letters.count == 2 else { return "" }
        var flag = String.UnicodeScalarView()
        for letter in letters {
            guard letter.value >= 65, letter.value <= 90, let sign = Unicode.Scalar(0x1F1E6 + letter.value - 65) else { return "" }
            flag.append(sign)
        }
        return String(flag)
    }

    var quality: String {
        switch res {
        case 2160: "4K"
        case 1440: "1440p"
        case 1080: "1080p"
        case 720: "720p"
        case 0: "?"
        default: "SD"
        }
    }

    var sizeText: String? {
        guard size > 0 else { return nil }
        return size >= 1e9 ? String(format: "%.1f GB", size / 1e9) : String(format: "%.0f MB", size / 1e6)
    }

    /** The picture's quality, as the desktop's Best quality sort scores it: resolution, then Dolby Vision or HDR, then the source */
    var score: Int {
        res * 10 + (dv ? 3 : hdr ? 2 : 0) + (["Remux": 4, "BluRay": 3, "WEB": 2, "HDTV": 1, "CAM": -10][source] ?? 0)
    }

    /** Best quality first; of the same quality, ready to play, then most seeds, then largest */
    static func best(_ a: StreamOption, _ b: StreamOption) -> Bool {
        if a.score != b.score { return a.score > b.score }
        if a.instant != b.instant { return a.instant }
        if a.seeds != b.seeds { return a.seeds > b.seeds }
        return a.size > b.size
    }
}

struct StreamChoices {
    var justPlay: Bool
    var settled: Bool
    var videoId: String?
    var pick: Int
    var sameAsLastTime: Bool
    var items: [StreamOption]
    var picked: StreamOption? { items.indices.contains(pick) ? items[pick] : nil }

    init(_ o: JSON) {
        justPlay = o.bool("justPlay")
        settled = o.bool("settled")
        videoId = o.text("videoId")
        pick = o.int("pick", -1)
        sameAsLastTime = o.string("how") == "same"
        items = o.objects("items").enumerated().map { StreamOption($0.offset, $0.element) }
    }
}

struct Details {
    var state: Load
    var metaId: String?
    var videoId: String?
    var title: Title?
    var cast: [String]
    var directors: [String]
    var videos: [Video]
    var resumeVideoId: String?
    var resumeMs: Double
    var durationMs: Double
    /** Changes as addons answer with streams (the stream list is asked for again) */
    var streamsKey: String

    init(_ o: JSON) {
        let meta = o.object("meta")
        let selected = o.object("selected")
        let resume = o.object("resume")
        state = Load(o)
        metaId = selected?.object("metaPath")?.text("id")
        videoId = selected?.object("streamPath")?.text("id")
        title = meta.map(Title.init)
        cast = (meta?.strings("cast") ?? []).map(\.unescaped)
        directors = (meta?.strings("directors") ?? []).map(\.unescaped)
        videos = meta?.objects("videos").map(Video.init) ?? []
        resumeVideoId = resume?.text("videoId")
        resumeMs = resume?.double("timeOffset") ?? 0
        durationMs = resume?.double("duration") ?? 0
        streamsKey = (selected?.object("streamPath")?.string("id") ?? "") + o.objects("streams").map { "\($0.string("state")):\($0.objects("items").count)" }.joined(separator: ",")
    }

    /** Seasons in order, specials (season 0) last */
    var seasons: [Int] {
        Array(Set(videos.compactMap(\.season))).sorted { a, b in a == 0 ? false : b == 0 ? true : a < b }
    }
}

/** Something Discover can switch to: a type or a catalog, with the link that loads it */
struct Pickable: Identifiable, Hashable {
    var name: String
    var selected: Bool
    var link: String?
    var id: String { (link ?? "") + name }
}

struct Discover {
    var request: JSON?
    var types: [Pickable]
    var catalogs: [Pickable]
    var genres: [String]
    var state: Load
    var items: [Title]
    var nextPage: Bool

    init(_ o: JSON) {
        request = o.object("request")
        types = o.objects("types").map { Pickable(name: $0.string("type"), selected: $0.bool("selected"), link: $0.text("link")) }
        catalogs = o.objects("catalogs").map { c in
            let addon = c.string("addon")
            let name = !addon.isEmpty && addon != "Cinemeta" ? "\(c.string("name")) · \(addon)" : c.string("name")
            return Pickable(name: name, selected: c.bool("selected"), link: c.text("link"))
        }
        genres = o.strings("genres")
        state = Load(o)
        items = o.objects("items").map(Title.init)
        nextPage = o.bool("nextPage")
    }

    var genre: String? {
        guard let extra = request?.object("path")?["extra"] as? [Any] else { return nil }
        for case let pair as [Any] in extra where pair.first as? String == "genre" { return pair.last as? String }
        return nil
    }
}

struct Account {
    var signedIn: Bool
    var email: String?
    var avatar: String?

    init?(_ o: JSON?) {
        guard let o else { return nil }
        signedIn = o.bool("signedIn")
        email = o.object("user")?.text("email")
        avatar = o.object("user")?.text("avatar")
    }
}

/** StreamFlix's own Home rows (window.__dxbi.phone) */
struct ListRow {
    var name: String
    var items: [Title]
    init(_ o: JSON) {
        name = o.string("name")
        items = o.objects("items").map(Title.init)
    }
}

struct Airing: Identifiable {
    var id: String
    var name: String
    var background: String?
    var still: String?
    var season: Int
    var episode: Int
    var title: String
    var more: Int
    var whenText: String
    var countdown: String
    var out: Bool

    init(_ o: JSON) {
        id = o.string("id")
        name = o.string("name")
        background = o.text("background")
        still = o.text("still")
        season = o.int("season")
        episode = o.int("episode")
        title = o.string("title")
        more = o.int("more")
        whenText = o.string("when")
        countdown = o.string("countdown")
        out = o.bool("out")
    }
}

struct Addon: Identifiable {
    var transportUrl: String
    var addonId: String
    var name: String
    var version: String
    var description: String
    var logo: String?
    var types: [String]
    var official: Bool
    var isProtected: Bool
    var configurable: Bool
    var installed: Bool
    var id: String { transportUrl }

    init(_ o: JSON) {
        transportUrl = o.string("transportUrl")
        addonId = o.string("id")
        name = o.string("name")
        version = o.string("version")
        description = o.string("description")
        logo = o.text("logo")
        types = o.strings("types")
        official = o.bool("official")
        isProtected = o.bool("protected")
        configurable = o.bool("configurable")
        installed = o.bool("installed")
    }

    /** Where the addon lets you set it up (its own web page) */
    var configureURL: URL? { URL(string: transportUrl.replacingOccurrences(of: "manifest.json", with: "configure")) }
}

struct Score: Identifiable {
    var source: String
    var name: String
    var note: String
    var value: String
    var votes: Int
    var url: String?
    var id: String { source + name }
}

struct Review: Identifiable {
    var author: String
    var rating: Double?
    var date: String
    var text: String
    var url: String?
    var id: String { author + date + String(text.prefix(20)) }
}

struct Reviews {
    var scores: [Score]
    var critics: [String]
    var audience: [Review]
    var audienceTotal: Int
    var audienceUrl: String?
    var audienceProblem: String?
    var problem: String?

    init(_ o: JSON) {
        scores = o.objects("scores").map { Score(source: $0.string("source"), name: $0.string("name"), note: $0.string("note"), value: $0.string("value"), votes: $0.int("votes"), url: $0.text("url")) }
        critics = o.object("critics")?.strings("text") ?? []
        let audience = o.object("audience")
        self.audience = audience?.objects("reviews").map {
            Review(author: $0.string("author"), rating: $0.isNull("rating") ? nil : $0.double("rating"), date: $0.string("when"), text: $0.string("text"), url: $0.text("url"))
        } ?? []
        audienceTotal = audience?.int("total") ?? 0
        audienceUrl = audience?.text("url")
        audienceProblem = audience?.text("error")
        problem = o.text("mdbError")
    }
}

/** One of StreamFlix's settings, as the TV lists them */
struct Setting: Identifiable {
    struct Option: Hashable {
        var value: String
        var label: String
    }
    var key: String
    var type: String
    var label: String
    var description: String
    var group: String
    var options: [Option]
    /** The value as JSON text (so any kind can be compared and saved back) */
    var value: String
    var id: String { key }

    init(_ o: JSON) {
        key = o.string("key")
        type = o.string("type")
        label = o.string("label")
        description = o.string("description")
        group = o.string("group")
        options = o.objects("options").map { Option(value: Json.encode($0["value"] ?? NSNull()), label: $0.string("label")) }
        value = Json.encode(o["value"] ?? NSNull())
    }

    var isOn: Bool { value == "true" }
    var textValue: String { (Json.decode(value) as? String) ?? (value == "null" ? "" : value) }
}

struct Viewer: Identifiable, Hashable {
    var id: String
    var name: String
    /** A kids profile (Simkl is off for it) */
    var kids = false
}

struct HomeLayout {
    var order: [String] = []
    var hidden: Set<String> = []
    var names: [String: String] = [:]

    init() {}
    init(_ o: JSON?) {
        guard let o else { return }
        order = o.strings("order")
        hidden = Set(o.strings("hidden"))
        names = (o["names"] as? [String: Any])?.compactMapValues { $0 as? String } ?? [:]
    }

    /** Home's rows as the viewer arranged them: their order first, anything new after, hidden ones left out */
    func arrange(_ rows: [Row]) -> [Row] {
        let visible = rows.filter { !hidden.contains($0.key) }.map { r -> Row in
            var r = r
            if let n = names[r.key] { r.name = n }
            return r
        }
        guard !order.isEmpty else { return visible }
        let place = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
        return visible.sorted { (place[$0.key] ?? order.count + $0.index) < (place[$1.key] ?? order.count + $1.index) }
    }
}

extension String {
    /** HTML's escapes some addons leave in names and descriptions (Jim O&apos;Heir) */
    var unescaped: String {
        guard contains("&") else { return self }
        return replacingOccurrences(of: "&apos;", with: "'").replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&quot;", with: "\"").replacingOccurrences(of: "&amp;", with: "&")
    }
}
