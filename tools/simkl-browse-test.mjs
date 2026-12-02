// node tools/simkl-browse-test.mjs: the Simkl page's data (simklBrowse), against a pretend Simkl. What
// the page offers, Simkl's public lists as pages of sixty posters (the title each opens, its line and
// scores, sorting, years; a title nothing here can open left out before paging), the viewer's own
// lists asked for only when Simkl says they changed, one request at a time with Home's rows, custom
// lists, opening a title that came without an id, and signing in from an app's own screen. No
// network: every fetch is answered here, and one nobody expected fails the test.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vm from "node:vm";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
// (a Windows checkout can have CRLF line ends: the markers are looked for, and the code is run, with LF)
const lf = (s) => s.replace(/\r\n/g, "\n");
const source = lf(readFileSync(join(root, "dxbi.plugin.js"), "utf8"));
const start = source.indexOf("  const SIMKL_API = ");
const end = source.indexOf("  // Customise Home: rows moved, hidden and renamed");
assert.ok(start > 0 && end > start, "Simkl section found");
const code = source.slice(start, end);
for (const marker of ["  // Simkl browse, the data:", "  const simklBrowse = {"]) {
  assert.ok(code.includes(marker), `in the Simkl section: ${marker.trim()}`);
  assert.equal(source.indexOf(marker, source.indexOf(marker) + 1), -1, `written once in the plugin: ${marker.trim()}`);
}

// --- a small world for the section to live in ---------------------------------------------------
// The time is the test's own: a list kept for an hour is an hour old when the test says so
const clock = { t: Date.UTC(2026, 0, 15, 12) }; // a Thursday noon
class Clock extends Date {
  constructor(...a) { super(...(a.length ? a : [clock.t])); }
  static now() { return clock.t; }
}
const MIN = 60e3;
const HOUR = 3600e3;
// What outlives a restart: localStorage, the plugin's saved data, and its cache of public data
const storage = new Map();
const localStorage = {
  getItem: (k) => (storage.has(k) ? storage.get(k) : null),
  setItem: (k, v) => storage.set(k, String(v)),
  removeItem: (k) => storage.delete(k),
};
const cached = new Map();
const data = {};
const store = {
  data,
  get: (k, f) => (data[k] && data[k].v !== undefined && data[k].v !== null ? data[k].v : f),
  set: (k, v) => { data[k] = { t: clock.t, v }; },
};
const settings = { simklRows: "off", simklScrobble: true, simklAnime: true };
const viewer = { id: "main", name: "Me", kids: 0 };
const viewers = { current: () => viewer, key: (s) => `${s}:${viewer.id}` };
const logs = [];
const perf = { t: 100000 };
const metadataSource = { addons: [], refresh: async () => {} };
const KITSU_ADDON = { manifest: { idPrefixes: ["kitsu"], types: ["anime", "series", "movie"] } };
// (the plugin's own MyAnimeList → Kitsu lookup, twenty ids a request: here a table, and a count of the asks)
const kitsuAsks = [];
const KITSU_OF_MAL = { 63431: "51014", 70300: "7030" };
const kitsu = { down: false };
// (as the plugin's own does: what Kitsu said is kept, a match or none, and only the rest is asked for;
// Kitsu out of reach answers nothing and keeps nothing)
const animeDiscover = {
  kitsuIds: async (ids) => {
    const found = new Map();
    const todo = [];
    for (const id of ids.map(String)) {
      const had = cached.has(`kitsuOfMal:${id}`) ? JSON.parse(cached.get(`kitsuOfMal:${id}`)) : undefined;
      if (had === undefined) todo.push(id);
      else if (had) found.set(id, had);
    }
    if (!todo.length || kitsu.down) return found;
    kitsuAsks.push(todo);
    for (const id of todo) {
      if (KITSU_OF_MAL[id]) found.set(id, KITSU_OF_MAL[id]);
      cached.set(`kitsuOfMal:${id}`, JSON.stringify(KITSU_OF_MAL[id] || null));
    }
    return found;
  },
};
let synced = 0;

// fetch: a script of answers, matched by method, host and path (the query without the key and the
// app's name), each used once unless marked `keep`. Every call is kept with what it carried.
const script = [];
const calls = [];
const unanswered = [];
// (`then` runs as the answer is handed over: something that happens while a request is on its way;
// `slow` keeps it on its way that many milliseconds)
const answer = (path, status, json, { method = "GET", headers = {}, keep = false, html = false, then = null, slow = 0 } = {}) => script.push({ method, path, status, json, headers, keep, html, then, slow });
// (how many of the viewer's own requests were on their way at once, at most: Simkl takes one at a time)
const flying = { now: 0, most: 0 };
const fetchStub = async (url, init = {}) => {
  const method = init.method || "GET";
  const u = new URL(url);
  const q = [...u.searchParams].filter(([k]) => !["client_id", "app-name", "app-version"].includes(k)).map(([k, v]) => `${k}=${v}`).join("&");
  const path = u.host + u.pathname + (q ? "?" + q : "");
  const sent = init.headers || {};
  calls.push({ method, host: u.host, path, key: u.searchParams.get("client_id"), headers: Object.keys(sent).map((h) => h.toLowerCase()), auth: sent.Authorization || null });
  const i = script.findIndex((a) => a.method === method && (a.path instanceof RegExp ? a.path.test(path) : a.path === path));
  // (the module takes a failed fetch for Simkl being down: an address nobody expected is told apart here)
  if (i < 0) { unanswered.push(`${method} ${path}`); throw new Error(`no answer for ${method} ${path}`); }
  const a = script[i];
  if (!a.keep) script.splice(i, 1);
  if (a.slow) {
    const own = !!sent.Authorization;
    if (own) flying.most = Math.max(flying.most, ++flying.now);
    await new Promise((r) => setTimeout(r, a.slow));
    if (own) flying.now--;
  }
  if (a.then) a.then();
  if (a.status === "down") throw new TypeError("Failed to fetch");
  const h = new Map(Object.entries(a.headers).map(([k, v]) => [k.toLowerCase(), String(v)]));
  const body = a.html ? "<!DOCTYPE html><html><body>Not Found</body></html>" : a.json === undefined ? "" : JSON.stringify(a.json);
  return {
    status: a.status, ok: a.status >= 200 && a.status < 300,
    headers: { get: (k) => (h.has(k.toLowerCase()) ? h.get(k.toLowerCase()) : null) },
    text: async () => body,
    json: async () => JSON.parse(body),
  };
};
const settled = (m = "") => {
  assert.deepEqual(unanswered, [], `every address asked for was expected ${m}`);
  assert.deepEqual(script.map((a) => `${a.method} ${a.path}`), [], `every answer was asked for ${m}`);
};
const since = (n) => calls.slice(n).map((c) => c.path);

// The section loaded afresh, as after a restart: what was kept is still there, what was in memory isn't
const fastTimeout = (fn, ms) => setTimeout(fn, Math.min(ms || 0, 3));
const load = () => vm.runInNewContext(`${code}\n({ simkl, simklRows, simklScrobble, simklIdCache, simklBrowse })`, {
  console, setTimeout: fastTimeout, clearTimeout, Date: Clock,
  AbortSignal: { timeout: () => undefined },
  fetch: fetchStub, localStorage, performance: { now: () => perf.t }, store, settings, viewers,
  log: (...a) => logs.push(a.map(String).join(" ")),
  esc: (s) => String(s ?? ""), isImdb: (id) => /^tt\d+$/.test(id || ""),
  metadataSource, animeDiscover,
  readCached: (k) => (cached.has(k) ? JSON.parse(cached.get(k)) : undefined),
  writeCached: (k, v) => { cached.set(k, JSON.stringify(v)); },
  myList: { els: [], looks: () => null, row: () => null, anchor: () => null, unhide() {} }, forYou: { el: null },
  scheduleSync: () => { synced++; },
  IN_TV: false, DATA_LOCAL: "dxbi.data", currentRoute: () => "discover", location: { hash: "#/" }, core: () => ({ getState: null }),
  PLUGIN_VERSION: "test", SETTINGS_SECTION: "dx.bi", ensureExtrasStyle: () => {},
  window: { addEventListener() {}, removeEventListener() {} },
  document: { getElementById: () => null, createElement: () => ({ append() {}, remove() {}, classList: { add() {} } }), head: { append() {} }, body: { append() {} }, querySelector: () => null, querySelectorAll: () => [] },
});
const flush = () => new Promise((r) => setTimeout(r, 150)); // (Windows timers tick every 15 ms)
const pass = (m) => console.log(`PASS ${m}`);
// values made inside the sandbox have their own Object prototype: compare them as plain data
const plain = (x) => JSON.parse(JSON.stringify(x === undefined ? null : x));
const eq = (a, b, m) => assert.deepEqual(plain(a), plain(b), m);
// Everything the module hands out is kept, to be searched for keys and sign-ins at the end
const handed = [];
const out = (x) => { handed.push(x); return x; };
// an answer is plain data: nothing undefined, no functions, the same after a trip through JSON
const isPlain = (x, m) => {
  const walk = (v) => {
    assert.notEqual(v, undefined, `${m}: nothing undefined`);
    assert.notEqual(typeof v, "function", `${m}: no functions`);
    if (v && typeof v === "object") for (const k of Object.keys(v)) walk(v[k]);
  };
  walk(x);
  assert.deepEqual(plain(x), JSON.parse(JSON.stringify(plain(x))), m);
};
const ITEM_KEYS = ["id", "key", "kind", "mine", "name", "poster", "rank", "scores", "simkl", "sub", "type", "year"];
const RESULT_KEYS = ["error", "items", "more", "needs", "note", "total"];

// (made up: never a real app key or sign-in in a test)
const KEY = "abcdefghijklmnopqrstuvwxyz0123456789";
const KEY2 = "zyxwvutsrqponmlkjihgfedcba9876543210";
const KEY3 = "0123456789abcdefghijklmnopqrstuvwxyz";
const SECRETS = [KEY, KEY2, KEY3, "AT-main", "RT-main", "AT-two", "AT-v1", "AT-nine", "RT-nine"];
const connect = (id, over = {}) => {
  data[`simkl:${id}`] = { t: clock.t, v: { v: 2, clientId: KEY, auth: 2, access: "AT-main", refresh: "RT-main", exp: clock.t + 300 * 24 * HOUR, scope: "media:read media:write", user: { name: "sam", id: 42, type: "vip" }, ...over } };
};
const watch = (id, kids = 0) => { viewer.id = id; viewer.kids = kids; };
const poster = (p) => `https://wsrv.nl/?url=https://simkl.in/posters/${p}_m.webp&q=90`;
const DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
// (an episode's moment is told in the device's own time, whatever zone the test runs in)
const localDay = (t) => { const d = new Date(t); return `${DAYS[d.getDay()]} ${d.getDate()} ${MONTHS[d.getMonth()]}`; };
// (a film's day is a date, the same everywhere)
const utcDay = (t) => { const d = new Date(t); return `${DAYS[d.getUTCDay()]} ${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]}`; };

