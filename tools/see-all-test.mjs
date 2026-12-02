// node tools/see-all-test.mjs: a row's See All, opened by dx.bi the same way for every row and every
// press (seeAll), and the Library and Continue Watching pages it leads to, drawn by dx.bi when Stremio
// is signed out (libraryLocal). The two parts are cut out of the plugin and run against a pretend page.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vm from "node:vm";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
// (a Windows checkout can have CRLF line ends: the markers are looked for, and the code is run, with LF)
const source = readFileSync(join(root, "dxbi.plugin.js"), "utf8").replace(/\r\n/g, "\n");
const cut = (marker) => {
  const start = source.indexOf(marker);
  assert.ok(start > 0, `found in the plugin: ${marker.trim()}`);
  assert.equal(source.indexOf(marker, start + 1), -1, `written once in the plugin: ${marker.trim()}`);
  const end = source.indexOf("\n  };\n", start);
  assert.ok(end > start, `the end of ${marker.trim()}`);
  return source.slice(start, end + 5);
};
const code = `${cut("  const seeAll = {")}\n${cut("  const libraryLocal = {")}\n({ seeAll, libraryLocal })`;

// The pieces of the plugin they're tied into are still there
for (const [text, what] of [
  ["      if (seeAll.key(e)) return;\n      this.afterPick(e);", "keyNav.key hands OK on a See All over first"],
  ['    document.addEventListener("click", seeAll.onClick, true);', "the click listener, added as dx.bi starts"],
  ['      document.removeEventListener("click", seeAll.onClick, true);', "…and taken away when it stops"],
  ['    step("libraryLocal", () => libraryLocal.ensure(), offPlayer),', "a step of the main loop"],
  ["        this.signedIn = !!(ctx.profile.auth && ctx.profile.auth.key);", "metadataSource learns whether Stremio is signed in"],
  ["      libraryLocal.remove();", "taken away when dx.bi stops"],
]) assert.ok(source.includes(text), what);

