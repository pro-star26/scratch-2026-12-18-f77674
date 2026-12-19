// Partner approval from any device (SUITE-SPEC.md §10): the parts of partner-core.js that need no crypto.
// (Signing and checking use WebCrypto Ed25519, which jsc doesn't have: those run only in the browser.)
var self = this, window = this, globalThis = this;
var d = arguments[0];
load(d + "/partner-core.js");
var P = FFSPartner, fails = 0, n = 0;
function eq(name, got, want) { n++; var g = JSON.stringify(got), w = JSON.stringify(want); if (g !== w) { fails++; print("FAIL " + name + "\n  got  " + g + "\n  want " + w); } }
var now = Date.UTC(2026, 11, 19, 12, 0), cur = P.stepOf(now), sig = new Array(129).join("a");
var mine = ["dev1:p1", "dev1:p2"];
var A = function (o) { return Object.assign({ id: "dev1:p1", by: "Pixel", at: now, step: cur, proof: sig }, o); };
eq("fits: my request, new step", P.approvalFits(A({}), mine, cur - 5, now), true);
eq("refused: someone else's request", P.approvalFits(A({ id: "dev2:p1" }), mine, 0, now), false);
eq("refused: a request that isn't waiting", P.approvalFits(A({ id: "dev1:gone" }), mine, 0, now), false);
eq("refused: step already used (replay)", P.approvalFits(A({}), mine, cur, now), false);
eq("refused: an older step than one used", P.approvalFits(A({ step: cur - 1 }), mine, cur - 1, now), false);
eq("refused: from the future", P.approvalFits(A({ step: cur + 2 }), mine, 0, now), false);
eq("one step ahead is clock skew, allowed", P.approvalFits(A({ step: cur + 1 }), mine, 0, now), true);
eq("refused: older than 7 days", P.approvalFits(A({ step: cur - 7 * 2880 - 1 }), mine, 0, now), false);
eq("refused: a Pixel-style 64-character proof (another key)", P.approvalFits(A({ proof: sig.slice(0, 64) }), mine, 0, now), false);
eq("refused: not hex", P.approvalFits(A({ proof: sig.slice(0, 127) + "z" }), mine, 0, now), false);
// files
var ap = P.parseApprovals(JSON.stringify([{ id: "dev1:p1", by: "Mac", at: "2026-12-19T12:00:00Z", step: cur, proof: sig, code: "123456" }, { id: "x", step: "nope", proof: sig }, { id: "y", step: 1, proof: "short" }]));
eq("approvals: bad ones dropped", ap.length, 1);
eq("approvals: a code in the file is never kept or written back", P.approvalsJson(ap).indexOf("123456"), -1);
eq("approvals: the fields", Object.keys(JSON.parse(P.approvalsJson(ap))[0]), ["id", "by", "at", "step", "proof"]);
var rq = P.parseRequests(JSON.stringify([{ id: "dev2:a", from: "Pixel", change: "Remove: block reddit.com", at: "2026-12-19T11:00:00Z" }, { id: "" }]));
eq("requests parsed", rq.map(function (r) { return r.id; }), ["dev2:a"]);
eq("requests round trip", P.parseRequests(P.requestsJson(rq)), rq);
var merged = P.mergeRequests(rq.concat([{ id: "dev1:old", from: "x", change: "c", at: 1 }]), "dev1", [{ id: "dev1:p1", from: "Edge", change: "Add: allow x.com", at: now }]);
eq("requests: mine replaced, others kept", merged.map(function (r) { return r.id; }), ["dev2:a", "dev1:p1"]);
eq("approvals pruned to live requests or the last day", P.pruneApprovals([A({ id: "dev2:a", at: now - 3 * 86400000 }), A({ id: "gone", at: now - 3 * 86400000 }), A({ id: "gone2", at: now - 3600000 })], ["dev2:a"], now).map(function (a) { return a.id; }), ["dev2:a", "gone2"]);
eq("approvals: one per id and step", P.pruneApprovals([A({}), A({})], ["dev1:p1"], now).length, 1);
// the approval check reads its public key only from this device's own storage, never from settings or the gist
var src = readFile(d + "/partner-core.js");
eq("public key only from local storage", /localPub\(cfg\)[\s\S]*PUB_KEY/.test(src) && !/cfg\.pub\b/.test(src), true);
var ss = readFile(d + "/suite-sync.js");
eq("partner config sync never carries a public key", /out\.partner = \{ on: !!Y\.partner\.on, hash: Y\.partner\.hash, salt: Y\.partner\.salt, fallbackDays: [^}]*\}/.test(ss), true);
var guard = ss.indexOf("-extension:/.test(sender.url))) return false;"), handler = ss.indexOf('msg.type === "ffs-partner-approve-remote"');
eq("approving another device's request only from the extension's own pages", guard !== -1 && handler > guard && ss.slice(guard, handler).indexOf("addListener") === -1, true);
print(n + " checks, " + fails + " failed");