// Simkl's answers, cut down from real ones of its public catalogue (data.simkl.in: trending, genres,
// calendars, new on disc) and from the examples in its API reference (lists of an account, a custom list)
const TV = [
  { title: "The Lord of the Rings: The Rings of Power", url: "/tv/1140156/the-lord-of-the-rings-the-rings-of-power", alt_titles: [{ name: "x", lang: 22, type: "official" }], poster: "12/12241199f59a8d73ff", fanart: "12/1283216106909461ec", ids: { simkl_id: 1140156, slug: "the-lord-of-the-rings-the-rings-of-power", imdb: "tt7631058", tmdb: "84773", tvdb: "367506" }, release_date: "09/01/2022", rank: 8592, drop_rate: "6.1%", watched: 615, ratings: { simkl: { rating: 6.92, votes: 2928 }, imdb: { rating: 6.8, votes: 455639 } }, country: "us", runtime: "1h 12m", status: "ongoing", total_episodes: 24, network: "Prime Video", certification: "TV-14", genres: ["Action", "Adventure", "Drama"] },
  { title: "Dexter: Resurrection", url: "/tv/2693509/dexter-resurrection", poster: "18/18173201769dccc96a", ids: { simkl_id: 2693509, slug: "dexter-resurrection", imdb: "tt33043892", tmdb: "259909" }, release_date: "07/14/2025", rank: 60, ratings: { simkl: { rating: 8.65, votes: 1504 }, imdb: { rating: 9, votes: 169520 } }, runtime: "47m", status: "ended", total_episodes: 20 },
];
// (a file of 130 titles: three pages)
const show = (i) => ({ title: `Show ${String(i).padStart(3, "0")}`, url: `/tv/${5000 + i}/show-${i}`, poster: `10/10${5000 + i}abc`, ids: { simkl_id: 5000 + i, slug: `show-${i}`, imdb: `tt${2000000 + i}` }, release_date: "03/15/2015", rank: 100 + i, ratings: { simkl: { rating: 7, votes: 100 }, imdb: { rating: 7.1, votes: 1000 } }, status: "ended", total_episodes: 10 });
const TV_130 = [...TV, ...Array.from({ length: 128 }, (_, i) => show(i + 3))];
const MOVIES = [
  { title: "Whalefall", url: "/movies/2398663/whalefall", poster: "20/20528807536ec5fc37", ids: { simkl_id: 2398663, slug: "whalefall", imdb: "tt28535715", tmdb: "1255833" }, release_date: "10/14/2026", rank: 15358, ratings: { simkl: { rating: 6.45, votes: 97 }, imdb: { rating: 6.6, votes: 11102 } }, runtime: "1h 46m", status: "ended", dvd_date: "12/01/2026", certification: "PG-13" },
];
const ANIME = [
  { title: "The Exiled Heavy Knight Knows How to Game the System", title_romaji: "Tsuihou Sareta Tensei Juu Kishi wa Game Chishiki de Musou Suru", poster: "20/202223396223148260", ids: { simkl_id: 2573730, mal: "59741", anilist: "180136", kitsu: "49183", imdb: "tt33334216" }, release_date: "07/02/2026", rank: 4685, ratings: { simkl: { rating: 6.92, votes: 292 }, mal: { rating: 6.8, votes: 24353 } }, status: "ongoing", anime_type: "tv", total_episodes: 26 },
  // (no Kitsu id, as one in five of the trending anime had: found through its MyAnimeList id)
  { title: "The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life", poster: "20/20721795385a9eb3f1", ids: { simkl_id: 3012964, mal: "63431", anilist: "207329", imdb: "tt43691412" }, release_date: "10/06/2026", rank: 2400, ratings: { simkl: { rating: 7.31, votes: 115 }, mal: { rating: 7.4, votes: 12277 } }, status: "ongoing", anime_type: "tv", total_episodes: 12 },
  // (neither Kitsu nor its mapping knows this one: by its IMDb id, and a film)
  { title: "Fool Night", poster: "21/212508650a38c7594a", ids: { simkl_id: 3162132, mal: "64459", imdb: "tt43613803" }, release_date: "11/25/2026", ratings: { simkl: { rating: 8.23, votes: 12 }, mal: { rating: 8.4, votes: 8005 } }, status: "premiere", anime_type: "movie", total_episodes: 1 },
];
const GENRES_TV = [{ name: "Action", slug: "action", count: 500 }, { name: "Drama", slug: "drama", count: 500 }, { name: "Erotica", slug: "erotica", count: 51 }, { name: "Science Fiction", slug: "science-fiction", count: 500 }, { name: "Video Game Play", slug: "video-game-play", count: 1 }];
const GENRES_ANIME = [{ name: "Action", slug: "action", count: 500 }, { name: "Hentai", slug: "hentai", count: 75 }, { name: "Isekai", slug: "isekai", count: 333 }];

// --- what the page offers --------------------------------------------------------------------------
{
  const { simklBrowse: b } = load();
  const m = out(b.meta());
  isPlain(m, "meta");
  eq(m.tabs, [{ id: "discover", name: "Discover" }, { id: "genres", name: "Genres" }, { id: "mine", name: "My Lists" }, { id: "custom", name: "Custom Lists" }]);
  eq(m.types, [{ id: "tv", name: "TV Shows" }, { id: "anime", name: "Anime" }, { id: "movies", name: "Movies" }]);
  eq(m.lists.tv.map((x) => x.id), ["today", "week", "month", "airing", "premieres", "aired"]);
  eq(m.lists.anime, m.lists.tv);
  eq(m.lists.movies, [{ id: "today", name: "Trending today" }, { id: "week", name: "Trending this week" }, { id: "month", name: "Trending this month" }, { id: "upcoming", name: "Coming soon" }, { id: "dvd", name: "New on disc" }]);
  eq(m.statuses.tv, [{ id: "watching", name: "Watching" }, { id: "plantowatch", name: "Plan to Watch" }, { id: "completed", name: "Completed" }, { id: "hold", name: "On Hold" }, { id: "dropped", name: "Dropped" }]);
  eq(m.statuses.anime, m.statuses.tv);
  eq(m.statuses.movies.map((x) => x.id), ["plantowatch", "completed", "dropped"], "a film is never Watching or On Hold");
  eq(Object.keys(m.sorts), ["discover", "mine", "custom"]);
  eq(m.sorts.discover.map((x) => x.id), ["popular", "rating", "rank", "newest", "az"]);
  eq(m.sorts.mine.map((x) => x.id), ["recent", "added", "myrating", "rating", "newest", "az"]);
  eq(m.sorts.custom.map((x) => x.id), ["order", "rating", "newest", "az"]);
  eq(m.years, [{ id: "", name: "Any year" }, { id: "2020s", name: "2020s" }, { id: "2010s", name: "2010s" }, { id: "2000s", name: "2000s" }, { id: "1990s", name: "1990s" }, { id: "older", name: "Before 1990" }]);
  eq(m.account, { connected: false, name: "", plan: "", custom: "signin", hasClientId: false });
  m.tabs.length = 0; // (what is handed out is a copy)
  assert.equal(b.meta().tabs.length, 4);
  assert.equal(calls.length, 0, "meta asks Simkl nothing");
  assert.equal(b.PAGE, 60);
  pass("meta: four tabs, three types, each type's lists and statuses, the sorts and years, and nobody signed in");
}

// --- Simkl's public lists: trending as pages of sixty ------------------------------------------------
{
  const { simklBrowse: b } = load();
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, TV_130, { headers: { "Last-Modified": new Date(clock.t - 2 * HOUR).toUTCString() } });
  const one = out(await b.page({}));
  isPlain(one, "a page");
  eq(Object.keys(one).sort(), RESULT_KEYS);
  eq([one.items.length, one.more, one.total, one.error, one.needs, one.note], [60, true, 130, null, null, "Updated 2 h ago"]);
  eq(Object.keys(one.items[0]).sort(), ITEM_KEYS);
  eq(one.items[0], {
    key: "simkl:1140156", simkl: 1140156, kind: "tv", type: "series", id: "tt7631058", name: "The Lord of the Rings: The Rings of Power",
    poster: poster("12/12241199f59a8d73ff"), year: 2022, sub: "Airing · 24 eps", scores: [{ label: "Simkl", value: "6.9" }, { label: "IMDb", value: "6.8" }], rank: 8592, mine: null,
  });
  eq([one.items[1].id, one.items[1].sub, one.items[1].year, one.items[1].rank], ["tt33043892", "Ended · 20 eps", 2025, 60]);
  assert.equal(new Set(one.items.map((x) => x.key)).size, 60, "a key is there once in a page");
  const two = out(await b.page({ tab: "discover", type: "tv", list: "today", sort: "popular", year: "", page: 2 }));
  eq([two.items.length, two.more, two.total, two.items[0].name], [60, true, 130, "Show 061"]);
  const three = out(await b.page({ page: "3" }));
  eq([three.items.length, three.more, three.total, three.items.at(-1).name], [10, false, 130, "Show 130"]);
  eq((await b.page({ page: 4 })).items, [], "past the end: nothing, and no more");
  assert.equal((await b.page({ page: 4 })).more, false);
  eq((await b.page({ tab: "radio", type: "books", list: "never", sort: "best", year: "1066", page: -3 })).items[0], one.items[0], "what isn't a choice is the first choice there is");
  assert.equal(calls.length, 1, "one file for every page of the list");
  eq(calls[0].headers, [], "nothing but the address goes to the data site: no key, no sign-in, no name in a header");
  assert.equal(calls[0].key, null, "nobody signed in: no key in the address either");
  settled();
  pass("trending: one free file, sixty titles a page with more and the total, each with its Stremio id, line, scores and year");
}
{
  // a film, and anime: by Kitsu id when a Kitsu addon is installed (one lookup for the page's
  // titles without one), by IMDb id when not
  const { simklBrowse: b } = load();
  answer("data.simkl.in/discover/trending/movies/week_500.json", 200, MOVIES);
  const films = out(await b.page({ type: "movies", list: "week" }));
  eq(films.items[0], { key: "simkl:2398663", simkl: 2398663, kind: "movies", type: "movie", id: "tt28535715", name: "Whalefall", poster: poster("20/20528807536ec5fc37"), year: 2026, sub: "1h 46m", scores: [{ label: "Simkl", value: "6.5" }, { label: "IMDb", value: "6.6" }], rank: 15358, mine: null });
  eq([films.more, films.total], [false, 1]);
  answer("data.simkl.in/discover/trending/anime/month_500.json", 200, ANIME);
  const byImdb = out(await b.page({ type: "anime", list: "month" }));
  eq(byImdb.items.map((x) => [x.type, x.id]), [["series", "tt33334216"], ["series", "tt43691412"], ["movie", "tt43613803"]], "no Kitsu addon: every anime by its IMDb id");
  assert.equal(kitsuAsks.length, 0);
  metadataSource.addons = [KITSU_ADDON];
  const byKitsu = out(await b.page({ type: "anime", list: "month" }));
  eq(byKitsu.items.map((x) => [x.type, x.id]), [["series", "kitsu:49183"], ["series", "kitsu:51014"], ["movie", "tt43613803"]]);
  eq(kitsuAsks, [["63431", "64459"]], "the titles without a Kitsu id are looked up together, once");
  eq(byKitsu.items[0].scores, [{ label: "Simkl", value: "6.9" }, { label: "MAL", value: "6.8" }]);
  eq(byKitsu.items[2].scores, [{ label: "MAL", value: "8.4" }, { label: "Simkl", value: "8.2" }], "a score a dozen people gave comes second");
  eq(byKitsu.items.map((x) => x.sub), ["Airing · 26 eps", "Airing · 12 eps", "New · Movie"]);
  metadataSource.addons = [];
  assert.equal(calls.filter((c) => c.host === "data.simkl.in").length, 3);
  settled();
  pass("films open as movies; anime by Kitsu id with a Kitsu addon (one lookup for a page), else by IMDb id");
}

// --- order and years -----------------------------------------------------------------------------------
{
  const { simklBrowse: b } = load();
  const title = (id, name, date, rank, rating, votes) => ({ title: name, poster: "10/10abc", ids: { simkl_id: id, imdb: `tt${id}` }, release_date: date, rank, ratings: { simkl: { rating, votes }, imdb: { rating: null, votes: 9 } }, status: "ended", total_episodes: 8 });
  answer("data.simkl.in/discover/trending/tv/month_500.json", 200, [
    title(1, "bravo", "05/05/2012", 20, 8.5, 500), title(2, "Alpha", "01/01/1985", 900, 9.9, 3), title(3, "Charlie 10", "07/07/2021", 5, 9.1, 60), title(4, "Charlie 9", "12/01/2021", null, null, null),
  ]);
  const names = async (q) => out(await b.page({ type: "tv", list: "month", ...q })).items.map((x) => x.name);
  eq(await names({}), ["bravo", "Alpha", "Charlie 10", "Charlie 9"], "most watched: Simkl's own order");
  eq(await names({ sort: "rating" }), ["Charlie 10", "bravo", "Alpha", "Charlie 9"], "top rated: three votes of 9.9 don't lead");
  eq(await names({ sort: "rank" }), ["Charlie 10", "bravo", "Alpha", "Charlie 9"], "by rank, the unranked last");
  eq((await b.page({ type: "tv", list: "month", sort: "rank" })).items.map((x) => x.sub), ["#5 · Ended · 8 eps", "#20 · Ended · 8 eps", "#900 · Ended · 8 eps", "Ended · 8 eps"]);
  eq(await names({ sort: "newest" }), ["Charlie 9", "Charlie 10", "bravo", "Alpha"]);
  eq(await names({ sort: "az" }), ["Alpha", "bravo", "Charlie 9", "Charlie 10"], "A to Z, whatever the case, 9 before 10");
  eq(await names({ year: "2020s" }), ["Charlie 10", "Charlie 9"]);
  eq(await names({ year: "2010s", sort: "az" }), ["bravo"]);
  eq(await names({ year: "older" }), ["Alpha"]);
  eq(await names({ year: "2000s" }), []);
  const old = await b.page({ type: "tv", list: "month", year: "2020s" });
  eq([old.total, old.more, old.error], [2, false, null], "the total is what the filter leaves");
  eq((await b.page({ type: "tv", list: "month", year: "2000s" })).total, 0);
  eq((await b.page({ type: "tv", list: "month", sort: "rating" })).items[1].scores, [{ label: "Simkl", value: "8.5" }], "a score Simkl has no number for isn't shown");
  assert.equal(calls.filter((c) => c.path.includes("month_500")).length, 2, "sorting and filtering ask Simkl nothing more"); // (the anime file above, and this one)
  settled();
  pass("sort (most watched, top rated with a votes floor, rank, newest, A to Z) and year filters work over the whole file");
}

