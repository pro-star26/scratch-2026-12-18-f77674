package app.focusfilter.mobile

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.focusfilter.core.Change
import app.focusfilter.core.Json
import app.focusfilter.core.Outcome
import app.focusfilter.core.SharedRules
import app.focusfilter.core.SleepSchedule
import app.focusfilter.core.SuiteSync
import app.focusfilter.core.RulesMerge
import app.focusfilter.core.SettingsMerge
import app.focusfilter.core.RuleText
import app.focusfilter.core.RuleEffects
import app.focusfilter.core.Look
import app.focusfilter.core.Limits
import app.focusfilter.core.Partner
import app.focusfilter.core.Engine
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Sync through the private gist the browser extension uses (SUITE-SPEC §5), with the same GitHub token and gist id.
 * Nothing happens until both are entered in Settings > Sync. The token never leaves this phone except to GitHub.
 *
 * Reads:  focus-rules.json (rules, through the normal delay), settings.json (delays: stricter wins, a shorter one
 *         waits like any loosening), lock.json (a future lock starts a downtime until then, at once),
 *         device-*.json (shown on Today).
 * Writes: device-<this phone>.json every 5 minutes and soon after every change; lock.json for "Lock everywhere".
 *
 * The token and gist id are encrypted with an AES key kept in the Android Keystore (it can't be read out of the
 * phone, and isn't in backups); only the ciphertext is in this app's preferences.
 */
object GistSync {
    private const val PREFS = "ffs_gist"
    private const val KEY_ALIAS = "ffs_gist_key"
    private const val API = "https://api.github.com/gists/"
    private const val MAX_BYTES = 1_000_000
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var again = false
    private var nudge: Runnable? = null

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- the token and gist id, encrypted

    class Config(val token: String, val gistId: String)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return g.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String? = try {
        val b = android.util.Base64.decode(enc, android.util.Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
    } catch (e: Exception) { null }

    fun config(ctx: Context): Config? {
        val enc = p(ctx).getString("enc", null) ?: return null
        val m = try { Json.parse(decrypt(enc) ?: return null) as? Map<*, *> } catch (e: Exception) { null } ?: return null
        val t = m["token"] as? String ?: return null
        val id = m["id"] as? String ?: return null
        return if (validToken(t) && validGistId(id)) Config(t, id) else null
    }

    fun configured(ctx: Context) = p(ctx).contains("enc")

    fun validToken(t: String) = t.length in 20..255 && t.all { it.isLetterOrDigit() || it == '_' }
    fun validGistId(id: String) = id.length in 8..64 && id.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /** A gist id, or a gist link with the id at the end. */
    fun gistIdOf(text: String): String = text.trim().trimEnd('/').substringAfterLast('/').substringBefore('#').substringBefore('?')

    fun save(ctx: Context, token: String, gistId: String) {
        p(ctx).edit().putString("enc", encrypt(Json.stringify(mapOf("token" to token, "id" to gistId))))
            .remove("lastRun").remove("rulesHash").apply()
    }

    /** Stops syncing on this phone. What was already applied stays (a lock keeps running to its end). */
    fun forget(ctx: Context) {
        p(ctx).edit().remove("enc").remove("devices").remove("status").remove("lastRun").remove("rulesHash").apply()
    }

    fun deviceId(ctx: Context): String {
        val pr = p(ctx)
        pr.getString("deviceId", null)?.let { return it }
        val id = "android-" + java.util.UUID.randomUUID().toString().substring(0, 8)
        pr.edit().putString("deviceId", id).apply()
        return id
    }

    fun deviceName(ctx: Context): String = p(ctx).getString("deviceName", null)
        ?: (try { android.provider.Settings.Global.getString(ctx.contentResolver, "device_name") } catch (e: Exception) { null })
        ?: android.os.Build.MODEL ?: "Android phone"

    /** True once a name was chosen here (guided setup step 1), not just the phone's own name. */
    fun named(ctx: Context): Boolean = p(ctx).contains("deviceName")

    fun setDeviceName(ctx: Context, name: String) { p(ctx).edit().putString("deviceName", name.trim().take(60)).apply(); changed(ctx) }

    fun status(ctx: Context): String = p(ctx).getString("status", "") ?: ""
    fun lastOk(ctx: Context): Long = p(ctx).getLong("lastOk", 0L)
    private fun setStatus(ctx: Context, s: String, ok: Boolean) {
        p(ctx).edit().putString("status", s).apply { if (ok) putLong("lastOk", System.currentTimeMillis()) }.apply()
    }

    /** The device files last read from the gist (this phone's own included), newest first. */
    fun devices(ctx: Context): List<SuiteSync.Device> {
        val raw = p(ctx).getString("devices", null) ?: return emptyList()
        val m = try { Json.parse(raw) as? Map<*, *> } catch (e: Exception) { null } ?: return emptyList()
        return SuiteSync.devices(m.entries.mapNotNull { (k, v) -> (k as? String)?.let { kk -> (v as? String)?.let { kk to it } } }.toMap())
    }

    /** When the downtime this phone started for a gist lock ends (0 when none). */
    fun lockCoveredUntil(ctx: Context): Long = p(ctx).getLong("lockCovered", 0L)

    // ---------------------------------------------------------------- when to run

    /** Called often (the service loops, the watchdog): runs at most every 5 minutes, or soon after a change. */
    fun tick(ctx: Context) {
        if (!configured(ctx) || running) return
        val last = p(ctx).getLong("lastRun", 0L)
        val now = System.currentTimeMillis()
        if (now - last < SuiteSync.WRITE_EVERY_MS && now >= last) return
        runAsync(ctx, null)
    }

    /** Something this phone shows changed: write the device file in a few seconds (several changes make one write). */
    fun changed(ctx: Context) {
        if (!configured(ctx)) return
        val app = ctx.applicationContext
        main.post {
            nudge?.let { main.removeCallbacks(it) }
            nudge = Runnable { runAsync(app, null) }.also { main.postDelayed(it, 4000L) }
        }
    }

    fun syncNow(ctx: Context, done: (String) -> Unit) = runAsync(ctx.applicationContext, done)

    private fun runAsync(ctx: Context, done: ((String) -> Unit)?) {
        val app = ctx.applicationContext
        if (running) { again = true; done?.let { main.post { it("Already syncing.") } }; return }
        running = true
        p(app).edit().putLong("lastRun", System.currentTimeMillis()).apply()
        Thread({
            val msg = try { run(app) } catch (e: Throwable) { "Sync failed: " + (e.message ?: e.javaClass.simpleName).take(80) }
            running = false
            done?.let { main.post { it(msg) } }
            if (again) { again = false; main.postDelayed({ runAsync(app, null) }, 2000L) }
        }, "ffs-gist-sync").start()
    }

    // ---------------------------------------------------------------- GitHub

    private class HttpResult(val code: Int, val body: String)

    private fun http(cfg: Config, method: String, url: String, body: String? = null): HttpResult {
        val c = java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false; c.useCaches = false
        try { c.requestMethod = method } catch (e: java.net.ProtocolException) {
            c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", method)
        }
        c.setRequestProperty("Authorization", "Bearer " + cfg.token)
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.setRequestProperty("User-Agent", "focus-filter-suite-android")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val bytes = stream?.use { s -> readCapped(s) } ?: ByteArray(0)
        return HttpResult(code, bytes.toString(Charsets.UTF_8))
    }

    private fun readCapped(s: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
        while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > MAX_BYTES) throw java.io.IOException("too big") }
        return out.toByteArray()
    }

    private fun explain(code: Int) = "GitHub said HTTP $code" + when (code) {
        401 -> " (token rejected)"; 403 -> " (check the token has the gist permission)"; 404 -> " (gist not found, or the token can't see it)"; else -> ""
    }

    /** The gist's files, name to content (a truncated one is fetched from its raw link on GitHub). */
    private fun readFiles(cfg: Config): Map<String, String> {
        val r = http(cfg, "GET", API + cfg.gistId)
        if (r.code != 200) throw java.io.IOException(explain(r.code))
        val files = (Json.parse(r.body) as? Map<*, *>)?.get("files") as? Map<*, *> ?: return emptyMap()
        val out = HashMap<String, String>()
        for ((k, v) in files) {
            val name = k as? String ?: continue
            if (name != SuiteSync.RULES_FILE && name != RulesMerge.FILE && name != SuiteSync.SETTINGS_FILE && name != SuiteSync.LOCK_FILE &&
                name != Partner.REQUESTS && name != Partner.APPROVALS && !SuiteSync.isDeviceFile(name)) continue
            val f = v as? Map<*, *> ?: continue
            var content = f["content"] as? String
            val raw = f["raw_url"] as? String
            if (f["truncated"] == true && raw != null && java.net.URI(raw).let { it.scheme == "https" && it.host == "gist.githubusercontent.com" }) {
                val rr = http(cfg, "GET", raw); if (rr.code == 200) content = rr.body
            }
            if (content != null) out[name] = content
        }
        return out
    }

    private fun writeFiles(cfg: Config, files: Map<String, String>) {
        val body = Json.stringify(mapOf("files" to files.mapValues { mapOf("content" to it.value) }))
        val r = http(cfg, "PATCH", API + cfg.gistId, body)
        if (r.code !in 200..299) throw java.io.IOException(explain(r.code) + " while saving")
    }

    // ---------------------------------------------------------------- one sync

    private fun run(ctx: Context): String {
        val cfg = config(ctx) ?: return "Sync isn't set up."
        val files = try { readFiles(cfg) } catch (e: Exception) { val m = "Couldn't read the gist: " + (e.message ?: "error").take(100); setStatus(ctx, m, false); return m }
        val bits = ArrayList<String>()

        val out = LinkedHashMap<String, String>()

        // rules.txt, both ways (SUITE-SPEC §9). With it in the gist, focus-rules.json (its portable copy) isn't read too.
        syncRules(ctx, files[RulesMerge.FILE])?.let { (msg, text) -> if (msg.isNotEmpty()) bits.add(msg); if (text != null) out[RulesMerge.FILE] = text }

        // focus-rules.json: through the same path as reading the file by hand; only when it changed since last time.
        if (files[RulesMerge.FILE] == null) files[SuiteSync.RULES_FILE]?.let { text ->
            val h = text.hashCode().toString()
            if (h != p(ctx).getString("rulesHash", null)) {
                val plan = SharedRules.parse(text)
                if (plan.error == null) {
                    val r = SharedRulesSync.apply(ctx, plan)
                    if (r.applied + r.queued > 0) bits.add("rules: ${r.applied} applied, ${r.queued} waiting")
                    p(ctx).edit().putString("rulesHash", h).apply()
                }
            }
        }

        // settings.json, both ways: delays (stricter wins; a shorter one waits) and theme and accent.
        syncSettings(ctx, files[SuiteSync.SETTINGS_FILE])?.let { (msg, text) -> if (msg.isNotEmpty()) bits.add(msg); if (text != null) out[SuiteSync.SETTINGS_FILE] = text }

        // lock.json: a lock that is still ahead starts a downtime until then, at once.
        files[SuiteSync.LOCK_FILE]?.let { SuiteSync.parseLock(it) }?.let { applyLock(ctx, it)?.let { m -> bits.add(m) } }

        // requests.json and approvals.json (SUITE-SPEC §10): this phone's changes waiting for the partner, and approvals.
        syncPartner(ctx, files[Partner.REQUESTS], files[Partner.APPROVALS], out)?.let { bits.add(it) }

        // device-<this phone>.json, and keep everyone's for Today.
        val mine = SuiteSync.deviceFile(deviceId(ctx))
        val myJson = SuiteSync.deviceJson(deviceState(ctx))
        out[mine] = myJson
        try { writeFiles(cfg, out) } catch (e: Exception) {
            val m = "Couldn't write to the gist: " + (e.message ?: "error").take(100); setStatus(ctx, m, false); return m
        }
        val devs = files.filterKeys { SuiteSync.isDeviceFile(it) } + (mine to myJson)
        p(ctx).edit().putString("devices", Json.stringify(devs)).apply()
        val m = if (bits.isEmpty()) "Synced." else "Synced: " + bits.joinToString("; ") + "."
        setStatus(ctx, m, true)
        return m
    }

    /** Other devices' requests waiting for the partner, from the last sync (shown on Today with an Approve button). */
    fun otherRequests(ctx: Context): List<Partner.Request> =
        Partner.parseRequests(p(ctx).getString("partnerRequests", null)).filter { !it.id.startsWith(deviceId(ctx) + ":") }

    private fun syncPartner(ctx: Context, reqText: String?, apprText: String?, out: MutableMap<String, String>): String? {
        val s = Store.get(ctx)
        val me = deviceId(ctx)
        var note: String? = null
        // Approvals for this phone's own waiting changes: each checked against this phone's own partner key.
        val waiting = s.pending.filter { it.partner }.associateBy { Partner.requestId(me, it.id) }
        val approvals = Partner.parseApprovals(apprText)
        if (s.friendKey.isNotEmpty()) for (a in approvals) {
            val pend = waiting[a.id] ?: continue
            val cur = Store.get(ctx)
            val step = Partner.accept(cur.friendKey, a, waiting.keys, cur.friendLastStep, Clock.now(ctx)) ?: continue
            if (Store.approveFromSync(ctx, pend.id, step)) note = "approved by the partner"
        }
        val after = Store.get(ctx)
        val now = Clock.now(ctx)
        val mine = after.pending.filter { it.partner }.map { Partner.Request(Partner.requestId(me, it.id), me, Engine.describe(it.change, now), it.requestedAt) }
        val remote = Partner.parseRequests(reqText)
        val merged = Partner.mergeRequests(remote, me, mine)
        if (reqText == null && mine.isEmpty()) { p(ctx).edit().remove("partnerRequests").apply() }
        else {
            val text = Partner.requestsJson(merged)
            if (merged != remote) out[Partner.REQUESTS] = text
            p(ctx).edit().putString("partnerRequests", text).apply()
        }
        // Approvals this phone typed while offline go out now; old ones are tidied.
        val queued = Partner.parseApprovals(p(ctx).getString("partnerOutbox", null))
        if (queued.isNotEmpty() || apprText != null) {
            val all = Partner.pruneApprovals(approvals + queued, merged.map { it.id }.toSet(), now)
            if (queued.isNotEmpty() || all.size != approvals.size) out[Partner.APPROVALS] = Partner.approvalsJson(all)
            p(ctx).edit().remove("partnerOutbox").apply()
        }
        return note
    }

    /**
     * The partner's code typed here for another device's request: checked against this phone's partner key and, if
     * valid, sent as an approval at the next sync (the code itself is never written).
     */
    fun approveOther(ctx: Context, requestId: String, code: String): String {
        val s = Store.get(ctx)
        if (s.friendKey.isEmpty()) return ctx.getString(R.string.partner_no_key_here)
        val pr = p(ctx)
        val now = Clock.now(ctx)
        // The same lockout as codes for this phone's own changes: 5 wrong codes, then none for 30 minutes.
        if (pr.getLong("partnerLockUntil", 0L) > now) return ctx.getString(R.string.partner_locked_out)
        // A code is used once: not again here, for this phone's own changes or another device's.
        val last = maxOf(pr.getLong("partnerOutStep", 0L), s.friendLastStep)
        val a = Partner.approve(s.friendKey, code, requestId, deviceId(ctx), now, last)
        if (a == null) {
            val fails = pr.getInt("partnerFails", 0) + 1
            if (fails >= 5) pr.edit().putInt("partnerFails", 0).putLong("partnerLockUntil", now + 30 * 60_000L).apply()
            else pr.edit().putInt("partnerFails", fails).apply()
            return ctx.getString(R.string.partner_code_wrong)
        }
        val box = Partner.parseApprovals(pr.getString("partnerOutbox", null)) + a
        pr.edit().putString("partnerOutbox", Partner.approvalsJson(box)).putLong("partnerOutStep", a.step).putInt("partnerFails", 0).apply()
        changed(ctx)
        return ctx.getString(R.string.partner_approval_sent)
    }

    /**
     * Starts a downtime for [lock] through the normal path (adding downtime is tightening, so it is instant), and a strict
     * lock until its end, so neither that downtime nor anything else can be loosened before then.
     */
    private fun applyLock(ctx: Context, lock: SuiteSync.Lock): String? {
        val now = Clock.now(ctx)
        if (lock.until <= now) return null
        // A session this phone knows by that name starts (tightening, instant), once per lock.
        val names = RuleEffects.rulesOf(Store.get(ctx).rules).filter { it.action == "session" && it.name.isNotEmpty() }.map { it.name }
        SuiteSync.knownSession(lock, names)?.let { name ->
            if (p(ctx).getString("lockSessionId", null) == lock.id) return null
            p(ctx).edit().putString("lockSessionId", lock.id).apply()
            val o = try { Store.request(ctx, Change.sessionStart(name)) } catch (e: Exception) { null }
            // A strict one also holds the strict lock until `until` (at most 7 days), as a plain lock would.
            if (lock.session?.strict == true) try { Store.request(ctx, Change.lockUntil(minOf(lock.until, now + 7 * 86_400_000L))) } catch (e: Exception) { }
            return if (o is Outcome.Applied) "started $name" else null
        }
        // Anything else locks until `until`, at most 7 days ahead.
        val until = minOf(lock.until, now + 7 * 86_400_000L)
        try { Store.request(ctx, Change.lockUntil(until)) } catch (e: Exception) { }
        val dur = SuiteSync.lockDurationToStart(lock.copy(until = until), now, lockCoveredUntil(ctx)) ?: return null
        val entry = SleepSchedule.makeOneOff(now, dur) ?: return null
        val o = Store.request(ctx, Change.addSchedule(entry))
        if (o is Outcome.Applied || o is Outcome.Unchanged) {
            p(ctx).edit().putLong("lockCovered", now + dur).putLong("lockUntil", until).putString("lockReason", lock.reason.ifEmpty { lock.session?.name ?: "" }).apply()
            return "locked until " + SleepSchedule.formatClock(until, now)
        }
        return null
    }

    /**
     * The last agreed copy of rules.txt is kept here; lines this phone can't run are kept beside it, never in the rules
     * (they do nothing on this phone, so keeping or dropping them neither tightens nor loosens anything here).
     * Returns a message and the text to write (null: nothing to write), or null when there is nothing to do.
     */
    private fun syncRules(ctx: Context, remoteText: String?): Pair<String, String?>? {
        val prefs = p(ctx)
        val s = Store.get(ctx)
        val mineHere = RulesMerge.effective(s.rules, s.pending)
        val foreignOld = jsonList(prefs.getString("rulesForeign", null))
        val local = (mineHere + foreignOld).distinct()
        val base = prefs.getString("rulesBase", null)?.let { jsonList(it) }
        if (remoteText == null && local.isEmpty()) return null
        val remote = remoteText?.let { RulesMerge.lines(it) } ?: local
        if (remote.size > RuleText.MAX_LINES * 2) return "rules.txt in the gist is too long; not merged" to null
        val merged = RulesMerge.merge(base, local, remote)
        val plan = RulesMerge.plan(mineHere, merged.lines)
        var applied = 0; var queued = 0; var refused = 0
        fun ask(c: Change) {
            if (s.pending.any { it.change == c }) return
            when (Store.request(ctx, c)) { is Outcome.Applied -> applied++; is Outcome.Queued -> queued++; is Outcome.Rejected -> refused++; else -> {} }
        }
        for (l in plan.adds) ask(Change.addRule(l))
        for (l in plan.removes) if (l in s.rules) ask(Change.removeRule(l))
        prefs.edit().putString("rulesForeign", Json.stringify(plan.foreign)).apply()
        val bits = ArrayList<String>()
        if (applied > 0) bits.add("$applied rule change" + (if (applied == 1) "" else "s") + " taken")
        if (queued > 0) bits.add("$queued waiting for the delay")
        merged.notes.forEach { bits.add(it) }
        // A change this phone refused (a lock is on) is tried again next time: the agreed copy isn't moved on, so the
        // refused change isn't sent back to the other devices as if this phone had made it.
        if (refused > 0) return ("$refused rule change" + (if (refused == 1) "" else "s") + " from another device can't be taken while locked; will retry") to null
        prefs.edit().putString("rulesBase", Json.stringify(merged.lines)).apply()
        val write = remoteText == null || merged.lines != remote
        return bits.joinToString("; ") to (if (write) RulesMerge.text(merged.lines) else null)
    }

    /** settings.json both ways. Returns a message and the text to write (null: nothing to write). */
    private fun syncSettings(ctx: Context, remoteText: String?): Pair<String, String?>? {
        val prefs = p(ctx)
        val remote = remoteText?.let { SettingsMerge.parse(it) }
        if (remoteText != null && remote == null) return "settings.json in the gist isn't readable; left alone" to null
        val s = Store.get(ctx)
        val localD = SettingsMerge.localDelays { SettingsMerge.willBe(s, it) }
        val baseD = prefs.getString("setBaseDelays", null)?.let { t -> (try { Json.parse(t) as? Map<*, *> } catch (e: Exception) { null })?.entries?.mapNotNull { (k, v) -> (k as? String)?.let { kk -> (v as? Number)?.toDouble()?.let { kk to it } } }?.toMap() }
        val remoteD = remote?.delays ?: emptyMap()
        val mergedD = SettingsMerge.mergeDelays(baseD, localD, remoteD)
        var raised = 0; var waiting = 0; var refused = 0
        for (c in SettingsMerge.delayChanges(s, mergedD)) when (Store.request(ctx, c)) {
            is Outcome.Applied -> raised++; is Outcome.Queued -> waiting++; is Outcome.Rejected -> refused++; else -> {}
        }
        // theme and accent: cosmetic, so taken at once
        val ui = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val localS = mapOf("theme" to SettingsMerge.themeName(ui.getInt("theme_mode", 0)), "accent" to Look.accents[Look.savedAccent(if (ui.contains("accent3")) ui.getInt("accent3", 0) else null, null, null)].id)
        val baseS = prefs.getString("setBaseLook", null)?.let { t -> (try { Json.parse(t) as? Map<*, *> } catch (e: Exception) { null })?.entries?.associate { (k, v) -> k.toString() to v } }
        val mergedS = SettingsMerge.mergeSettings(baseS, localS, remote?.settings ?: emptyMap())
        val theme = SettingsMerge.themeIndex(mergedS["theme"]); val accent = Look.accentIndex(mergedS["accent"] as? String)
        val lookChanged = mergedS["theme"] != localS["theme"] || mergedS["accent"] != localS["accent"]
        if (lookChanged) ui.edit().putInt("theme_mode", theme).putInt("accent3", accent).apply()
        val bits = ArrayList<String>()
        if (raised > 0) bits.add("delay raised")
        if (waiting > 0) bits.add("shorter delay waiting")
        if (lookChanged) bits.add("look taken from another device")
        if (refused > 0) return "a delay change from another device can't be taken while locked; will retry" to null
        prefs.edit().putString("setBaseDelays", Json.stringify(mergedD)).putString("setBaseLook", Json.stringify(lookOnly(mergedS))).apply()
        val write = remote == null || mergedD != remoteD || mergedS != remote.settings
        return bits.joinToString("; ") to (if (write) SettingsMerge.write(mergedD, mergedS, Clock.now(ctx)) else null)
    }

    private fun lookOnly(m: Map<String, Any?>) = SettingsMerge.LOOK_KEYS.associateWith { m[it] }

    private fun jsonList(t: String?): List<String> {
        if (t == null) return emptyList()
        return try { (Json.parse(t) as? List<*>)?.filterIsInstance<String>() ?: emptyList() } catch (e: Exception) { emptyList() }
    }

    /** Lines from other devices this phone keeps but can't run, for "Not on this device" under Rules. */
    fun foreignLines(ctx: Context): List<String> = jsonList(p(ctx).getString("rulesForeign", null))

    /**
     * "Lock everywhere": writes lock.json so every device locks until [until], and locks this phone now.
     * [done] gets a message on the main thread.
     */
    fun lockEverywhere(ctx: Context, until: Long, reason: String, done: (String) -> Unit) {
        val app = ctx.applicationContext
        val cfg = config(app) ?: return done("Set up sync in Settings > Sync first.")
        val lock = SuiteSync.Lock(java.util.UUID.randomUUID().toString(), deviceId(app), until, reason.take(200))
        applyLock(app, lock)
        Thread({
            val msg = try { writeFiles(cfg, mapOf(SuiteSync.LOCK_FILE to SuiteSync.lockJson(lock))); run(app); "Locked everywhere until " + SleepSchedule.formatClock(until, Clock.now(app)) + "." }
            catch (e: Exception) { "This phone is locked, but the gist couldn't be written: " + (e.message ?: "error").take(80) }
            main.post { done(msg) }
        }, "ffs-gist-lock").start()
    }

    /** What this phone tells the other devices about itself. */
    fun deviceState(ctx: Context): SuiteSync.Device {
        val s = Store.get(ctx)
        val now = Clock.now(ctx)
        val strictLock = s.sessions[Change.LOCK_SESSION]?.endAt ?: 0L
        val covered = maxOf(lockCoveredUntil(ctx), strictLock)
        val lockUntil = maxOf(p(ctx).getLong("lockUntil", 0L), strictLock)
        val locked = covered > now
        val down = try { SleepSchedule.status(s.schedules, now).active } catch (e: Throwable) { false }
        val svc = Watchdog.isServiceEnabled(ctx)
        val protection = when {
            !s.protection || !svc -> "off"
            !LockState.overlayGranted(ctx) || !LockState.usageGranted(ctx) || Watchdog.debuggingOn(ctx) -> "warn"
            else -> "ok"
        }
        val session = s.sessions.filterKeys { it != Change.LOCK_SESSION }.values.map { it.endAt }.filter { it > now }.maxOrNull()
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        return SuiteSync.Device(
            id = deviceId(ctx), name = deviceName(ctx), kind = "android", app = "Focus Filter Suite for Android $version", at = now,
            locked = locked, lockUntil = if (locked) maxOf(lockUntil, covered) else null,
            reason = if (locked) (p(ctx).getString("lockReason", "") ?: "") else "",
            downtime = down, protection = protection, focusSession = session, days = days(ctx, now)
        )
    }

    /** The last 7 days for the device file: focus minutes started, blocks shown, minutes on apps with a limit. */
    fun days(ctx: Context, now: Long): Map<String, SuiteSync.Day> = try {
        val dates = SuiteSync.lastWeek(Limits.dayKey(now))
        val blocked = BlockLog.summary(ctx, 7).perDay.toMap()
        val focus = ReportStore.minutesByDay(ctx)
        val limited = UsageStore.appMinutesByDay(ctx)
        dates.associateWith { d -> SuiteSync.Day((focus[d] ?: 0).coerceAtMost(1440), blocked[d] ?: 0, (limited[d] ?: 0).coerceAtMost(1440)) }
    } catch (e: Throwable) { emptyMap() }
}
