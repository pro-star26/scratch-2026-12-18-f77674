import app.focusfilter.core.*

/** SUITE-SPEC §10: partner approval from any device through requests.json and approvals.json. */
fun partnerTests() {
    val key = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
    val now = 1_766_100_000_000L
    val step = now / 1000 / Totp.STEP_SECONDS
    val code = Totp.code(Totp.decode(key)!!, step)
    val base = Defaults.settings().copy(friendKey = key, delays = Defaults.settings().delays.mapValues { 600L })
    val loosen = Change.toggle(Features.IG_REELS, false)
    val on = base.copy(toggles = base.toggles + (Features.IG_REELS to true))

    val q = Engine.requestForPartner(on, loosen, now)
    check("partner: a loosening can wait for the partner instead of a code now", q is Outcome.Queued && q.pending.partner)
    val s1 = (q as Outcome.Queued).settings
    check("partner: it never applies on time alone", Engine.sweep(s1, now + 86_400_000L).toggles[Features.IG_REELS] == true)
    check("partner: Today says Waiting for partner", Glance.of(s1, now).reason == Glance.WAITING_FOR_PARTNER)
    check("partner: the code path still needs a code", (Engine.request(on, loosen, now) as? Outcome.Rejected)?.message == Engine.NEEDS_CODE)
    check("partner: with no partner set it is an ordinary request", Engine.requestForPartner(on.copy(friendKey = ""), loosen, now).let { it is Outcome.Queued && !it.pending.partner })
    check("partner: tightening is still instant", Engine.requestForPartner(base, Change.toggle(Features.IG_REELS, true), now) is Outcome.Applied)
    val strict = on.copy(sessions = mapOf("deep" to Session(now + 3_600_000L, true)))
    check("partner: a strict session still refuses it", Engine.requestForPartner(strict, loosen, now) is Outcome.Rejected)
    val id = s1.pending.first().id

    // Approved here with a code.
    val a1 = Engine.approveWithCode(s1, id, code, now)
    check("partner: the code typed here approves it", a1 is Outcome.Applied && a1.settings.pending.first().partner == false && a1.settings.friendLastStep == step)
    check("partner: ...and it still waits its delay", Engine.sweep((a1 as Outcome.Applied).settings, now + 1000).toggles[Features.IG_REELS] == true &&
        Engine.sweep(a1.settings, now + 601_000L).toggles[Features.IG_REELS] == false)
    check("partner: a wrong code is counted", (Engine.approveWithCode(s1, id, "000000".takeIf { it != code } ?: "111111", now) as? Outcome.Rejected)?.settings?.friendFails == 1)
    check("partner: the same code can't be used twice", Engine.approveWithCode(a1.settings.copy(pending = s1.pending), id, code, now) is Outcome.Rejected)

    // Approved on another device.
    val rid = Partner.requestId("android-1234abcd", id)
    val ap = Partner.approve(key, code, rid, "mac-1", now, 0L)
    check("partner: another device makes an approval from a valid code", ap != null && ap.step == step && ap.proof.length == 64)
    check("partner: the code isn't written anywhere", !Partner.approvalsJson(listOf(ap!!)).contains(code))
    check("partner: a wrong code makes no approval", Partner.approve(key, if (code == "123456") "654321" else "123456", rid, "mac-1", now, 0L) == null)
    val mine = setOf(rid)
    check("partner: the asking device accepts it", Partner.accept(key, ap, mine, 0L, now + 120_000L) == step)
    check("partner: not twice (the step is used)", Partner.accept(key, ap, mine, step, now + 120_000L) == null)
    check("partner: not for another request", Partner.accept(key, ap.copy(id = "android-1234abcd:p9"), setOf("android-1234abcd:p9"), 0L, now) == null)
    check("partner: not for a request this phone didn't make", Partner.accept(key, ap, setOf("android-1234abcd:p9"), 0L, now) == null)
    check("partner: a forged proof is refused", Partner.accept(key, ap.copy(proof = "0".repeat(64)), mine, 0L, now) == null)
    check("partner: a proof made with another key is refused", Partner.accept("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", ap, mine, 0L, now) == null)
    check("partner: a step from the future is refused", Partner.accept(key, ap.copy(step = step + 10, proof = Partner.proof(key, rid, step + 10)!!), mine, 0L, now) == null)
    check("partner: a very old approval is refused", Partner.accept(key, ap, mine, 0L, now + Partner.MAX_AGE_MS + 120_000L) == null)
    check("partner: no partner key, nothing is accepted", Partner.accept("", ap, mine, 0L, now) == null)
    check("partner: Engine.approve marks it and records the step", Engine.approve(s1, id, step)?.let { !it.pending.first().partner && it.friendLastStep == step } == true &&
        Engine.approve(s1.copy(friendLastStep = step), id, step) == null && Engine.approve(s1, "nope", step) == null)

    // Files.
    val reqs = listOf(Partner.Request(rid, "android-1234abcd", "Turn Reels blocking off", now))
    val back = Partner.parseRequests(Partner.requestsJson(reqs))
    check("partner: requests.json round trip", back == reqs)
    check("partner: requests.json fields", Partner.requestsJson(reqs).let { it.contains("\"id\"") && it.contains("\"from\"") && it.contains("\"change\"") && it.contains("\"at\"") })
    check("partner: approvals.json round trip", Partner.parseApprovals(Partner.approvalsJson(listOf(ap))).first().let { it.id == ap.id && it.step == ap.step && it.proof == ap.proof })
    check("partner: an approval without a proof is ignored", Partner.parseApprovals("[{\"id\":\"x\",\"by\":\"m\",\"at\":\"2026-12-19T10:00:00Z\",\"step\":1}]").isEmpty())
    check("partner: a single object is read too", Partner.parseApprovals(Json.stringify(mapOf("id" to "x", "by" to "m", "step" to 5, "proof" to "a".repeat(64)))).size == 1)
    check("partner: broken files read as empty", Partner.parseRequests("{nope").isEmpty() && Partner.parseApprovals(null).isEmpty())
    val others = listOf(Partner.Request("mac-1:r1", "mac-1", "x", now), Partner.Request("android-1234abcd:p0", "android-1234abcd", "old", now))
    check("partner: merging keeps others' requests and replaces this device's", Partner.mergeRequests(others, "android-1234abcd", reqs).map { it.id } == listOf("mac-1:r1", rid))
    check("partner: old approvals are tidied away", Partner.pruneApprovals(listOf(ap), emptySet(), now + 2 * 86_400_000L).isEmpty() && Partner.pruneApprovals(listOf(ap), mine, now + 2 * 86_400_000L).size == 1)
    check("partner: the waiting flag is saved", SettingsCodec.decode(SettingsCodec.encode(s1)).pending.first().partner)
}