// --- genres ------------------------------------------------------------------------------------------
{
  let { simklBrowse: b } = load();
  const before = calls.length;
  answer("data.simkl.in/discover/trending/tv/genre/index.json", 200, GENRES_TV);
  const g = out(await b.genres("tv"));
  isPlain(g, "genres");
  eq(g, { genres: [{ slug: "action", name: "Action", count: 500 }, { slug: "drama", name: "Drama", count: 500 }, { slug: "science-fiction", name: "Science Fiction", count: 500 }], error: null }, "the adult genre and the recorded gameplay are left out");
  await b.genres("tv");
  eq((await b.genres("books")).genres.length, 3, "what isn't a type is TV");
  answer("data.simkl.in/discover/trending/anime/genre/index.json", 200, GENRES_ANIME);
  eq((await b.genres("anime")).genres.map((x) => x.slug), ["action", "isekai"]);
  eq(since(before), ["data.simkl.in/discover/trending/tv/genre/index.json", "data.simkl.in/discover/trending/anime/genre/index.json"], "a type's genres are asked for once");
  answer("data.simkl.in/discover/trending/tv/genre/drama_month_500.json", 200, [TV[1]]);
  const drama = out(await b.page({ tab: "genres", type: "tv", list: "drama" }));
  eq([drama.items.length, drama.items[0].id, drama.error], [1, "tt33043892", null]);
  answer("data.simkl.in/discover/trending/tv/genre/science-fiction_month_500.json", 200, [TV[0]]);
  eq((await b.page({ tab: "genres", type: "tv", list: "Science Fiction" })).items[0].id, "tt7631058", "a genre by its name too");
  answer("data.simkl.in/discover/trending/tv/genre/action_month_500.json", 200, [TV[0], TV[1]]);
  eq((await b.page({ tab: "genres", type: "tv" })).items.length, 2, "no genre named: the first");
  eq((await b.page({ tab: "genres", type: "tv", list: "erotica" })).items.length, 2, "a hidden genre is never fetched: the first one instead");
  eq((await b.page({ tab: "genres", type: "tv", list: "../../x" })).items.length, 2);
  assert.equal(calls.some((c) => /erotica|hentai|video-game|\.\./.test(c.path)), false);
  // after a restart the genres are still there (kept a day), then asked for again
  b = load().simklBrowse;
  const kept = calls.length;
  eq((await b.genres("tv")).genres.length, 3);
  assert.equal(calls.length, kept, "kept a day, a restart included");
  clock.t += 25 * HOUR;
  answer("data.simkl.in/discover/trending/tv/genre/index.json", "down");
  eq((await b.genres("tv")).genres.length, 3, "Simkl down: the genres as last read");
  // (an index that just failed isn't asked for again at every page of a genre: each try could wait
  // out the whole timeout)
  const failedAt = calls.length;
  eq((await b.genres("tv")).genres.length, 3);
  answer("data.simkl.in/discover/trending/tv/genre/drama_month_500.json", 200, [TV[1]]);
  eq((await b.page({ tab: "genres", type: "tv", list: "drama" })).items.length, 1);
  eq((await b.page({ tab: "genres", type: "tv", list: "drama", page: 2 })).items.length, 0);
  eq(since(failedAt), ["data.simkl.in/discover/trending/tv/genre/drama_month_500.json"], "the index isn't asked for again for two minutes after it failed");
  clock.t += 3 * MIN;
  answer("data.simkl.in/discover/trending/tv/genre/index.json", 200, [...GENRES_TV, { name: "War", slug: "war", count: 116 }]);
  eq((await b.genres("tv")).genres.length, 4, "…and is, after that");
  settled();
  pass("genres come from Simkl's index (adult and junk genres hidden), a genre's titles from its own file");
}

// --- calendars: airing next, premieres, last aired, coming soon; and new on disc ------------------------
{
  const { simklBrowse: b } = load();
  // (it is noon, the day after wherever the tests above left the clock)
  const today = (Math.floor(clock.t / (24 * HOUR)) + 1) * 24 * HOUR;
  clock.t = today + 12 * HOUR;
  const at = (days, hour = 12) => new Date(today + days * 24 * HOUR + hour * HOUR).toISOString().replace(".000Z", "Z");
  const ep = (id, days, season, episode, hour) => ({ simkl_id: id, date: at(days, hour), finale_type: null, episode: { season, episode, title: `Episode ${episode}`, runtime: 24, url: "https://simkl.com/tv/x" } });
  const record = (id, name, status, imdb) => ({ title: name, url: `/tv/${id}/x`, alt_titles: [], poster: "77/7773004b847da6cbf", ids: { simkl_id: id, slug: "x", ...(imdb ? { imdb } : {}) }, release_date: "2019-01-11T05:00:00Z", rank: 60208, ratings: { simkl: { rating: null, votes: null } }, status, total_episodes: 242 });
  const calendar = {
    // (in the order Simkl has them: by time)
    calendar: [ep(503, -1, 3, 1, 8), ep(501, -1, 5, 16), ep(501, 1, 5, 17), ep(502, 2, 1, 1), ep(504, 3, 1, 1), ep(506, 4, 1, 1), ep(505, 5, 0, 1), ep(503, 6, 3, 2), ep(501, 8, 5, 18), ep(502, 9, 1, 2)],
    metadata: {
      501: record(501, "Still Running", "ongoing", "tt0000501"),
      502: record(502, "Brand New", "premiere", "tt0000502"),
      503: record(503, "Back Again", "ongoing", "tt0000503"),
      // (a record with next to nothing in it, as a few of Simkl's are)
      504: { title: "Barely Known", poster: "21/213815011954bfca57", release_date: "2026-01-05", rank: 0, ratings: { simkl: { rating: null, votes: null } }, url: "https://simkl.com/tv/504/barely-known", ids: { simkl_id: 504, slug: "barely-known", tmdb: null, imdb: null } },
      505: record(505, "Coming Up", "soon", "tt0000505"),
      // (506 has an airing and no record: left out)
    },
  };
  answer("data.simkl.in/calendar/v2/tv.json", 200, calendar);
  const airing = out(await b.page({ type: "tv", list: "airing" }));
  isPlain(airing, "a calendar's page");
  eq(airing.items.map((x) => [x.name, x.sub]), [
    ["Still Running", `${localDay(Date.parse(at(1)))} · S05E17`], ["Brand New", `${localDay(Date.parse(at(2)))} · S01E01`],
    ["Coming Up", `${localDay(Date.parse(at(5)))} · S00E01`], ["Back Again", `${localDay(Date.parse(at(6)))} · S03E02`],
  ], "airing next: from now on, each title once, soonest first");
  eq(airing.items.map((x) => x.id), ["tt0000501", "tt0000502", "tt0000505", "tt0000503"], "a title Simkl gives no id for isn't shown: nothing could open it");
  eq([airing.total, airing.more], [4, false]);
  const aired = out(await b.page({ type: "tv", list: "aired" }));
  eq(aired.items.map((x) => [x.name, x.sub]), [["Still Running", `${localDay(Date.parse(at(-1)))} · S05E16`], ["Back Again", `${localDay(Date.parse(at(-1, 8)))} · S03E01`]], "last aired: what is behind us, the latest first");
  const premieres = out(await b.page({ type: "tv", list: "premieres" }));
  eq(premieres.items.map((x) => [x.name, x.sub.split(" · ")[1]]), [["Brand New", "S01E01"], ["Back Again", "S03E01"], ["Coming Up", "S00E01"]], "premieres: first episodes (those ahead, then those just gone), then the other titles Simkl marks new or coming");
  assert.equal(calls.filter((c) => c.path === "data.simkl.in/calendar/v2/tv.json").length, 1, "one calendar file for the three lists");
  // anime has no seasons; films have no episodes, and their day is a date
  answer("data.simkl.in/calendar/v2/anime.json", 200, { calendar: [{ simkl_id: 3198578, date: at(2), finale_type: null, episode: { episode: 20, title: "Episode 20", runtime: 25 } }], metadata: { 3198578: { title: "GuAn", poster: "20/2043736522d3506925", ids: { simkl_id: 3198578, imdb: "tt44687828", mal: "62789" }, release_date: "2026-07-27T15:00:00Z", rank: 5720, ratings: { simkl: { rating: 8.9, votes: 10 }, mal: { rating: 7.3, votes: 207 } }, status: "ongoing", anime_type: "ona", total_episodes: 26 } } });
  eq((await b.page({ type: "anime", list: "airing" })).items.map((x) => [x.id, x.sub]), [["tt44687828", `${localDay(Date.parse(at(2)))} · E20`]]);
  answer("data.simkl.in/calendar/v2/movie_release.json", 200, {
    calendar: [{ simkl_id: 603, date: at(-1, 5), finale_type: null }, { simkl_id: 601, date: at(1, 5), finale_type: null }, { simkl_id: 602, date: at(5, 5), finale_type: null }, { simkl_id: 604, date: at(7, 5), finale_type: null }],
    metadata: {
      601: { title: "Out Friday", poster: null, ids: { simkl_id: 601, imdb: "tt45152661", tmdb: "303313" }, release_date: at(1, 5), rank: null, ratings: { simkl: { rating: null, votes: null }, imdb: { rating: null, votes: 6 } }, runtime: "1h 59m", status: "soon" },
      // (a TMDB id alone, as two thirds of the films coming soon have: nothing here can open it)
      602: { title: "Out Later", poster: "20/20abc", ids: { simkl_id: 602, tmdb: "303314" }, release_date: at(5, 5), status: "soon" },
      603: { title: "Out Already", poster: "20/20abd", ids: { simkl_id: 603, imdb: "tt45152663" }, release_date: at(-1, 5), status: "premiere" },
      604: { title: "Out Later Still", poster: "20/20abe", ids: { simkl_id: 604, imdb: "tt45152664" }, release_date: at(7, 5), status: "soon" },
    },
  });
  const soon = out(await b.page({ type: "movies", list: "upcoming" }));
  eq(soon.items.map((x) => [x.name, x.type, x.id, x.sub]), [["Out Friday", "movie", "tt45152661", utcDay(Date.parse(at(1, 5)))], ["Out Later Still", "movie", "tt45152664", utcDay(Date.parse(at(7, 5)))]], "coming soon: films still to come out (one known by its TMDB id alone left out)");
  eq([soon.total, soon.more], [2, false]);
  assert.match(soon.items[0].sub, /^(Sun|Mon|Tue|Wed|Thu|Fri|Sat) \d{1,2} Jan$/);
  assert.equal(soon.items[0].poster, "https://images.metahub.space/poster/small/tt45152661/img", "no poster at Simkl: Stremio's own for the title");
  assert.equal(soon.items[1].poster, poster("20/20abe"));
  answer("data.simkl.in/discover/trending/movies/today_500.json", 200, MOVIES);
  eq((await b.page({ type: "movies", list: "airing" })).items.map((x) => x.name), ["Whalefall"], "a list a type doesn't have is the type's first (trending today)");
  answer("data.simkl.in/discover/dvd/releases_500.json", 200, [{ ...MOVIES[0], dvd_date: "01/10/2026" }]);
  eq((await b.page({ type: "movies", list: "dvd" })).items.map((x) => [x.id, x.sub]), [["tt28535715", "On disc Sat 10 Jan"]]);
  settled();
  pass("calendars: airing next, last aired and premieres from one file; films coming soon; new on disc by its date");
}

