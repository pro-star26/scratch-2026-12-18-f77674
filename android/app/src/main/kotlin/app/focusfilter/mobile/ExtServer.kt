package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.ExtGuard
import app.focusfilter.core.Groups
import app.focusfilter.core.Json
import app.focusfilter.core.SharedRules
import app.focusfilter.core.Totp
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * A tiny web server on the phone's own loopback address (127.0.0.1), for the Focus Filter extension in Firefox:
 *   POST /heartbeat  the extension says it is running (and whether it is allowed in private windows)
 *   PUT  /rules      the extension hands over its rules file (focus-rules v1); a looser one waits the commands delay
 *   GET  /rules      the committed copy, so a reinstalled extension gets everything back
 * Every call needs the pairing token (shown in Status) in X-Focus-Token. Nothing here is reachable from outside the phone.
 */
object ExtServer {
    private const val PREFS = "focus_ext"
    private val PORTS = 47831..47835
    private const val MAX_BODY = 200_000
    private const val READ_TIMEOUT_MS = 5_000
    /** A whole request must arrive within this, so a slow sender can't hold a worker for long. */
    private const val REQUEST_DEADLINE_MS = 10_000L
    /**
     * A small fixed pool: at most 3 requests at once and 8 waiting; anything beyond is closed straight away.
     * The extension sends one heartbeat a minute, so this is plenty, and a flood of connections can't exhaust threads.
     */
    private val pool = java.util.concurrent.ThreadPoolExecutor(
        3, 3, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(8),
        { r -> Thread(r, "focus-ext-worker").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile var port = 0
        private set
    val beats = ConcurrentHashMap<String, ExtGuard.Beat>()
    private var fgPkg: String? = null
    private var fgSince = 0L

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun token(ctx: Context): String {
        val pr = p(ctx)
        pr.getString("token", null)?.let { return it }
        val t = Totp.newSecret()
        pr.edit().putString("token", t).apply()
        return t
    }

    /** Called every look: when [pkg] came to the front (used for the short grace a woken browser gets). */
    @Synchronized fun noteForeground(pkg: String, now: Long) { if (pkg != fgPkg) { fgPkg = pkg; fgSince = now } }

    @Synchronized fun allowed(pkg: String, now: Long): Boolean = ExtGuard.ok(beats, pkg, now, if (pkg == fgPkg) fgSince else now, installed)

    /** The protected browsers (Firefox and Edge, every channel) installed now; looked up at most once a minute. */
    @Volatile var installed: Set<String> = emptySet()
        private set
    @Volatile private var installedAt = Long.MIN_VALUE / 2
    fun refreshInstalled(ctx: Context, force: Boolean = false) {
        val t = android.os.SystemClock.elapsedRealtime()
        if (!force && t - installedAt in 0 until 60_000L) return
        installedAt = t
        val pm = ctx.packageManager
        installed = ExtGuard.known.map { it.pkg }.filter { pkg ->
            try { pm.getApplicationInfo(pkg, 0).enabled } catch (e: Exception) { false }
        }.toSet()
    }

    private val fix = ExtGuard.FixWindow()
    /** [allowed], or a short window to put the extension right (re-enable, reinstall, allow private windows). */
    @Synchronized fun allowedOrFixing(pkg: String, now: Long): Boolean {
        if (allowed(pkg, now)) return true
        // A browser that can never pass (Chrome, an unprotected one) gets no fix window: there is nothing to fix inside it.
        if (!ExtGuard.isProtected(pkg)) return false
        return fix.allow(pkg, now)
    }

    fun committedAt(ctx: Context): Long = p(ctx).getLong("committedAt", 0L)
    fun hasPending(ctx: Context): Boolean = p(ctx).getString("pending", null) != null

    @Synchronized fun start(ctx: Context) {
        if (server != null) return
        val app = ctx.applicationContext
        for (port in PORTS) {
            try {
                val ss = ServerSocket(port, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                server = ss; this.port = port
                val t = Thread({
                    while (!ss.isClosed) {
                        try {
                            val s = ss.accept()
                            try { s.soTimeout = READ_TIMEOUT_MS; pool.execute { try { handle(app, s) } catch (e: Throwable) { try { s.close() } catch (x: Exception) { } } } }
                            catch (e: java.util.concurrent.RejectedExecutionException) { try { s.close() } catch (e2: Exception) { } }
                        } catch (e: Throwable) { if (ss.isClosed) break; try { Thread.sleep(200) } catch (x: InterruptedException) { } }
                    }
                }, "focus-ext-server")
                acceptThread = t
                t.start()
                return
            } catch (e: Exception) { /* port taken: try the next */ }
        }
    }

    @Synchronized fun stop() { try { server?.close() } catch (e: Exception) { }; server = null; acceptThread = null; port = 0 }

    /** While the service runs, the server must be listening: if its socket closed or its thread ended, start it again. */
    @Synchronized fun ensure(ctx: Context) {
        if (GuardService.instance == null) return
        val ss = server
        if (ss != null && !ss.isClosed && acceptThread?.isAlive == true) return
        stop()
        start(ctx)
    }

    private fun readRequest(s: Socket): Triple<String, Map<String, String>, ByteArray>? {
        val inp = java.io.BufferedInputStream(s.getInputStream())
        val deadline = System.nanoTime() + REQUEST_DEADLINE_MS * 1_000_000
        fun late() = System.nanoTime() > deadline
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (head.size() < 8192) {
            if (late()) return null
            val b = inp.read(); if (b < 0) return null
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0d0a0d0a) break
        }
        if (last4 != 0x0d0a0d0a) return null
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val reqLine = lines.firstOrNull() ?: return null
        val hdr = HashMap<String, String>()
        if (lines.size > 40) return null
        for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) hdr[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        val len = hdr["content-length"]?.toIntOrNull() ?: 0
        if (len < 0 || len > MAX_BODY) return null
        val body = ByteArray(len); var got = 0
        while (got < len) { if (late()) return null; val n = inp.read(body, got, len - got); if (n < 0) return null; got += n }
        return Triple(reqLine, hdr, body)
    }

    private fun reply(s: Socket, code: Int, json: String) {
        val text = when (code) { 200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"; else -> "Error" }
        val b = json.toByteArray(Charsets.UTF_8)
        val out = s.getOutputStream()
        out.write(("HTTP/1.1 $code $text\r\nContent-Type: application/json\r\nContent-Length: ${if (code == 204) 0 else b.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\nAccess-Control-Allow-Headers: X-Focus-Token, Content-Type\r\nAccess-Control-Allow-Methods: GET, POST, PUT, OPTIONS\r\nConnection: close\r\n\r\n").toByteArray())
        if (code != 204) out.write(b)
        out.flush()
    }

    private fun handle(ctx: Context, s: Socket) {
        try {
            s.soTimeout = READ_TIMEOUT_MS
            val (reqLine, hdr, body) = readRequest(s) ?: return reply(s, 400, "{\"ok\":false}")
            val parts = reqLine.split(' ')
            val method = parts.getOrNull(0) ?: ""; val path = (parts.getOrNull(1) ?: "").substringBefore('?')
            if (method == "OPTIONS") return reply(s, 204, "")
            // Only requests addressed to the loopback name are served (a web page can't reach this through a rebound host name).
            val host = (hdr["host"] ?: "").lowercase()
            if (!(host.startsWith("127.0.0.1") || host.startsWith("localhost"))) return reply(s, 400, "{\"ok\":false}")
            val given = hdr["x-focus-token"] ?: ""
            if (!java.security.MessageDigest.isEqual(given.toByteArray(), token(ctx).toByteArray())) return reply(s, 401, "{\"ok\":false,\"error\":\"token\"}")
            val now = Clock.now()
            when {
                method == "POST" && path == "/heartbeat" -> {
                    val m = try { Json.parse(body.toString(Charsets.UTF_8)) as? Map<*, *> } catch (e: Exception) { null } ?: return reply(s, 400, "{\"ok\":false}")
                    val ch = ExtGuard.channelOf((m["browserVersion"] as? String ?: "").take(40), (hdr["user-agent"] ?: "").take(300))
                    beats[ch] = ExtGuard.Beat(now, m["privateAllowed"] == true, (m["extVersion"] as? String ?: "").take(20))
                    GuardService.instance?.nudge()
                    reply(s, 200, "{\"ok\":true,\"channel\":\"$ch\",\"time\":$now}")
                }
                (method == "PUT" || method == "POST") && path == "/rules" -> {
                    val text = body.toString(Charsets.UTF_8)
                    if (SharedRules.parse(text).error != null) return reply(s, 400, "{\"ok\":false,\"error\":\"not a focus-rules file\"}")
                    val pr = p(ctx)
                    val st = SharedRules.Snapshot(pr.getString("committed", null), pr.getString("pending", null), pr.getLong("due", 0L))
                    val delay = Store.get(ctx).delaySeconds(Groups.RULES)
                    val nx = SharedRules.onPut(st, text, now, delay)
                    pr.edit().apply {
                        if (nx.committed != st.committed) putLong("committedAt", now)
                        if (nx.committed != null) putString("committed", nx.committed) else remove("committed")
                        if (nx.pending != null) putString("pending", nx.pending) else remove("pending")
                        putLong("due", nx.due)
                    }.apply()
                    reply(s, 200, "{\"ok\":true,\"committed\":${nx.committed == text},\"dueAt\":${if (nx.pending != null) nx.due else 0}}")
                }
                method == "GET" && path == "/rules" -> {
                    val c = p(ctx).getString("committed", null)
                    if (c == null) reply(s, 404, "{\"ok\":false,\"error\":\"none stored\"}") else reply(s, 200, c)
                }
                else -> reply(s, 404, "{\"ok\":false}")
            }
        } catch (e: Exception) {
            try { reply(s, 400, "{\"ok\":false}") } catch (e2: Exception) { }
        } finally { try { s.close() } catch (e: Exception) { } }
    }
}
