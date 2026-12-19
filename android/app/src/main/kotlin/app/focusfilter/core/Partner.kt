package app.focusfilter.core

/**
 * Partner approval from any device (SUITE-SPEC §10). A waiting change that needs the partner is written to the gist's
 * `requests.json` (`[{"id","from","change","at"}]`). A partner code typed on any of the user's devices that is valid there
 * approves it: that device writes `{"id","by","at","step","proof"}` to `approvals.json`. The device that asked accepts an
 * approval only if the request is still its own waiting change, the code's time step is later than any it has used, and the
 * proof checks out against its own partner key.
 *
 * Codes are never written: [proof] is HMAC-SHA256 under the partner key of "ffs-approval|1|ID|STEP|CODE", so it can only be
 * made by someone who has the key (the partner's authenticator, or a device that was given the same key). Anyone who can
 * write to the gist (the user) can't forge one, and an approval for one request can't be used for another (the id is in it)
 * or twice (its step is used up).
 */
object Partner {
    const val REQUESTS = "requests.json"
    const val APPROVALS = "approvals.json"
    /** How long an approval's step may be behind the clock when it is read: sync runs every few minutes. */
    const val MAX_AGE_MS = 7L * 86_400_000L
    const val MAX_ITEMS = 200

    data class Request(val id: String, val from: String, val change: String, val at: Long)
    data class Approval(val id: String, val by: String, val at: Long, val step: Long, val proof: String)

    /** The id another device sees for this phone's waiting change: device id and the change's own id. */
    fun requestId(deviceId: String, pendingId: String) = "$deviceId:$pendingId"

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun proof(secret: String, id: String, step: Long): String? {
        val key = Totp.decode(secret) ?: return null
        if (key.isEmpty()) return null
        val code = Totp.code(key, step)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        return hex(mac.doFinal("ffs-approval|1|$id|$step|$code".toByteArray(Charsets.UTF_8)))
    }

    /** On the device where the partner types [code]: an approval for request [id], or null when the code isn't valid here. */
    fun approve(secret: String, code: String, id: String, by: String, now: Long, lastStep: Long): Approval? {
        val step = Totp.acceptStep(secret, code, now, lastStep) ?: return null
        val p = proof(secret, id, step) ?: return null
        return Approval(id, by, now, step, p)
    }

    /**
     * On the device that asked: the step to record if [a] approves one of [mine] (this phone's waiting request ids), or null.
     * Refused: an unknown or someone else's request, a step already used ([lastStep]) or from the future, an old one, or a
     * proof that doesn't match this phone's partner key.
     */
    fun accept(secret: String, a: Approval, mine: Set<String>, lastStep: Long, now: Long): Long? {
        if (secret.isEmpty() || a.id !in mine) return null
        val cur = now / 1000 / Totp.STEP_SECONDS
        if (a.step <= lastStep || a.step > cur + 1) return null
        if ((cur - a.step) * Totp.STEP_SECONDS * 1000 > MAX_AGE_MS) return null
        val want = proof(secret, a.id, a.step) ?: return null
        if (!java.security.MessageDigest.isEqual(want.toByteArray(), a.proof.lowercase().toByteArray())) return null
        return a.step
    }

    private fun iso(ms: Long) = java.time.Instant.ofEpochMilli(ms).toString()
    private fun time(v: Any?): Long? = when (v) {
        is Number -> v.toLong()
        is String -> try { java.time.Instant.parse(v).toEpochMilli() } catch (e: Exception) { null }
        else -> null
    }
    private fun list(text: String?): List<Map<*, *>> {
        if (text.isNullOrBlank()) return emptyList()
        return when (val v = try { Json.parse(text) } catch (e: Exception) { null }) {
            is List<*> -> v.filterIsInstance<Map<*, *>>()
            is Map<*, *> -> (v["approvals"] as? List<*> ?: v["requests"] as? List<*>)?.filterIsInstance<Map<*, *>>() ?: listOf(v)
            else -> emptyList()
        }.take(MAX_ITEMS)
    }

    fun parseRequests(text: String?): List<Request> = list(text).mapNotNull { m ->
        val id = (m["id"] as? String)?.takeIf { it.length in 1..120 } ?: return@mapNotNull null
        Request(id, (m["from"] as? String ?: "").take(80), (m["change"] as? String ?: "").take(300), time(m["at"]) ?: 0L)
    }

    fun requestsJson(list: List<Request>): String =
        Json.stringify(list.map { linkedMapOf("id" to it.id, "from" to it.from, "change" to it.change, "at" to iso(it.at)) })

    fun parseApprovals(text: String?): List<Approval> = list(text).mapNotNull { m ->
        val id = (m["id"] as? String)?.takeIf { it.length in 1..120 } ?: return@mapNotNull null
        val step = (m["step"] as? Number)?.toLong() ?: (m["step"] as? String)?.toLongOrNull() ?: return@mapNotNull null
        val proof = (m["proof"] as? String)?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } } ?: return@mapNotNull null
        Approval(id, (m["by"] as? String ?: "").take(80), time(m["at"]) ?: 0L, step, proof)
    }

    fun approvalsJson(list: List<Approval>): String =
        Json.stringify(list.map { linkedMapOf("id" to it.id, "by" to it.by, "at" to iso(it.at), "step" to it.step, "proof" to it.proof) })

    /** requests.json after this device's turn: every other device's requests as they were, and this device's [mine] now. */
    fun mergeRequests(remote: List<Request>, deviceId: String, mine: List<Request>): List<Request> =
        (remote.filter { !it.id.startsWith("$deviceId:") } + mine).distinctBy { it.id }.take(MAX_ITEMS)

    /** approvals.json, tidied: only approvals for requests still in the file, or written in the last day, are kept. */
    fun pruneApprovals(list: List<Approval>, requestIds: Set<String>, now: Long): List<Approval> =
        list.filter { it.id in requestIds || now - it.at < 86_400_000L }.distinctBy { it.id to it.step }.takeLast(MAX_ITEMS)
}