// --- kept: for how long, across a restart, and when Simkl doesn't answer ----------------------------------
{
  cached.clear();
  let b = load().simklBrowse;
  let n = calls.length;
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, TV_130);
  const first = await b.page({});
  clock.t += 59 * MIN;
  await b.page({});
  assert.equal(calls.length, n + 1, "trending today stands for an hour");
  // a restart: the first two pages are there at once, Simkl's count with them; the third reads the file
  b = load().simklBrowse;
  const again = await b.page({});
  eq([again.items, again.total, again.more], [first.items, 130, true]);
  eq((await b.page({ page: 2 })).items.length, 60);
  assert.equal(calls.length, n + 1, "after a restart the kept pages cost nothing");
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, TV_130);
  eq((await b.page({ page: 3 })).items.length, 10);
  assert.equal(calls.length, n + 2);
  b = load().simklBrowse;
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, TV_130);
  eq((await b.page({ sort: "az" })).total, 130, "a sort needs the whole list: read again after a restart");
  assert.equal(calls.length, n + 3);
  // an hour on Simkl is asked again; when it doesn't answer, the older copy stands in, and says so
  clock.t += 61 * MIN;
  n = calls.length;
  answer("data.simkl.in/discover/trending/tv/today_500.json", 503, "Service Unavailable");
  const stale = out(await b.page({}));
  eq([stale.items, stale.error, stale.total], [first.items, null, 130], "Simkl down: the older copy");
  assert.match(stale.note, /^Simkl isn't answering\. This list is from 1 h ago\.$/);
  await b.page({ page: 2 });
  assert.equal(calls.length, n + 1, "a file that just failed isn't asked for at every page");
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, [TV[1]]);
  eq((await b.page({ refresh: true })).items.map((x) => x.name), ["Dexter: Resurrection"], "asked again when the viewer says so");
  assert.equal(calls.length, n + 2);
  // the week's list stands for twelve hours
  answer("data.simkl.in/discover/trending/tv/week_500.json", 200, TV);
  await b.page({ list: "week" });
  clock.t += 11 * HOUR;
  await b.page({ list: "week" });
  clock.t += 2 * HOUR;
  answer("data.simkl.in/discover/trending/tv/week_500.json", 200, TV);
  await b.page({ list: "week" });
  assert.equal(calls.filter((c) => c.path.includes("week_500")).length - 1, 2, "a week's list is read again after twelve hours"); // (less the films' week above)
  assert.equal([...cached.keys()].every((k) => k.startsWith("simklBrowse:") || k.startsWith("kitsuOfMal:")), true);
  assert.equal(JSON.parse(cached.get("simklBrowse:trend/tv/week")).rows.length, 2);
  settled();
  pass("public lists are kept (today an hour, the rest half a day), two pages of each across a restart, and an older copy stands in when Simkl is down");
}
{
  // nothing kept and no answer: a sentence, never a throw
  cached.clear();
  const { simklBrowse: b } = load();
  answer("data.simkl.in/discover/trending/anime/today_500.json", "down");
  eq(out(await b.page({ type: "anime" })), { items: [], more: false, total: 0, error: "Simkl isn't answering right now. Try again in a while.", needs: null, note: null });
  // (a path Simkl doesn't have answers 404 with a web page; so may anything in between, with a 200)
  answer("data.simkl.in/discover/trending/anime/today_500.json", 404, null, { html: true });
  assert.match((await b.page({ type: "anime" })).error, /isn't answering/);
  answer("data.simkl.in/discover/trending/anime/today_500.json", 200, null, { html: true });
  assert.match((await b.page({ type: "anime" })).error, /isn't answering/);
  answer("data.simkl.in/discover/trending/anime/today_500.json", 200, { error: "nope" });
  assert.match((await b.page({ type: "anime" })).error, /isn't answering/, "not a list");
  answer("data.simkl.in/calendar/v2/anime.json", 200, []);
  assert.match((await b.page({ type: "anime", list: "airing" })).error, /isn't answering/, "not a calendar");
  answer("data.simkl.in/discover/trending/anime/genre/index.json", 404, null, { html: true });
  eq(await b.genres("anime"), { genres: [], error: "Simkl isn't answering right now. Try again in a while." });
  answer("data.simkl.in/discover/trending/anime/genre/index.json", "down");
  assert.match((await b.page({ tab: "genres", type: "anime", list: "hentai" })).error, /isn't answering/);
  assert.equal(calls.some((c) => c.path.includes("hentai")), false, "a hidden genre isn't fetched even when the index is out of reach");
  answer("data.simkl.in/discover/trending/anime/today_500.json", 200, [null, 7, {}, { title: "No id" }, { ids: { simkl_id: 5 } }, { title: "Bare", ids: { simkl_id: 7, imdb: "tt0000007" } }, { title: "Nothing opens it", ids: { simkl_id: 8 } }]);
  eq((await b.page({ type: "anime" })).items, [{ key: "simkl:7", simkl: 7, kind: "anime", type: "series", id: "tt0000007", name: "Bare", poster: "https://images.metahub.space/poster/small/tt0000007/img", year: null, sub: "", scores: [], rank: null, mine: null }], "an entry without a name or an id is left out, and so is one no id of which opens");
  for (const odd of [undefined, null, 7, "x", [], { page: "x" }]) assert.equal(Array.isArray((await b.page(odd)).items), true);
  assert.equal(cached.has("simklBrowse:trend/anime/airing"), false, "nothing is kept of a failure");
  script.length = 0;
  unanswered.length = 0;
  pass("Simkl down, a web page for an answer, or something that isn't a list: a sentence for the screen, never a throw");
}

// --- My Lists: asked for only when Simkl says they changed ------------------------------------------------
const stamps = (over = {}) => ({
  all: "2026-01-15T07:12:20Z", settings: { all: "2026-01-02T22:53:03Z" },
  tv_shows: { all: "2026-01-14T10:00:00Z", rated_at: null, playback: null, plantowatch: "2026-01-10T10:00:00Z", watching: "2026-01-14T10:00:00Z", completed: null, hold: null, dropped: null, removed_from_list: null, ...(over.tv_shows || {}) },
  anime: { all: null, rated_at: null, plantowatch: null, watching: null, completed: null, hold: null, dropped: null, removed_from_list: null, ...(over.anime || {}) },
  movies: { all: null, rated_at: null, plantowatch: null, completed: null, dropped: null, removed_from_list: null, ...(over.movies || {}) },
  custom_lists: { lists: { all: "2026-01-10T00:00:00Z", regular: "2026-01-10T00:00:00Z", favorites: null, recommendations: null, auto: null, ...(over.custom || {}) } },
  ...(over.top || {}),
});
const FUTURAMA = { added_to_watchlist_at: "2014-11-12T18:42:53Z", last_watched_at: "2026-01-04T19:40:59Z", user_rated_at: null, user_rating: null, status: "watching", last_watched: "S08E02", next_to_watch: "S08E03", watched_episodes_count: 126, total_episodes_count: 165, not_aired_episodes_count: 11, show: { title: "Futurama", poster: "18/18421459bbf0f06beb", year: 1999, ids: { simkl: 3407, slug: "futurama", imdb: "tt0149460", tvdb: "73871" } } };
const CHARMED = { added_to_watchlist_at: "2025-12-01T10:00:00Z", last_watched_at: "2026-01-10T10:00:00Z", user_rated_at: "2026-01-10T10:00:00Z", user_rating: 9, status: "watching", last_watched: "S01E22", next_to_watch: null, watched_episodes_count: 22, total_episodes_count: 22, not_aired_episodes_count: 0, show: { title: "Charmed", poster: "29/2997cb1d2e", year: 1998, ids: { simkl: 297, slug: "charmed", imdb: "tt0158552" } } };
const NEWER = { added_to_watchlist_at: "1970-01-01T00:00:01Z", last_watched_at: null, user_rating: 4, status: "watching", last_watched: null, next_to_watch: "S01E01", watched_episodes_count: 0, total_episodes_count: 8, not_aired_episodes_count: 2, show: { title: "Silo", poster: "13/139014550692f3112d", year: 2023, ids: { simkl: 1648964, slug: "silo", imdb: "tt14688458" } } };
{
  cached.clear();
  storage.clear();
  watch("main");
  connect("main");
  let { simklBrowse: b, simkl, simklScrobble } = load();
  let n = calls.length;
  eq(b.meta().account, { connected: true, name: "sam", plan: "vip", custom: "ok", hasClientId: true });
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA, CHARMED, NEWER] });
  const mine = out(await b.page({ tab: "mine", type: "tv", list: "watching" }));
  isPlain(mine, "my list");
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/sync/all-items/shows/watching"], "what changed first, then the one list");
  eq(calls.slice(n).map((c) => [c.auth, c.key]), [["Bearer AT-main", KEY], ["Bearer AT-main", KEY]]);
  eq([mine.items.length, mine.more, mine.total, mine.error, mine.needs, mine.note], [3, false, 3, null, null, "Updated just now"]);
  eq(mine.items[0], { key: "simkl:297", simkl: 297, kind: "tv", type: "series", id: "tt0158552", name: "Charmed", poster: poster("29/2997cb1d2e"), year: 1998, sub: "Up to date", scores: [], rank: null, mine: { status: "watching", rating: 9 } });
  eq(mine.items.map((x) => [x.name, x.sub, x.mine.rating]), [["Charmed", "Up to date", 9], ["Futurama", "S08E03 · 28 left", null], ["Silo", "S01E01 · 6 left", 4]], "last watched first; the next episode and how many are left");
  // again, the other sorts and a year: nothing asked
  n = calls.length;
  const names = async (q) => (await b.page({ tab: "mine", type: "tv", list: "watching", ...q })).items.map((x) => x.name);
  eq(await names({ sort: "added" }), ["Charmed", "Futurama", "Silo"], "date added (Simkl's \"very long ago\" last)");
  eq(await names({ sort: "myrating" }), ["Charmed", "Silo", "Futurama"]);
  eq((await b.page({ tab: "mine", type: "tv", sort: "myrating" })).items[0].sub, "Rated 9/10 · Up to date");
  eq(await names({ sort: "newest" }), ["Silo", "Futurama", "Charmed"]);
  eq(await names({ sort: "az" }), ["Charmed", "Futurama", "Silo"]);
  eq(await names({ year: "1990s", sort: "az" }), ["Charmed", "Futurama"]);
  assert.equal(calls.length, n, "sorts, years and pages of a list already read ask nothing");
  // a quarter of an hour on Simkl is asked what changed: nothing did, so the list isn't read again
  clock.t += 16 * MIN;
  answer("api.simkl.com/sync/activities", 200, stamps({ top: { all: "2026-01-15T12:10:00Z" }, movies: { plantowatch: "2026-01-15T12:10:00Z" } }));
  await b.page({ tab: "mine", type: "tv", list: "watching" });
  eq(since(n), ["api.simkl.com/sync/activities"], "nothing moved in this list: no second read of it (another list moving doesn't count)");
  // ...its bucket moved: read again
  clock.t += 16 * MIN;
  n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps({ tv_shows: { watching: "2026-01-15T12:30:00Z" } }));
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA] });
  eq((await b.page({ tab: "mine", type: "tv", list: "watching" })).items.map((x) => x.name), ["Futurama"]);
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/sync/all-items/shows/watching"], "the list's bucket moved: read again");
  // ...a title removed from the library, or a rating changed, moves it too
  for (const moved of [{ removed_from_list: "2026-01-15T12:50:00Z" }, { removed_from_list: "2026-01-15T12:50:00Z", rated_at: "2026-01-15T13:10:00Z" }]) {
    clock.t += 16 * MIN;
    n = calls.length;
    answer("api.simkl.com/sync/activities", 200, stamps({ tv_shows: { watching: "2026-01-15T12:30:00Z", ...moved } }));
    answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA, CHARMED] });
    await b.page({ tab: "mine", type: "tv", list: "watching" });
    assert.equal(calls.length, n + 2);
  }
  const last = stamps({ tv_shows: { watching: "2026-01-15T12:30:00Z", removed_from_list: "2026-01-15T12:50:00Z", rated_at: "2026-01-15T13:10:00Z" } });
  // the viewer's own refresh, and something marked watched from here, ask at once
  n = calls.length;
  answer("api.simkl.com/sync/activities", 200, last);
  await b.page({ tab: "mine", type: "tv", list: "watching", refresh: true });
  perf.t += 5000;
  simklScrobble.sentAt = perf.t - 1000;
  answer("api.simkl.com/sync/activities", 200, last);
  await b.page({ tab: "mine", type: "tv", list: "watching" });
  await b.page({ tab: "mine", type: "tv", list: "watching" });
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/sync/activities"], "asked what changed again on a refresh and after a scrobble, and the list still not read");
  // a restart inside the quarter of an hour: nothing asked, the list from storage
  b = load().simklBrowse;
  n = calls.length;
  eq((await b.page({ tab: "mine", type: "tv", list: "watching" })).items.map((x) => x.name), ["Charmed", "Futurama"]);
  assert.equal(calls.length, n, "after a restart the list as kept, and Simkl not asked before its time");
  // another list of the same account: one more read (what changed is already known)
  answer("api.simkl.com/sync/all-items/anime/hold", 200, {});
  eq(out(await b.page({ tab: "mine", type: "anime", list: "hold" })), { items: [], more: false, total: 0, error: null, needs: null, note: "Updated just now" }, "an empty list is Simkl's {}: no titles, and no error");
  answer("api.simkl.com/sync/all-items/anime/watching", 200, { anime: [{ added_to_watchlist_at: "2026-01-05T00:13:09Z", last_watched_at: "2026-01-05T00:13:09Z", user_rating: 10, status: "watching", last_watched: "E147", next_to_watch: "E148", watched_episodes_count: 147, total_episodes_count: 148, not_aired_episodes_count: 0, show: { title: "Hunter x Hunter", year: 2011, ids: { simkl: 40398, imdb: "tt2098220", mal: "11061", kitsu: "6448" } }, anime_type: "tv" }] });
  eq((await b.page({ tab: "mine", type: "anime" })).items.map((x) => [x.id, x.sub, x.poster]), [["tt2098220", "E148 · 1 left", "https://images.metahub.space/poster/small/tt2098220/img"]], "anime counts episodes without seasons");
  answer("api.simkl.com/sync/all-items/movies/plantowatch", 200, { movies: [{ added_to_watchlist_at: "2026-01-10T20:13:02Z", last_watched_at: null, user_rating: null, status: "plantowatch", watched_episodes_count: 0, total_episodes_count: 0, not_aired_episodes_count: 0, movie: { title: "The Godfather", poster: "10/102447562f6b49ff3a", year: 1972, ids: { simkl: 53434, slug: "the-godfather", imdb: "tt0068646", tmdb: "238" } } }] });
  eq((await b.page({ tab: "mine", type: "movies", list: "watching" })).items.map((x) => [x.type, x.id, x.sub, x.mine.status]), [["movie", "tt0068646", "", "plantowatch"]], "a film is never Watching: its first list instead");
  eq(since(n), ["api.simkl.com/sync/all-items/anime/hold", "api.simkl.com/sync/all-items/anime/watching", "api.simkl.com/sync/all-items/movies/plantowatch"]);
  // a public list knows what is in the viewer's lists already read
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, [{ title: "Futurama", ids: { simkl_id: 3407, imdb: "tt0149460" } }, TV[0]]);
  eq((await b.page({})).items.map((x) => x.mine), [{ status: "watching", rating: null }, null]);
  eq([calls.at(-1).key, calls.at(-1).headers, calls.at(-1).auth], [KEY, [], null], "signed in, the data site gets the key in the address as Simkl asks, and still no header and no sign-in");
  // "Top rated" needs Simkl's scores for the list: one more request, the first time only
  n = calls.length;
  answer("api.simkl.com/ratings/tv?user_watchlist=watching&fields=simkl,ext,rank", 200, [{ id: 3407, rank: 30, simkl: { rating: 8.6, votes: 9000 }, imdb: { rating: 8.5, votes: 250000 } }, { id: 297, rank: 400, simkl: { rating: 7.3, votes: 800 }, imdb: { rating: 7.1, votes: 90000 } }]);
  const rated = out(await b.page({ tab: "mine", type: "tv", list: "watching", sort: "rating" }));
  eq(rated.items.map((x) => [x.name, x.scores, x.rank]), [["Futurama", [{ label: "Simkl", value: "8.6" }, { label: "IMDb", value: "8.5" }], 30], ["Charmed", [{ label: "Simkl", value: "7.3" }, { label: "IMDb", value: "7.1" }], 400]]);
  await b.page({ tab: "mine", type: "tv", list: "watching", sort: "rating" });
  eq(since(n), ["api.simkl.com/ratings/tv?user_watchlist=watching&fields=simkl,ext,rank"]);
  assert.equal(script.length + unanswered.length, 0);
  assert.equal(simkl.connected(), true);
  pass("My Lists: activities first, a list read only when its bucket moved, kept across a restart, sorted and filtered without asking");
}
{
  // kept per viewer and per key: another viewer has their own, and a new key starts over
  let { simklBrowse: b } = load();
  watch("two");
  connect("two", { clientId: KEY2, access: "AT-two", user: { name: "kim", id: 77, type: "pro" } });
  let n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [NEWER] });
  eq((await b.page({ tab: "mine", type: "tv" })).items.map((x) => x.name), ["Silo"], "another viewer: their own list, asked for with their own sign-in");
  eq(calls.slice(n).map((c) => [c.auth, c.key]), [["Bearer AT-two", KEY2], ["Bearer AT-two", KEY2]]);
  eq((await b.page({})).items.map((x) => x.mine), [null, null], "and the first viewer's marks aren't theirs");
  watch("main");
  n = calls.length;
  eq((await b.page({ tab: "mine", type: "tv" })).items.map((x) => x.name), ["Charmed", "Futurama"]);
  assert.equal(calls.length, n, "back to the first viewer: their list as kept");
  eq([...storage.keys()].filter((k) => k.startsWith("dxbi.simkl.browse")).sort(), [
    "dxbi.simkl.browse.main", "dxbi.simkl.browse.main.mine/anime/hold", "dxbi.simkl.browse.main.mine/anime/watching", "dxbi.simkl.browse.main.mine/movies/plantowatch", "dxbi.simkl.browse.main.mine/tv/watching",
    "dxbi.simkl.browse.two", "dxbi.simkl.browse.two.mine/tv/watching",
  ]);
  // the same viewer with another Simkl key: nothing kept is theirs any more
  connect("main", { clientId: KEY3 });
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [NEWER] });
  eq((await b.page({ tab: "mine", type: "tv" })).items.map((x) => x.name), ["Silo"]);
  eq(calls.slice(n).map((c) => c.key), [KEY3, KEY3], "a new key: asked afresh");
  eq([...storage.keys()].filter((k) => k.startsWith("dxbi.simkl.browse.main")).sort(), ["dxbi.simkl.browse.main", "dxbi.simkl.browse.main.mine/tv/watching"], "and the other key's lists are gone");
  const everything = JSON.stringify([...storage, ...cached]);
  for (const secret of SECRETS) assert.equal(everything.includes(secret), false, "no key and no sign-in in anything kept");
  // another viewer takes over while a list is on its way: it is nobody's answer, and isn't kept
  watch("two");
  answer("api.simkl.com/sync/activities", 200, stamps({ tv_shows: { watching: "2026-01-16T09:00:00Z" } }));
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [NEWER, CHARMED] }, { then: () => watch("main") });
  const crossed = await b.page({ tab: "mine", type: "tv", refresh: true });
  eq([crossed.items, crossed.needs], [[], null]);
  assert.match(crossed.error, /isn't answering/);
  eq((await b.page({ tab: "mine", type: "tv" })).items.map((x) => x.name), ["Silo"], "the viewer now watching still has their own list");
  watch("two");
  assert.equal(JSON.parse(storage.get("dxbi.simkl.browse.two.mine/tv/watching")).rows.length, 1, "and the other's kept list wasn't touched");
  watch("main");
  // deleting a viewer forgets theirs alone; disconnecting forgets one's own
  b.reset("two");
  eq([...storage.keys()].filter((k) => k.startsWith("dxbi.simkl.browse")).sort(), ["dxbi.simkl.browse.main", "dxbi.simkl.browse.main.mine/tv/watching"]);
  const loaded = load();
  b = loaded.simklBrowse;
  eq((await b.page({ tab: "mine", type: "tv" })).items.length, 1);
  loaded.simkl.disconnect();
  eq([...storage.keys()].filter((k) => k.startsWith("dxbi.simkl.browse")), [], "disconnecting forgets the lists");
  n = calls.length;
  eq(out(await b.page({ tab: "mine", type: "tv" })), { items: [], more: false, total: 0, error: "Connect Simkl to see your lists.", needs: "signin", note: null });
  eq(await b.open("simkl:1648964"), { error: "Open the list again, then pick the title." }, "nor does a title of theirs open by its key any more");
  eq(b.meta().account, { connected: false, name: "", plan: "", custom: "signin", hasClientId: true });
  assert.equal(calls.length, n, "nobody signed in: Simkl isn't asked");
  settled();
  pass("the viewer's lists are kept per viewer and per Simkl key, and forgotten on disconnect and when a viewer is deleted");
}
{
  // what is in the way: nobody signed in, a kids profile, Simkl's older sign-in, a free account
  const { simklBrowse: b, simkl } = load();
  const n = calls.length;
  watch("nobody");
  eq(out(await b.customLists("all")), { lists: [], error: "Connect Simkl to see your lists.", needs: "signin" });
  eq((await b.page({ tab: "custom", list: "1" })).needs, "signin");
  watch("kid", 7);
  connect("kid");
  eq(b.meta().account, { connected: false, name: "", plan: "", custom: "signin", hasClientId: true });
  eq(out(await b.page({ tab: "mine" })), { items: [], more: false, total: 0, error: "Simkl is off for kids profiles.", needs: "signin", note: null });
  eq(await b.page({ tab: "custom" }), { items: [], more: false, total: 0, error: "Simkl is off for kids profiles.", needs: "signin", note: null });
  eq(await b.customLists("all"), { lists: [], error: "Simkl is off for kids profiles.", needs: "signin" });
  eq(await b.page({}), { items: [], more: false, total: 0, error: "Simkl is off for kids profiles.", needs: null, note: null }, "nor Simkl's public lists, which no rating filters");
  eq(await b.genres("tv"), { genres: [], error: "Simkl is off for kids profiles." });
  eq(await b.connect(KEY), { error: "Simkl is off for kids profiles." });
  assert.equal(calls.length, n, "none of that asks Simkl anything");
  // an older (AUTH V1) sign-in reads the lists, but Simkl gives it no custom lists
  watch("old");
  connect("old", { auth: 1, access: "AT-v1", refresh: "", exp: 0 });
  assert.equal(b.meta().account.custom, "v2");
  eq(out(await b.customLists("all")), { lists: [], error: "Custom lists need Simkl's newer sign-in. Reconnect Simkl to see them.", needs: "v2" });
  eq((await b.page({ tab: "custom", list: "1" })).needs, "v2");
  assert.equal(calls.length, n);
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/sync/all-items/shows/completed", 200, { shows: [CHARMED] });
  eq((await b.page({ tab: "mine", type: "tv", list: "completed" })).items.map((x) => [x.name, x.sub, x.mine.status]), [["Charmed", "22 eps", "completed"]]);
  // ...and when Simkl no longer takes it, the viewer is asked to sign in again, and nothing stays kept
  clock.t += 16 * MIN;
  answer("api.simkl.com/sync/activities", 401, { error: "user_token_failed" });
  eq(out(await b.page({ tab: "mine", type: "tv", list: "completed" })), { items: [], more: false, total: 0, error: "Connect Simkl to see your lists.", needs: "signin", note: null });
  assert.equal(simkl.connected(), false);
  eq([...storage.keys()].filter((k) => k.startsWith("dxbi.simkl.browse.old")), []);
  // a free account: the plan is read once, and the lists aren't asked for
  watch("free");
  connect("free", { user: { name: "lee", id: 9, type: "free" } });
  assert.equal(b.meta().account.custom, "premium");
  let m = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/users/settings", 200, { user: { name: "lee" }, account: { id: 9, type: "free" } });
  eq(out(await b.customLists("all")), { lists: [], error: "Simkl only shares custom lists with PRO and VIP accounts.", needs: "premium" });
  eq((await b.page({ tab: "custom" })).needs, "premium");
  eq(since(m), ["api.simkl.com/sync/activities", "api.simkl.com/users/settings"], "a free account: its plan read again once, no list asked for");
  // ...until Simkl says the account changed: now PRO, and the lists come
  clock.t += 16 * MIN;
  m = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps({ top: { settings: { all: "2026-01-15T13:00:00Z" } } }));
  answer("api.simkl.com/users/settings", 200, { user: { name: "lee" }, account: { id: 9, type: "pro" } });
  answer("api.simkl.com/lists/user/9?limit=500&page=1", 200, { pagination: { page: 1, limit: 500, total_items: 0, total_pages: 1 }, lists: [] });
  eq(await b.customLists("all"), { lists: [], error: null, needs: null });
  eq(since(m), ["api.simkl.com/sync/activities", "api.simkl.com/users/settings", "api.simkl.com/lists/user/9?limit=500&page=1"]);
  eq((await b.page({ tab: "custom" })).items, [], "no lists: an empty page, not an error");
  // an account Simkl turns away with a 200 that isn't a list
  watch("was");
  connect("was", { user: { name: "ray", id: 11, type: "vip" } });
  m = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/11?limit=500&page=1", 200, { error: "premium_only", message: "Custom list items are available to Simkl PRO and VIP members only.", item: { title: "Upgrade", poster: "https://simkl.in/poster_upgrade.webp" } });
  eq(out(await b.customLists("tv")), { lists: [], error: "Simkl only shares custom lists with PRO and VIP accounts.", needs: "premium" });
  eq((await b.page({ tab: "custom", list: "5" })).needs, "premium");
  assert.equal(b.meta().account.custom, "premium");
  eq(since(m), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/11?limit=500&page=1"], "Simkl said PRO or VIP only: not asked again while nothing changed");
  settled();
  pass("needs: signin when nobody is (or it's a kids profile), v2 for Simkl's older sign-in, premium for a free account");
}
{
  // the day's requests nearly gone: Simkl isn't asked, what is kept stands in
  watch("main");
  connect("main");
  const { simklBrowse: b, simkl } = load();
  answer("api.simkl.com/sync/activities", 200, stamps(), { headers: { "X-RateLimit-Remaining": 49, "X-RateLimit-Limit": 500 } });
  const n = calls.length;
  const low = out(await b.page({ tab: "mine", type: "tv" }));
  eq([low.items, low.error, low.needs], [[], "Simkl's requests for today are nearly used up. Your lists will load again tomorrow.", null]);
  eq(since(n), ["api.simkl.com/sync/activities"], "49 left: the list isn't asked for");
  eq((await b.customLists("all")).error, "Simkl's requests for today are nearly used up. Your lists will load again tomorrow.");
  assert.equal(calls.length, n + 1);
  // ...the next day (Simkl's turns over at midnight in New York) it is asked again
  clock.t += 24 * HOUR;
  answer("api.simkl.com/sync/activities", 200, stamps(), { headers: { "X-RateLimit-Remaining": 480, "X-RateLimit-Limit": 500 } });
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA] }, { headers: { "X-RateLimit-Remaining": 30, "X-RateLimit-Limit": 500 } });
  eq((await b.page({ tab: "mine", type: "tv" })).items.length, 1);
  clock.t += 16 * MIN;
  const kept = await b.page({ tab: "mine", type: "tv" });
  eq([kept.items.length, kept.error, kept.note], [1, "Simkl's requests for today are nearly used up. Your lists will load again tomorrow.", "Simkl's requests for today are nearly used up. Your lists will load again tomorrow. This is your list from 16 min ago."], "the list as kept, and why, in the note and (as the contract has it) in `error`");
  assert.equal(calls.length, n + 3);
  // Simkl out of reach with a list kept: the list, and a note; a daily limit used up says when it resets
  simkl.quota = null;
  answer("api.simkl.com/sync/activities", "down");
  const away = await b.page({ tab: "mine", type: "tv" });
  eq([away.note, away.error], ["Simkl isn't answering. This is your list from 16 min ago.", null]);
  answer("api.simkl.com/sync/activities", 429, { error: "user_limit_exceeded" }, { headers: { "Retry-After": 7200 } });
  const spent = await b.page({ tab: "mine", type: "tv" });
  assert.match(spent.note, /^Simkl's daily limit is used up \(resets in 2 h\)\. This is your list from/);
  eq([spent.items.length, spent.error], [1, "Simkl's daily limit is used up (resets in 2 h)"]);
  // ...and with nothing kept, a sentence (My Lists and the custom lists alike), never a throw
  watch("fresh");
  connect("fresh");
  answer("api.simkl.com/sync/activities", "down");
  eq(await b.page({ tab: "mine", type: "anime" }), { items: [], more: false, total: 0, error: "Simkl isn't answering right now. Try again in a while.", needs: null, note: null });
  answer("api.simkl.com/sync/activities", 200, null, { html: true });
  eq(await b.customLists("all"), { lists: [], error: "Simkl isn't answering right now. Try again in a while.", needs: null });
  answer("api.simkl.com/sync/activities", 503, { error: "internal" });
  assert.match((await b.page({ tab: "custom", list: "7" })).error, /isn't answering/);
  watch("main");
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/sync/all-items/shows/dropped", 500, { error: "internal" });
  eq(await b.page({ tab: "mine", type: "tv", list: "dropped" }), { items: [], more: false, total: 0, error: "Simkl isn't answering right now. Try again in a while.", needs: null, note: null });
  answer("api.simkl.com/sync/all-items/shows/dropped", 200, { error: "max_items" });
  assert.match((await b.page({ tab: "mine", type: "tv", list: "dropped" })).error, /isn't answering/, "an error in a 200 isn't an empty list");
  assert.equal(simkl.connected(), true);
  settled();
  pass("fewer than 50 requests left today: Simkl isn't asked, and says so; out of reach, the kept list stands in with a note");
}

// --- custom lists --------------------------------------------------------------------------------------------
const card = (id, name, kind, items, updated, over = {}) => ({ id, name, slug: "x", description: { short: null, full: null }, media_type: kind, type: "regular", privacy: "private", user: { id: 42, name: "sam" }, counts: { items, likes: 0, followers: 0 }, top_items: [{ id: 1482218, type: "tv", poster: "13/131718716258ef9e7d" }, { id: 2, type: "tv", poster: "13/139014550692f3112d" }], sort: ["position", "asc"], updated_at: updated, created_at: "2025-09-16T05:42:46Z", role: "owner", pinned: true, permissions: ["full"], ...over });
const SILO = { note: {}, title: "Silo", year: 2023, type: "tv", poster: "13/139014550692f3112d", fanart: "13/13680229cd7d82506b", runtime: 1536, ids: { simkl_id: 1648964, slug: "silo", imdb: "tt14688458", tmdb: "125988" }, rank: 1380, position: 1, user_position: 1, ratings: { simkl: { rating: 8.2, votes: 3920, drop_rate: "2.8%" }, imdb: { rating: 8.1, votes: 254740 } }, watched: 31248, status: "ongoing", release_date: "2023-05-05T05:00:00Z", genres: ["Drama"], total_episodes: 40, runtime_episode: 43, network: "Apple TV" };
const listed = (i) => ({ title: `Listed ${String(i).padStart(3, "0")}`, year: 2000 + (i % 20), type: "movie", poster: "10/10abc", runtime: 106, ids: { simkl_id: 70000 + i, imdb: `tt${3000000 + i}` }, rank: i, position: i, ratings: { simkl: { rating: 7, votes: 90 } }, status: "released", release_date: "2010-05-05T05:00:00Z" });
{
  storage.clear();
  watch("main");
  connect("main");
  let { simklBrowse: b } = load();
  let n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, { pagination: { page: 1, limit: 500, total_items: 3, total_pages: 1 }, sort: ["updated", "desc"], lists: [card(216322, "Weekend shows", "tv", 2, "2026-01-09T06:10:16Z"), card(216400, "Every film", "movies", 600, "2026-01-08T06:10:16Z", { top_items: [] }), card(216500, "Saved search", "anime", 88353, "2026-01-01T00:00:00Z", { type: "auto" })] });
  const all = out(await b.customLists("all"));
  isPlain(all, "custom lists");
  eq(all, { lists: [
    { id: "216322", name: "Weekend shows", count: 2, kind: "tv", posters: [poster("13/131718716258ef9e7d"), poster("13/139014550692f3112d")], updated: "2026-01-09T06:10:16Z" },
    { id: "216400", name: "Every film", count: 600, kind: "movies", posters: [], updated: "2026-01-08T06:10:16Z" },
    { id: "216500", name: "Saved search", count: 88353, kind: "anime", posters: [poster("13/131718716258ef9e7d"), poster("13/139014550692f3112d")], updated: "2026-01-01T00:00:00Z" },
  ], error: null, needs: null });
  eq((await b.customLists("movies")).lists.map((l) => l.id), ["216400"]);
  eq((await b.customLists()).lists.length, 3);
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/42?limit=500&page=1"], "the lists' cards come from Simkl's index alone, read once");
  // a list's titles; one of them is in the viewer's Watching
  n = calls.length;
  answer("api.simkl.com/lists/216322?limit=500&page=1", 200, { id: 216322, name: "Weekend shows", media_type: "tv", pagination: { page: 1, limit: 50, total_items: 2, total_pages: 1 }, items: [SILO, { title: "Futurama", year: 1999, type: "tv", poster: "18/18421459bbf0f06beb", ids: { simkl_id: 3407, slug: "futurama" }, rank: 30, position: 2, status: "ended", total_episodes: 165 }] });
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA] });
  await b.page({ tab: "mine", type: "tv" });
  const shows = out(await b.page({ tab: "custom", type: "tv", list: "216322" }));
  isPlain(shows, "a custom list's page");
  eq(shows.items, [
    { key: "simkl:1648964", simkl: 1648964, kind: "tv", type: "series", id: "tt14688458", name: "Silo", poster: poster("13/139014550692f3112d"), year: 2023, sub: "Airing · 40 eps", scores: [{ label: "Simkl", value: "8.2" }, { label: "IMDb", value: "8.1" }], rank: 1380, mine: null },
    { key: "simkl:3407", simkl: 3407, kind: "tv", type: "series", id: "", name: "Futurama", poster: poster("18/18421459bbf0f06beb"), year: 1999, sub: "Ended · 165 eps", scores: [], rank: 30, mine: { status: "watching", rating: null } },
  ]);
  eq([shows.more, shows.total, shows.error, shows.needs, shows.note], [false, 2, null, null, "Updated just now"]);
  eq((await b.page({ tab: "custom", list: "216322", sort: "az" })).items.map((x) => x.name), ["Futurama", "Silo"]);
  eq((await b.page({ tab: "custom", list: "216322", year: "2020s" })).items.map((x) => x.name), ["Silo"]);
  eq((await b.page({ tab: "custom", type: "tv", list: "nope" })).items.length, 2, "a list that isn't there: the type's first");
  eq(since(n), ["api.simkl.com/sync/all-items/shows/watching", "api.simkl.com/lists/216322?limit=500&page=1"], "a list's titles are read once");
  // a long list: its first page costs one request, a sort reads the rest
  n = calls.length;
  answer("api.simkl.com/lists/216400?limit=500&page=1", 200, { pagination: { page: 1, limit: 500, total_items: 600, total_pages: 2 }, items: Array.from({ length: 500 }, (_, i) => listed(i + 1)) });
  const films = out(await b.page({ tab: "custom", list: "216400" }));
  eq([films.items.length, films.more, films.total, films.items[0].name, films.items[0].type, films.items[0].kind, films.items[0].sub], [60, true, 600, "Listed 001", "movie", "movies", "1h 46m"]);
  eq((await b.page({ tab: "custom", list: "216400", page: 8 })).items.length, 60);
  eq(since(n), ["api.simkl.com/lists/216400?limit=500&page=1"], "the list's own order: as far as the page needs");
  answer("api.simkl.com/lists/216400?limit=500&page=2", 200, { pagination: { page: 2, limit: 500, total_items: 600, total_pages: 2 }, items: Array.from({ length: 100 }, (_, i) => listed(i + 501)) });
  const sorted = await b.page({ tab: "custom", list: "216400", sort: "newest", page: 10 });
  eq([sorted.items.length, sorted.more, sorted.total], [60, false, 600]);
  eq((await b.page({ tab: "custom", list: "216400", page: 10 })).items.at(-1).name, "Listed 600");
  eq(since(n), ["api.simkl.com/lists/216400?limit=500&page=1", "api.simkl.com/lists/216400?limit=500&page=2"]);
  // a restart, and a quarter of an hour: Simkl says one list changed; only that one is read again
  b = load().simklBrowse;
  n = calls.length;
  eq((await b.customLists("all")).lists.length, 3);
  eq((await b.page({ tab: "custom", list: "216322" })).items.length, 2);
  assert.equal(calls.length, n, "kept across a restart");
  clock.t += 16 * MIN;
  answer("api.simkl.com/sync/activities", 200, stamps({ custom: { all: "2026-01-15T14:00:00Z" } }));
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, { pagination: { page: 1, limit: 500, total_items: 2, total_pages: 1 }, lists: [card(216322, "Weekend shows", "tv", 1, "2026-01-15T14:00:00Z"), card(216400, "Every film", "movies", 600, "2026-01-08T06:10:16Z")] });
  answer("api.simkl.com/lists/216322?limit=500&page=1", 200, { pagination: { page: 1, limit: 500, total_items: 1, total_pages: 1 }, items: [SILO] });
  eq((await b.page({ tab: "custom", list: "216322" })).items.map((x) => x.name), ["Silo"]);
  eq((await b.page({ tab: "custom", list: "216400", sort: "az" })).total, 600);
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/42?limit=500&page=1", "api.simkl.com/lists/216322?limit=500&page=1"], "the index again, and only the list whose date moved");
  // a list Simkl no longer has, and Simkl out of reach with the list kept
  clock.t += 16 * MIN;
  answer("api.simkl.com/sync/activities", "down");
  const offline = await b.page({ tab: "custom", list: "216322" });
  eq([offline.items.length, offline.error], [1, null]);
  assert.match(offline.note, /^Simkl isn't answering\. This is the list from/);
  answer("api.simkl.com/sync/activities", 200, stamps({ custom: { all: "2026-01-15T15:00:00Z" } }));
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, { pagination: { total_pages: 1 }, lists: [card(300000, "Gone soon", "tv", 4, "2026-01-15T15:00:00Z")] });
  answer("api.simkl.com/lists/300000?limit=500&page=1", 404, { error: "url_failed", code: 404, message: "List not found" });
  eq(await b.page({ tab: "custom", list: "300000" }), { items: [], more: false, total: 0, error: "Simkl doesn't have that list any more.", needs: null, note: null });
  settled();
  pass("custom lists: cards from Simkl's index, a list's titles read as far as needed, and again only when its date moved");
}

