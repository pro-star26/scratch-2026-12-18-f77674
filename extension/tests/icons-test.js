// Icons (SUITE-SPEC.md §10): design/icons/*.svg is the one source; suite-icons.js must hold exactly those.
// run.sh passes the extension folder, then every design/icons/*.svg.
var self = this, window = this, globalThis = this;
var d = arguments[0], files = Array.prototype.slice.call(arguments, 1);
load(d + "/suite-icons.js");
var I = FFSIcons.ICONS, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }
eq("every design icon is here", Object.keys(I).length, files.length);
files.forEach(function (f) {
  var t = readFile(f), name = f.split("/").pop().replace(/\.svg$/, "");
  var m = /<svg([^>]*)>([\s\S]*)<\/svg>/.exec(t), vb = /viewBox="([^"]+)"/.exec(m[1]);
  eq(name + " is the same drawing", I[name], [vb[1], m[2].replace(/\s*\n\s*/g, "").trim()]);
});
// every name the pages map onto exists
["today-ui.js", "layout-ui.js"].forEach(function (f) {
  var t = readFile(d + "/" + f), m = /const SUITE = \{([\s\S]*?)\};/.exec(t);
  (m[1].match(/"([a-z]+-[a-z]+)"/g) || []).forEach(function (q) { var k = q.slice(1, -1); eq(f + " maps to " + k, !!I[k], true); });
});
var k = readFile(d + "/today-ui.js").match(/KIND_ICON = \{([^}]*)\}/)[1];
["mac", "android", "chrome", "edge", "firefox"].forEach(function (x) { eq("device kind " + x + " has its icon", k.indexOf(x + ': "device-' + x + '"') !== -1 && !!I["device-" + x], true); });
print(n + " checks, " + fails + " failed");
