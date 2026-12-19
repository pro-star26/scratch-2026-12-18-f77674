// The `check` rule's page check (check-core.js): how a reply is read, what is remembered, what a page sends.
// 2.82.0: `check "movies"` and `check "redlib instances"` let matching sites through (see check-core.js).
var self = this, window = this, globalThis = this;
var d = arguments[0];
["check-core.js"].forEach(function (f) { load(d + "/" + f); });
var C = FFSCheck, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }
var L = ["movies", "redlib instances"];
var cat = function (t) { return C.parseVerdict(t, L).cat; };
var clear = function (t) { return C.parseVerdict(t, L).clear; };

// replies that name the category loosely still block
eq("exact", cat("movies"), "movies");
eq("capitals and a full stop", cat("Movies."), "movies");
eq("singular", cat("Movie"), "movies");
eq("redlib singular", cat("Redlib instance"), "redlib instances");
eq("redlib alone", cat("Redlib"), "redlib instances");
eq("in a sentence", cat("This is a Redlib instance (a Reddit front-end)."), "redlib instances");
eq("markdown", cat("**movies**\nReason: a film review"), "movies");
eq("reason kept", C.parseVerdict("movie\nReason: a page about a new film.", L).why, "A page about a new film");
eq("yes alone blocks", cat("yes"), true);
eq("true alone blocks", cat("true"), true);
// replies that say no
eq("none", cat("none"), false);
eq("None.", cat("None."), false);
eq("no", cat("No"), false);
eq("false", cat("false"), false);
eq("none is clear", clear("none"), true);
eq("a category is clear", clear("Movie"), true);
// muddled replies are not remembered (and not blocked)
eq("muddled: not blocked", cat("I cannot tell from the title"), false);
eq("muddled: not clear", clear("I cannot tell from the title"), false);
eq("empty: not clear", clear(""), false);
// words that only share a start don't count
eq("moviestar is not movies", C.matchedCategory("moviestar", ["movies"]), false);
eq("reddit is not redlib", C.matchedCategory("reddit", L), false);
eq("instance alone is ambiguous with one cat", C.matchedCategory("instance", L), "redlib instances");
eq("sameWord category/categories", C.sameWord("category", "categories"), true);
eq("sameWord box/boxes", C.sameWord("box", "boxes"), true);
eq("sameWord no", C.sameWord("mov", "movies"), false);
// the local model's "is this a clear answer?" check uses the same reading
eq("local confident on Movie", C.isConfident("movie", L), true);
eq("local unsure", C.isConfident("unsure", L), false);
eq("local muddled", C.isConfident("maybe something", L), false);

// what a page sends
var f = C.pageFacts({ host: "safereddit.com", path: "/r/movies", title: "r/movies", meta: "View on Redlib, an alternative private front-end to Reddit.", h1s: ["r/movies"], body: "Hot New Top Best movie of 2026?" });
eq("redlib: title", f.title, "r/movies");
eq("redlib: description reaches the check", /Redlib/.test(f.snippet), true);
eq("redlib: page text reaches the check when the head is short", /Best movie of 2026/.test(f.snippet), true);
f = C.pageFacts({ host: "rl.bloat.cat", path: "/r/films", title: "", ogTitle: "", h1s: ["films"], siteName: "Redlib", generator: "redlib" });
eq("no title: the heading stands in", f.title, "films");
eq("site name first, once", f.snippet.indexOf("Site: Redlib"), 0);
eq("site name kept apart for when excerpts are off", f.site, "Redlib");
f = C.pageFacts({ host: "example.com", path: "/watch", title: "  " });
eq("no title or heading: the address stands in", f.title, "example.com/watch");
eq("nothing else: no excerpt", f.snippet, null);
eq("long excerpt capped", C.pageFacts({ title: "x", meta: new Array(400).join("ab "), h1s: [new Array(200).join("c")] }, 500).snippet.length <= 500, true);

// the files load it where it's needed
var m = JSON.parse(readFile(d + "/manifest.json"));
var web = m.content_scripts.filter(function (e) { return e.js.indexOf("content-web.js") !== -1; })[0];
eq("content-web loads check-core first", web.js.indexOf("check-core.js") !== -1 && web.js.indexOf("check-core.js") < web.js.indexOf("content-web.js"), true);
var sw = readFile(d + "/service-worker.js");
eq("background loads check-core before background.js", sw.indexOf('"check-core.js"') !== -1 && sw.indexOf('"check-core.js"') < sw.indexOf('"background.js"'), true);
var bg = readFile(d + "/background.js");
eq("old verdicts forgotten", /CLASSIFY_CACHE_KEY = "ffs_classify_cache_v4"/.test(bg), true);
eq("Firefox drops the origin only for its own requests", /originUrl\.indexOf\(own\) !== 0\) return \{\}/.test(bg), true);
eq("Firefox drops the origin only on the local model's address", /new URL\(details\.url\)\.origin !== model\) return \{\}/.test(bg), true);
eq("muddled web verdicts are not cached", (bg.match(/if \(!pv\.clear\)/g) || []).length, 3);

print(n + " checks, " + fails + " failed");