// --- opening a title ---------------------------------------------------------------------------------------------
{
  storage.clear();
  watch("main");
  connect("main");
  let { simklBrowse: b, simkl } = load();
  let n = calls.length;
  // the item as an app kept it, with an id: opens as it is, whatever this page remembers
  eq(out(await b.open({ key: "simkl:1140156", simkl: 1140156, kind: "tv", type: "series", id: "tt7631058" })), { type: "series", id: "tt7631058" });
  eq(await b.open({ key: "simkl:2573730", simkl: 2573730, kind: "anime", type: "movie", id: "kitsu:49183", name: "x", poster: "", sub: "" }), { type: "movie", id: "kitsu:49183" });
  assert.equal(calls.length, n, "an item that has its id asks nothing");
  // without one: looked up at Simkl by the item alone, once, without the viewer's sign-in
  answer("api.simkl.com/tv/3357025", 200, { title: "Legion of the Shark", year: 2026, type: "show", ids: { simkl: 3357025, slug: "legion-of-the-shark", imdb: "tt39000001", tmdb: "321397" }, rank: 9000 });
  const bare = { key: "simkl:3357025", simkl: 3357025, kind: "tv", type: "series", id: "" };
  eq(out(await b.open(bare)), { type: "series", id: "tt39000001" });
  eq(since(n), ["api.simkl.com/tv/3357025"], "exactly one request for the title");
  eq([calls.at(-1).auth, calls.at(-1).key], [null, KEY], "with the key, without the sign-in");
  eq(await b.open(bare), { type: "series", id: "tt39000001" });
  b = load().simklBrowse;
  eq(await b.open(bare), { type: "series", id: "tt39000001" });
  assert.equal(calls.length, n + 1, "and what Simkl said is kept, a restart included");
  eq(await b.open("simkl:3357025"), { error: "Open the list again, then pick the title." }, "a key alone says nothing of a title this page never showed");
  // a film; an anime film by its Kitsu id with a Kitsu addon, by IMDb id without
  answer("api.simkl.com/movies/602", 200, { title: "Out Later", type: "movie", ids: { simkl: 602, imdb: "tt45152662" } });
  eq(await b.open({ key: "simkl:602", simkl: 602, kind: "movies", type: "movie", id: "" }), { type: "movie", id: "tt45152662" });
  answer("api.simkl.com/anime/831411", 200, { title: "Kimetsu no Yaiba", en_title: "Demon Slayer", type: "anime", anime_type: "movie", ids: { simkl: 831411, imdb: "tt9335498", mal: "38000", kitsu: "41370" } });
  eq(await b.open({ key: "simkl:831411", simkl: 831411, kind: "anime", type: "series", id: "" }), { type: "movie", id: "tt9335498" });
  metadataSource.addons = [KITSU_ADDON];
  eq(await b.open({ key: "simkl:831411", simkl: 831411, kind: "anime", type: "series", id: "" }), { type: "movie", id: "kitsu:41370" });
  // an anime Simkl knows by its MyAnimeList id alone: Kitsu is asked for its own id
  answer("api.simkl.com/anime/3012964", 200, { title: "x", type: "anime", anime_type: "tv", ids: { simkl: 3012964, mal: "63431" } });
  answer(/^kitsu\.app\/api\/edge\/mappings\?/, 200, { data: [{ relationships: { item: { data: { type: "anime", id: "51014" } } } }] });
  eq(await b.open({ key: "simkl:3012964", simkl: 3012964, kind: "anime", type: "series", id: "" }), { type: "series", id: "kitsu:51014" });
  metadataSource.addons = [];
  // a title Simkl doesn't know, or knows no id for: said, and remembered (a day) rather than asked again
  n = calls.length;
  answer("api.simkl.com/tv/999", 200, []);
  eq(out(await b.open({ key: "simkl:999", simkl: 999, kind: "tv", type: "series", id: "" })), { error: "This title can't be opened here yet." });
  eq(await b.open({ key: "simkl:999", simkl: 999, kind: "tv", type: "series", id: "" }), { error: "This title can't be opened here yet." });
  answer("api.simkl.com/movies/998", 200, { title: "No ids yet", type: "movie", ids: { simkl: 998, slug: "x", tmdb: "5" } });
  eq(await b.open({ key: "simkl:998", simkl: 998, kind: "movies", type: "movie", id: "" }), { error: "This title can't be opened here yet." });
  eq(since(n), ["api.simkl.com/tv/999", "api.simkl.com/movies/998"]);
  clock.t += 25 * HOUR;
  answer("api.simkl.com/tv/999", 200, { title: "Known now", type: "show", ids: { simkl: 999, imdb: "tt0000999" } });
  eq(await b.open({ key: "simkl:999", simkl: 999, kind: "tv", type: "series", id: "" }), { type: "series", id: "tt0000999" }, "a day on, Simkl is asked again");
  // Simkl refusing or out of reach: a sentence, nothing remembered, and the viewer stays signed in
  n = calls.length;
  answer("api.simkl.com/tv/997", 401, { error: "user_token_required" });
  eq(await b.open({ key: "simkl:997", simkl: 997, kind: "tv", type: "series", id: "" }), { error: "Simkl isn't answering right now. Try again in a while." });
  assert.equal(simkl.connected(), true, "a refusal for a title never signs the viewer out");
  answer("api.simkl.com/tv/997", "down");
  eq(await b.open({ key: "simkl:997", simkl: 997, kind: "tv", type: "series", id: "" }), { error: "Simkl isn't answering right now. Try again in a while." });
  answer("api.simkl.com/tv/997", 200, { title: "There", ids: { simkl: 997, imdb: "tt0000997" } });
  eq(await b.open({ key: "simkl:997", simkl: 997, kind: "tv", type: "series", id: "" }), { type: "series", id: "tt0000997" });
  assert.equal(calls.length, n + 3);
  // by its key alone while the page that showed it is remembered. Simkl's public lists leave out a
  // title no id of which opens; the viewer's own custom list keeps it, to be looked up when chosen.
  answer("data.simkl.in/discover/trending/tv/today_500.json", 200, [TV[0], { title: "Legion of the Shark", ids: { simkl_id: 3357025, slug: "x", imdb: null } }, { title: "Never Seen", ids: { simkl_id: 996 } }]);
  eq((await b.page({ refresh: true })).items.map((x) => x.id), ["tt7631058"]);
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, { pagination: { total_pages: 1 }, lists: [card(216322, "Weekend shows", "tv", 3, "2026-01-09T06:10:16Z")] });
  answer("api.simkl.com/lists/216322?limit=500&page=1", 200, { pagination: { total_items: 3, total_pages: 1 }, items: [{ ...TV[0], type: "tv" }, { title: "Legion of the Shark", type: "tv", ids: { simkl_id: 3357025, slug: "x", imdb: null } }, { title: "Never Seen", type: "tv", ids: { simkl_id: 996 } }] });
  const shown = await b.page({ tab: "custom", list: "216322" });
  eq(shown.items.map((x) => x.id), ["tt7631058", "", ""]);
  n = calls.length;
  eq(await b.open("simkl:1140156"), { type: "series", id: "tt7631058" });
  eq(await b.open("simkl:3357025"), { type: "series", id: "tt39000001" }, "what Simkl said before still stands");
  eq(await b.open(plain(shown.items[0])), { type: "series", id: "tt7631058" });
  assert.equal(calls.length, n);
  answer("api.simkl.com/tv/996", 200, { title: "Never Seen", ids: { simkl: 996, imdb: "tt0000996" } });
  eq(await b.open("simkl:996"), { type: "series", id: "tt0000996" });
  // (an item of another kind than the one remembered under its key is looked up as what it says it is)
  answer("api.simkl.com/movies/1140156", 200, { title: "A film of that number", ids: { simkl: 1140156, imdb: "tt0000001" } });
  eq(await b.open({ key: "simkl:1140156", simkl: 1140156, kind: "movies", type: "movie", id: "" }), { type: "movie", id: "tt0000001" });
  // (a custom list's titles are the viewer's: forgotten with their lists)
  b.reset();
  eq(await b.open("simkl:996"), { error: "Open the list again, then pick the title." });
  // what isn't an item: an error, never a throw; and an id is never taken on trust if it isn't one
  for (const odd of [undefined, null, 7, "", "simkl:", "tt123", {}, [], { key: "simkl:5" }, { simkl: "x", kind: "tv" }, { simkl: 5, kind: "books" }]) eq(await b.open(odd), { error: "Open the list again, then pick the title." });
  answer("api.simkl.com/tv/995", 200, { title: "Real", ids: { simkl: 995, imdb: "tt0000995" } });
  eq(await b.open({ key: "simkl:995", simkl: 995, kind: "tv", type: "series", id: "tt1/../../x" }), { type: "series", id: "tt0000995" });
  // nobody signed in and no key: a title without an id can't be looked up, and Simkl isn't asked
  watch("nobody");
  n = calls.length;
  eq(await b.open({ key: "simkl:994", simkl: 994, kind: "tv", type: "series", id: "" }), { error: "This title can't be opened here yet." });
  eq(await b.open({ key: "simkl:994", simkl: 994, kind: "tv", type: "series", id: "tt0000994" }), { type: "series", id: "tt0000994" });
  assert.equal(calls.length, n);
  watch("main");
  settled();
  pass("open: an item with its id opens as it is; without one, a single lookup by the item alone, kept; a bare key only while remembered");
}