// --- a pretend page ------------------------------------------------------------------------------
class Element {
  constructor(tag, { cls = "", href = null, parent = null } = {}) {
    Object.assign(this, { tag, cls, parent, dataset: {}, attrs: {}, clicks: 0 });
    if (href !== null) this.attrs.href = href;
  }
  getAttribute(k) { return k in this.attrs ? this.attrs[k] : null; }
  // (only the class-name pieces the parts look for)
  matches(sel) {
    return [...sel.matchAll(/\[class\*="([^"]+)"\]/g)].some((m) => this.cls.includes(m[1]));
  }
  closest(sel) {
    for (let n = this; n; n = n.parent) if (n.matches(sel)) return n;
    return null;
  }
  querySelector(sel) { return sel.includes("title-container") ? { textContent: ` ${this.name || ""} ` } : null; }
  click() { this.clicks++; }
}
const logs = [];
const went = [];
let closed = 0;
const world = {
  Element,
  remember: (list, text) => list.push(text),
  recent: { logs },
  preview: { close: () => { closed++; } },
  navigate: (to) => went.push(to),
  // (a Home or Search row: what isCarouselRow says of its row)
  isCarouselRow: (row) => !!row.carousel,
  IN_TV: true,
  performance: { now: () => 1000 },
};
vm.createContext(world);
const { seeAll, libraryLocal } = vm.runInContext(code, world);

// A Home row with a See All, and its label inside it
const row = (name, href, { carousel = true } = {}) => {
  const r = new Element("div", { cls: "meta-row-container-x1 board-row-y2" });
  r.carousel = carousel;
  r.name = name;
  const link = new Element("a", { cls: "see-all-container-a1 button-container-b2", href, parent: r });
  const label = new Element("div", { cls: "label-c3", parent: link });
  return { r, link, label };
};
const event = (target, extra = {}) => {
  const e = { key: "Enter", target, button: 0, repeat: false, defaultPrevented: false, ctrlKey: false, metaKey: false, altKey: false, shiftKey: false, prevented: 0, stopped: 0, ...extra };
  e.preventDefault = () => { e.prevented++; };
  e.stopImmediatePropagation = () => { e.stopped++; };
  e.stopPropagation = () => { e.stopped++; };
  return e;
};
const reset = () => { logs.length = 0; went.length = 0; closed = 0; };

// --- seeAll.of: which press is on a row's See All ----------------------------------------------------
{
  const cw = row("Continue watching", "#/continuewatching");
  // (made in the plugin's own world: compared part by part)
  const is = (hit, what) => assert.ok(hit && hit.link === cw.link && hit.row === cw.r, what);
  is(seeAll.of(cw.link), "the link itself");
  is(seeAll.of(cw.label), "its label (a click lands on the words or the arrow)");
  assert.equal(seeAll.of(cw.r), null, "the row, not its See All");
  assert.equal(seeAll.of(null), null, "nothing");
  assert.equal(seeAll.of({ closest: () => cw.link }), null, "not an element (a text node, the window)");
  const detail = row("More like this", "#/discover/x", { carousel: false });
  assert.equal(seeAll.of(detail.link), null, "a row that isn't Home's or Search's is left to Stremio");
}

// --- seeAll.target: where each row's See All leads ----------------------------------------------------
{
  const t = (href) => seeAll.target(row("Row", href).link);
  const popular = "#/discover/https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json/movie/top";
  assert.equal(t(popular), popular.slice(1), "a catalog: its Discover page");
  assert.equal(t("#/continuewatching"), "/continuewatching", "Continue watching");
  assert.equal(t("#/library"), "/library", "My List");
  assert.equal(t("#/"), null, "Home itself: no page to open");
  assert.equal(t("https://example.com/"), null, "a link out of Stremio");
  assert.equal(t(null), null, "no address");
  // Home's Simkl rows: simklPage.seeAll gave the link a handler of its own (data-dxk), which opens the
  // Simkl page. dx.bi doesn't open #/library over it.
  const simkl = row("Simkl · Watching", "#/library");
  simkl.link.dataset.dxk = "1";
  assert.equal(seeAll.target(simkl.link), null, "a Simkl row's See All is left to its own handler");
}

// --- OK or Enter on it ----------------------------------------------------------------------------------
{
  reset();
  const mine = row("My List", "#/library");
  const e = event(mine.link);
  assert.equal(seeAll.key(e), true, "dealt with");
  assert.deepEqual(went, ["/library"], "opened, once");
  assert.ok(e.prevented && e.stopped, "the press goes no further (Stremio's handler, the browser's link rule)");
  assert.equal(closed, 1, "the hover card closes");
  assert.deepEqual(logs, ["see all: My List → library"], "one line in the log: the row and the kind of page");

  reset();
  const held = event(mine.link, { repeat: true });
  assert.equal(seeAll.key(held), true, "a held OK's repeats are dealt with…");
  assert.deepEqual(went, [], "…and open nothing more");
  assert.ok(held.prevented);

  for (const extra of [{ key: "ArrowRight" }, { key: " " }, { ctrlKey: true }, { shiftKey: true }, { altKey: true }, { metaKey: true }]) {
    const other = event(mine.link, extra);
    assert.equal(seeAll.key(other), false, `left alone: ${JSON.stringify(extra)}`);
    assert.equal(other.prevented, 0);
  }
  const card = new Element("a", { cls: "meta-item-link-q", href: "#/detail/movie/tt1/tt1", parent: mine.r });
  assert.equal(seeAll.key(event(card)), false, "OK on a title is left alone");
  assert.deepEqual(went, []);

  reset();
  const cat = row("Popular - Movie", "#/discover/https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json/movie/top?genre=Action");
  seeAll.key(event(cat.label));
  assert.deepEqual(went, ["/discover/https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json/movie/top?genre=Action"]);
  assert.deepEqual(logs, ["see all: Popular - Movie → discover"], "a catalog's address isn't written into the log");

  // A Simkl row: pressed as a click presses it, so its own handler opens the Simkl page, once
  reset();
  const simkl = row("Simkl · Plan to Watch", "#/library");
  simkl.link.dataset.dxk = "1";
  const s = event(simkl.link);
  assert.equal(seeAll.key(s), true);
  assert.ok(s.prevented, "the browser's own link rule doesn't follow #/library as well");
  assert.equal(simkl.link.clicks, 1, "clicked once, for its own handler");
  assert.deepEqual(went, [], "dx.bi opens nothing itself");
}

// --- a click or a tap ------------------------------------------------------------------------------------
{
  reset();
  const cw = row("Continue watching", "#/continuewatching");
  const e = event(cw.label);
  seeAll.onClick(e);
  assert.deepEqual(went, ["/continuewatching"], "a click opens it");
  assert.ok(e.prevented && e.stopped, "Stremio's own handler doesn't open it a second time");
  reset();
  for (const extra of [{ button: 1 }, { ctrlKey: true }, { defaultPrevented: true }]) {
    const other = event(cw.link, extra);
    seeAll.onClick(other);
    assert.equal(other.prevented, 0, `left alone: ${JSON.stringify(extra)}`);
  }
  assert.deepEqual(went, []);
  reset();
  const simkl = row("Simkl · Watching", "#/library");
  simkl.link.dataset.dxk = "1";
  const s = event(simkl.link);
  seeAll.onClick(s);
  assert.equal(s.prevented + s.stopped, 0, "a Simkl row's click goes on to its own handler");
  assert.deepEqual(went, []);
  assert.deepEqual(logs, ["see all: Simkl · Watching → the Simkl page"], "and is written in the log");
}

// --- libraryLocal: which of Stremio's models a page is drawn from -----------------------------------
assert.equal(libraryLocal.modelOf("library"), "library");
assert.equal(libraryLocal.modelOf("continuewatching"), "continue_watching");
for (const route of ["board", "discover", "detail", "search", "player", "settings", "calendar"]) assert.equal(libraryLocal.modelOf(route), null, `nothing on ${route}`);

// …and what it reads, page by page, signed in or out
{
  let route = "library";
  let loaded = false;
  let synced = 0;
  const asked = [];
  const drawn = [];
  const wall = new Element("div", { cls: "placeholder-zz" });
  wall.isConnected = true;
  const page = { querySelector: (sel) => (sel.includes("placeholder-") ? wall : null) };
  const catalog = [{ _id: "tt1", name: "One", type: "movie", poster: "p1" }, { _id: "tt2", name: "Two", type: "series", poster: null }, { _id: "tt9", name: "Someone else's", type: "movie" }, { _id: "", name: "broken" }, null];
  Object.assign(world, {
    currentRoute: () => route,
    location: { hash: "#/library?sort=lastwatched" },
    metadataSource: { signedIn: false, refresh() {} },
    document: { querySelectorAll: (sel) => (sel.includes("library-container") ? [page] : []), activeElement: null },
    // (selected: the page has asked Stremio for its list; null until then)
    core: () => ({ getState: (model) => { asked.push(model); return Promise.resolve(loaded ? { selected: { request: { sort: "lastwatched" } }, catalog, selectable: { nextPage: model === "library" } } : { selected: null, catalog: [] }); } }),
    scheduleSync: () => { synced++; },
    setTimeout: (fn) => { fn(); return 1; },
    myList: { looks: () => ({ card: "c" }) },
    viewerLibrary: { mine: (id) => id !== "tt9" },
    loop: { quietly: (fn) => fn() },
  });
  libraryLocal.draw = (w, model, list, more) => drawn.push({ model, ids: [...list].map((i) => i._id), more });
  const settle = () => new Promise((r) => setTimeout(r, 0));

  // Read before Stremio has loaded the page's list: nothing is drawn (not "Nothing here yet"), and it's
  // looked at again in a moment
  libraryLocal.ensure();
  await settle();
  assert.deepEqual(asked, ["library"], "Library: its own model");
  assert.deepEqual(drawn, [], "nothing drawn from a list Stremio hasn't loaded yet");
  assert.equal(synced, 1, "looked at again in a moment");

  asked.length = 0;
  loaded = true;
  libraryLocal.ensure();
  await settle();
  assert.deepEqual(asked, ["library"]);
  assert.deepEqual(drawn, [{ model: "library", ids: ["tt1", "tt2"], more: true }], "this viewer's titles, drawn in the notice's place, and whether Stremio has more");

  asked.length = 0;
  drawn.length = 0;
  route = "continuewatching";
  world.location.hash = "#/continuewatching?sort=lastwatched";
  libraryLocal.ensure();
  await settle();
  assert.deepEqual(asked, ["continue_watching"], "Continue Watching: its own model");
  assert.deepEqual(drawn, [{ model: "continue_watching", ids: ["tt1", "tt2"], more: false }]);

  asked.length = 0;
  for (const r of ["board", "discover", "detail"]) {
    route = r;
    libraryLocal.ensure();
  }
  assert.deepEqual(asked, [], "nothing read on other pages");

  route = "library";
  world.location.hash = "#/library";
  world.metadataSource.signedIn = true;
  libraryLocal.ensure();
  world.metadataSource.signedIn = null;
  libraryLocal.ensure();
  await settle();
  assert.deepEqual(asked, [], "signed in (or not known yet): Stremio draws the page, nothing is read");
}

console.log("see-all-test: ok");