// --- signing in from an app's own screen ---------------------------------------------------------------------------
{
  watch("nine");
  const { simklBrowse: b, simkl } = load();
  const KEY9 = "nineninenineninenineninenineninenine";
  SECRETS.push(KEY9);
  eq(b.connecting(), { state: "idle", code: "", url: "", error: null });
  eq(out(await b.connect("")), { error: "Paste your Simkl client ID first." });
  eq(b.connecting().state, "idle");
  eq(out(await b.connect("short")), { error: "That doesn't look like a Simkl client ID" });
  eq(b.connecting(), { state: "failed", code: "", url: "", error: "That doesn't look like a Simkl client ID" });
  assert.equal(b.meta().account.hasClientId, false, "what isn't a key isn't kept as one");
  eq(b.cancelConnect(), { ok: true });
  eq(b.connecting().state, "idle");
  // the code comes back at once; the waiting goes on by itself
  let n = calls.length;
  answer("api.simkl.com/oauth2/device", 200, { device_code: "DEV", user_code: "ABCD-EFGH", verification_uri_complete: "https://simkl.com/pin?user_code=ABCD-EFGH", expires_in: 900, interval: 5 }, { method: "POST" });
  answer("api.simkl.com/oauth2/token", 400, { error: "authorization_pending" }, { method: "POST" });
  answer("api.simkl.com/oauth2/token", 200, { access_token: "AT-nine", refresh_token: "RT-nine", expires_in: 604800, scope: "media:read media:write" }, { method: "POST" });
  answer("api.simkl.com/users/settings", 200, { user: { name: "noa" }, account: { id: 99, type: "pro" } });
  eq(out(await b.connect(` ${KEY9} `)), { code: "ABCD-EFGH", url: "https://simkl.com/pin?user_code=ABCD-EFGH" });
  eq(out(b.connecting()), { state: "waiting", code: "ABCD-EFGH", url: "https://simkl.com/pin?user_code=ABCD-EFGH", error: null });
  eq(b.meta().account, { connected: false, name: "", plan: "", custom: "signin", hasClientId: true }, "the key is kept while Simkl waits for the code");
  eq(await b.connect(""), { code: "ABCD-EFGH", url: "https://simkl.com/pin?user_code=ABCD-EFGH" }, "asked again while waiting: the same code, no second sign-in");
  await flush();
  eq(b.connecting(), { state: "connected", code: "", url: "", error: null });
  eq(out(b.meta().account), { connected: true, name: "noa", plan: "pro", custom: "ok", hasClientId: true });
  eq(since(n), ["api.simkl.com/oauth2/device", "api.simkl.com/oauth2/token", "api.simkl.com/oauth2/token", "api.simkl.com/users/settings"]);
  assert.equal(synced > 0, true, "Home hears of it");
  // disconnecting: the sign-in goes, the key stays, and the state is idle again
  eq(out(await b.disconnect()), { ok: true });
  assert.equal(simkl.connected(), false);
  eq(b.meta().account, { connected: false, name: "", plan: "", custom: "signin", hasClientId: true });
  eq(b.connecting(), { state: "idle", code: "", url: "", error: null });
  // the saved key again, and giving up while Simkl waits
  n = calls.length;
  answer("api.simkl.com/oauth2/device", 200, { device_code: "DEV2", user_code: "WXYZ-1234", verification_uri: "https://evil.example/pin", expires_in: 900, interval: 5 }, { method: "POST" });
  answer("api.simkl.com/oauth2/token", 400, { error: "authorization_pending" }, { method: "POST", keep: true });
  eq(await b.connect(""), { code: "WXYZ-1234", url: "https://simkl.com/pin" }, "the saved key; and only Simkl's own site is ever opened");
  eq(calls[n].key, null);
  eq(b.connecting().state, "waiting");
  eq(b.cancelConnect(), { ok: true });
  eq(b.connecting(), { state: "idle", code: "", url: "", error: null });
  await flush();
  eq(b.connecting().state, "idle");
  assert.equal(simkl.connected(), false);
  assert.equal(simkl.pending, null);
  script.length = 0;
  // Simkl turning the key away, and the network failing before any code: failed, with the reason
  answer("api.simkl.com/oauth2/device", 401, { error: "invalid_client", error_description: "Unknown or missing client_id" }, { method: "POST" });
  answer("api.simkl.com/oauth/pin", 412, { error: "client_id_failed", code: 412, message: "Your client_id is wrong. Try another one" });
  eq(await b.connect(""), { error: "Unknown or missing client_id" });
  eq(b.connecting(), { state: "failed", code: "", url: "", error: "Unknown or missing client_id" });
  answer("api.simkl.com/oauth2/device", "down", null, { method: "POST" });
  eq((await b.connect("")).error, "Failed to fetch");
  eq(b.connecting().state, "failed");
  eq(await b.disconnect(), { ok: true });
  eq(b.connecting().state, "idle");
  settled();
  pass("connect: the code at once, then waiting, connected or failed; cancel and disconnect; the key kept, never handed out");
}

// --- Simkl's public lists show only what can open here, the count and "more" counted after that -----------------------
{
  cached.clear();
  // (130 titles; ten of them known by no id that opens anything here, as a TMDB id alone)
  const GAPS = TV_130.map((e, i) => (i % 13 === 4 ? { ...e, ids: { simkl_id: e.ids.simkl_id, slug: "x", tmdb: "1" } } : e));
  const opens = GAPS.filter((_, i) => i % 13 !== 4).map((e) => e.title);
  assert.equal(opens.length, 120);
  let b = load().simklBrowse;
  answer("data.simkl.in/discover/trending/tv/week_500.json", 200, GAPS);
  const one = out(await b.page({ list: "week" }));
  eq([one.items.length, one.more, one.total], [60, true, 120]);
  assert.equal(one.items.every((x) => /^tt\d+$/.test(x.id)), true, "every poster opens");
  const two = await b.page({ list: "week", page: 2 });
  eq([two.items.length, two.more, two.total], [60, false, 120], "the last page says there is no more");
  eq([...one.items, ...two.items].map((x) => x.name), opens, "nothing skipped, nothing twice");
  eq((await b.page({ list: "week", page: 3 })).items, []);
  eq((await b.page({ list: "week", sort: "az" })).total, 120, "a sort counts what is shown too");
  eq(await b.open(`simkl:${GAPS[4].ids.simkl_id}`), { error: "Open the list again, then pick the title." }, "and what isn't shown isn't remembered either");
  // after a restart, from the two pages storage kept (nine of them left out): Simkl's count less those…
  b = load().simklBrowse;
  const kept = await b.page({ list: "week" });
  eq([kept.items.length, kept.more, kept.total], [60, true, 121]);
  eq(kept.items.map((x) => x.name), opens.slice(0, 60));
  // …and a second page needs more than storage kept of what opens: the file, and no title skipped
  answer("data.simkl.in/discover/trending/tv/week_500.json", 200, GAPS);
  const next = await b.page({ list: "week", page: 2 });
  eq([next.items.length, next.more, next.total], [60, false, 120]);
  eq(next.items.map((x) => x.name), opens.slice(60));
  settled();
  pass("public lists leave out what no id opens before they are paged: the count and \"more\" stay right, a restart included");
}
{
  // anime: by IMDb id; with a Kitsu addon also by Kitsu id, or by a MyAnimeList id Kitsu has a match for
  cached.clear();
  kitsuAsks.length = 0;
  const b = load().simklBrowse;
  const at = (days) => new Date(clock.t + days * 24 * HOUR).toISOString().replace(".000Z", "Z");
  const record = (id, name, ids) => ({ title: name, ids: { simkl_id: id, ...ids }, status: "ongoing", anime_type: "tv" });
  answer("data.simkl.in/calendar/v2/anime.json", 200, {
    calendar: [701, 702, 703, 704, 705].map((id, n) => ({ simkl_id: id, date: at(n + 1), episode: { episode: 3 } })),
    metadata: {
      701: record(701, "By IMDb", { imdb: "tt0000701", mal: "70100" }),
      702: record(702, "By Kitsu", { kitsu: "7020" }),
      703: record(703, "By a MAL id Kitsu knows", { mal: "70300" }),
      704: record(704, "By a MAL id Kitsu doesn't know", { mal: "70400" }),
      705: record(705, "By nothing that opens", { tmdb: "1" }),
    },
  });
  const ids = async () => (await b.page({ type: "anime", list: "airing" })).items.map((x) => [x.name, x.id]);
  metadataSource.addons = [];
  eq(await ids(), [["By IMDb", "tt0000701"]], "no Kitsu addon: by IMDb id alone");
  eq((await b.page({ type: "anime", list: "airing" })).total, 1);
  metadataSource.addons = [KITSU_ADDON];
  // (Kitsu out of reach: a MyAnimeList id not yet matched may still open, when chosen)
  kitsu.down = true;
  eq(await ids(), [["By IMDb", "tt0000701"], ["By Kitsu", "kitsu:7020"], ["By a MAL id Kitsu knows", ""], ["By a MAL id Kitsu doesn't know", ""]]);
  kitsu.down = false;
  const shown = await b.page({ type: "anime", list: "airing" });
  eq(shown.items.map((x) => [x.name, x.id]), [["By IMDb", "tt0000701"], ["By Kitsu", "kitsu:7020"], ["By a MAL id Kitsu knows", "kitsu:7030"]], "one Kitsu has no match for is left out");
  eq([shown.total, shown.more], [3, false]);
  eq(kitsuAsks, [["70300", "70400"], ["70100"]], "the list's MyAnimeList ids asked about together, once, then the page's");
  await b.page({ type: "anime", list: "airing" });
  assert.equal(kitsuAsks.length, 2, "and remembered");
  metadataSource.addons = [];
  settled();
  pass("anime open by Kitsu id where a Kitsu addon is, a MyAnimeList id Kitsu matches included; one it can't is left out");
}
{
  // Home's rows and the Simkl page take turns: two of the viewer's requests are never on their way at once
  storage.clear();
  watch("main");
  connect("main");
  const { simklBrowse: b, simklRows } = load();
  answer("api.simkl.com/sync/activities", 200, stamps(), { slow: 30 });
  answer("api.simkl.com/sync/activities", 200, stamps(), { slow: 30 });
  answer("api.simkl.com/sync/all-items/shows/watching", 200, { shows: [FUTURAMA] }, { slow: 30 });
  flying.most = 0;
  const [, mine] = await Promise.all([simklRows.refresh(), b.page({ tab: "mine", type: "tv" })]);
  eq(mine.items.map((x) => x.name), ["Futurama"]);
  assert.equal(flying.most, 1, "one request at a time, Home's and the page's alike");
  // (one that fails doesn't hold up the next)
  answer("api.simkl.com/sync/activities", 503, { error: "internal" }, { slow: 10 });
  answer("api.simkl.com/sync/activities", 200, stamps(), { slow: 10 });
  const [failed, again] = await Promise.allSettled([simklRows.refresh(), b.page({ tab: "mine", type: "tv", refresh: true })]);
  eq([failed.status, again.status, again.value.items.length, flying.most], ["rejected", "fulfilled", 1, 1]);
  settled();
  pass("the viewer's requests go one at a time, whoever asks: Home's Simkl rows and the Simkl page");
}
{
  // custom lists: a copy older than the index says stands a quarter of an hour at most; a refresh reads afresh
  storage.clear();
  watch("main");
  connect("main");
  const b = load().simklBrowse;
  let n = calls.length;
  const index = (...more) => ({ pagination: { total_pages: 1 }, lists: [card(216600, "Fresh picks", "tv", 2, "2026-01-12T10:00:00Z"), ...more] });
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, index());
  // (Simkl hands out a copy of the list from before its last change: its own date is older than the index's)
  answer("api.simkl.com/lists/216600?limit=500&page=1", 200, { updated_at: "2026-01-11T10:00:00Z", pagination: { total_items: 1, total_pages: 1 }, items: [SILO] });
  const names = async (q = {}) => (await b.page({ tab: "custom", list: "216600", ...q })).items.map((x) => x.name);
  eq(await names(), ["Silo"]);
  clock.t += 5 * MIN;
  eq(await names({ sort: "az" }), ["Silo"], "paging through it meanwhile: the copy stands");
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/42?limit=500&page=1", "api.simkl.com/lists/216600?limit=500&page=1"]);
  // a quarter of an hour on, it is read again, though the index hasn't moved: now Simkl has the change
  clock.t += 11 * MIN;
  n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/216600?limit=500&page=1", 200, { updated_at: "2026-01-12T10:00:00Z", pagination: { total_items: 2, total_pages: 1 }, items: [SILO, { title: "Futurama", type: "tv", ids: { simkl_id: 3407, imdb: "tt0149460" } }] });
  eq(await names(), ["Silo", "Futurama"]);
  // …and, as new as the index says, it stands until the index moves
  clock.t += 16 * MIN;
  answer("api.simkl.com/sync/activities", 200, stamps());
  eq(await names(), ["Silo", "Futurama"]);
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/216600?limit=500&page=1", "api.simkl.com/sync/activities"]);
  // the viewer's own refresh reads the index and the list again, whatever the dates say
  n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, index());
  answer("api.simkl.com/lists/216600?limit=500&page=1", 200, { updated_at: "2026-01-12T10:00:00Z", pagination: { total_items: 1, total_pages: 1 }, items: [SILO] });
  eq(await names({ refresh: true }), ["Silo"]);
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/42?limit=500&page=1", "api.simkl.com/lists/216600?limit=500&page=1"]);
  // Custom Lists' own refresh: a list made a minute ago is there, though the activities haven't moved
  n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/lists/user/42?limit=500&page=1", 200, index(card(216700, "Made a minute ago", "movies", 0, "2026-01-16T10:00:00Z")));
  eq((await b.customLists("all", true)).lists.map((l) => l.name), ["Fresh picks", "Made a minute ago"]);
  eq((await b.customLists("all")).lists.length, 2, "without a refresh: as kept, nothing asked");
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/lists/user/42?limit=500&page=1"]);
  settled();
  pass("custom lists: a copy older than Simkl's index stands a quarter of an hour at most, and a refresh reads the index and the list afresh");
}
{
  // a free account's plan that couldn't be read is asked for again next time (it may be PRO by now)
  storage.clear();
  watch("upgraded");
  connect("upgraded", { user: { name: "lee", id: 9, type: "free" } });
  const b = load().simklBrowse;
  const n = calls.length;
  answer("api.simkl.com/sync/activities", 200, stamps());
  answer("api.simkl.com/users/settings", 503, { error: "internal" });
  eq(await b.customLists("all"), { lists: [], error: "Simkl only shares custom lists with PRO and VIP accounts.", needs: "premium" }, "the plan couldn't be read: free, as last known");
  answer("api.simkl.com/users/settings", 200, { user: { name: "lee" }, account: { id: 9, type: "pro" } });
  answer("api.simkl.com/lists/user/9?limit=500&page=1", 200, { pagination: { total_pages: 1 }, lists: [] });
  eq(await b.customLists("all"), { lists: [], error: null, needs: null });
  eq(since(n), ["api.simkl.com/sync/activities", "api.simkl.com/users/settings", "api.simkl.com/users/settings", "api.simkl.com/lists/user/9?limit=500&page=1"]);
  watch("main");
  settled();
  pass("a plan Simkl didn't answer for is read again the next time, not taken as read");
}

// --- nothing of the viewer's sign-in leaves, in an answer or in the log ----------------------------------------------
{
  const said = JSON.stringify(handed);
  for (const secret of SECRETS) assert.equal(said.includes(secret), false, "no key and no sign-in in anything handed out");
  const logged = logs.join("\n");
  for (const secret of [...SECRETS, "Futurama", "Charmed", "Silo", "Whalefall", "Weekend shows", "216322", "/lists/user"]) assert.equal(logged.includes(secret), false, `not in the log: ${secret.slice(0, 4)}…`);
  for (const c of calls.filter((x) => x.host === "data.simkl.in")) {
    eq(c.headers, [], "the data site gets the address and nothing else");
    assert.equal(c.auth, null);
  }
  assert.equal(calls.filter((x) => x.host === "data.simkl.in").length > 20, true);
  for (const c of calls.filter((x) => x.host === "api.simkl.com" && /^api\.simkl\.com\/(tv|movies|anime)\/\d+$/.test(x.path))) assert.equal(c.auth, null, "a title's own page is asked for without the sign-in");
  for (const c of calls) assert.equal(["data.simkl.in", "api.simkl.com", "kitsu.app"].includes(c.host), true, `only Simkl (and Kitsu for an id) is asked: ${c.host}`);
  pass("no key or sign-in in any answer, no title or key in the log, and the data site never sees a header");
}
console.log("ALL PASS");
