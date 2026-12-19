package app.focusfilter.mobile

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import app.focusfilter.core.Env
import app.focusfilter.core.Groups
import app.focusfilter.core.Settings

/**
 * Tells the rules where the phone is: the Wi-Fi network name and the last position, for `wifi "name"` and
 * `near lat,lon 200m` conditions. Only does anything while a written command uses one of them.
 * Needs location access ("all the time" for it to work in the background).
 */
object PlaceProbe {
    private var lastRun = 0L
    private var lastFix = 0L
    private var listener: LocationListener? = null

    private fun uses(s: Settings, re: Regex): Boolean = s.rules.any { l -> val t = l.trim().lowercase(); !t.startsWith("#") && re.containsMatchIn(t) }
    private val placeRe = Regex("\\b(wifi|near)\\s")
    private val calRe = Regex("\\bcalendar\\b")
    private val btRe = Regex("\\b(bluetooth|driving)\\b")
    private val miscRe = Regex("\\b(charging|driving)\\b")

    fun placeNeeded(s: Settings) = uses(s, placeRe)
    fun calendarNeeded(s: Settings) = uses(s, calRe)
    fun bluetoothNeeded(s: Settings) = uses(s, btRe)
    fun needed(s: Settings): Boolean = placeNeeded(s) || calendarNeeded(s) || bluetoothNeeded(s) || uses(s, miscRe)

    private fun has(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    /** What is stopping place conditions from working, or null if nothing is. */
    fun missing(ctx: Context, s: Settings): String? {
        if (calendarNeeded(s) && !has(ctx, Manifest.permission.READ_CALENDAR)) return "Calendar access is off, so calendar conditions never match"
        if (Build.VERSION.SDK_INT >= 31 && bluetoothNeeded(s) && !has(ctx, Manifest.permission.BLUETOOTH_CONNECT)) return "Nearby devices access is off, so bluetooth and driving conditions can't see your car"
        if (!placeNeeded(s)) return null
        if (!has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)) return "Location access is off, so wifi and near conditions never match"
        if (Build.VERSION.SDK_INT >= 29 && !has(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) return "Location is only allowed while this app is open: choose Allow all the time"
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val on = try { if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else true } catch (e: Exception) { true }
        if (!on) return "Location is switched off on the phone, so wifi and near conditions never match"
        return null
    }

    /** Asks for the next permission that is missing, or opens the right settings page. */
    fun fix(activity: android.app.Activity, s: Settings) {
        when {
            calendarNeeded(s) && !has(activity, Manifest.permission.READ_CALENDAR) -> activity.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 72)
            Build.VERSION.SDK_INT >= 31 && bluetoothNeeded(s) && !has(activity, Manifest.permission.BLUETOOTH_CONNECT) -> activity.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 73)
            !placeNeeded(s) -> {}
            !has(activity, Manifest.permission.ACCESS_FINE_LOCATION) ->
                activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 71)
            Build.VERSION.SDK_INT >= 29 && !has(activity, Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> {
                android.widget.Toast.makeText(activity, "Open Permissions, then Location, then Allow all the time", android.widget.Toast.LENGTH_LONG).show()
                activity.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + activity.packageName)))
            }
            else -> activity.startActivity(Intent(AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
    }

    private var restored = false
    private var saved: Env.Confirmed? = null

    /** Refreshes [Env] at most every 20 seconds, and keeps the confirmed place (see [Env]) across restarts. */
    fun update(ctx: Context, s: Settings) {
        val t = android.os.SystemClock.elapsedRealtime()
        synchronized(this) { if (t - lastRun < 20_000L) return; lastRun = t }
        if (!needed(s)) { Env.reset(); return }
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("focus_filter_place", Context.MODE_PRIVATE)
        if (!restored) {
            restored = true
            if (prefs.contains("known")) Env.restore(Env.Confirmed(prefs.getString("wifi", null)?.takeIf { it.isNotEmpty() }, prefs.getBoolean("known", false), prefs.getString("lat", "0")?.toDoubleOrNull() ?: 0.0, prefs.getString("lon", "0")?.toDoubleOrNull() ?: 0.0,
                (prefs.getString("bt", "") ?: "").split('\u0001').filter { it.isNotEmpty() }.toSet(), prefs.getBoolean("charging", false), prefs.getBoolean("driving", false), (prefs.getString("ev", "") ?: "").split('\u0001').filter { it.isNotEmpty() }.toSet()))
        }
        refresh(app)
        refreshExtras(app, s)
        Env.observe(Clock.now(), s.delaySeconds(Groups.RULES) * 1000L)
        val c = Env.confirmed
        if (c != null && c != saved) {
            saved = c
            prefs.edit().putString("bt", c.bluetooth.joinToString("\u0001")).putBoolean("charging", c.charging).putBoolean("driving", c.driving).putString("ev", c.events.joinToString("\u0001")).putString("wifi", c.wifi ?: "").putBoolean("known", c.known).putString("lat", c.lat.toString()).putString("lon", c.lon.toString()).apply()
        }
    }

    /** Charging, car mode / car kit, connected Bluetooth audio devices, and the calendar events on now. */
    private fun refreshExtras(app: Context, s: Settings) {
        try {
            val bat = app.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            Env.charging = (bat?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        } catch (e: Throwable) { Env.charging = false }
        val names = HashSet<String>()
        var car = false
        try {
            val ui = app.getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager
            car = ui.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_CAR
        } catch (e: Throwable) { }
        try {
            if (bluetoothNeeded(s) && (Build.VERSION.SDK_INT < 31 || has(app, Manifest.permission.BLUETOOTH_CONNECT))) {
                val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                val out = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).filter {
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= 31 && it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
                for (d in out) d.productName?.toString()?.lowercase()?.takeIf { it.isNotBlank() }?.let { names.add(it) }
                // A paired device whose class says "car audio" or "hands-free" and that is connected now means a car.
                @Suppress("DEPRECATION") val ad = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
                val bonded = try { ad?.bondedDevices ?: emptySet() } catch (e: SecurityException) { emptySet() }
                for (b in bonded) {
                    val n = b.name?.lowercase() ?: continue
                    if (n !in names) continue
                    val dc = b.bluetoothClass?.deviceClass
                    if (dc == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO || dc == android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE) car = true
                }
            }
        } catch (e: Throwable) { }
        Env.bluetooth = names
        Env.driving = car
        val evs = HashSet<String>()
        val ends = HashMap<String, Long>()
        try {
            if (calendarNeeded(s) && has(app, Manifest.permission.READ_CALENDAR)) {
                val now = System.currentTimeMillis()
                val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(now.toString()).appendPath((now + 1).toString()).build()
                app.contentResolver.query(uri, arrayOf(android.provider.CalendarContract.Instances.TITLE, android.provider.CalendarContract.Instances.ALL_DAY, android.provider.CalendarContract.Instances.END), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getInt(1) != 0) continue
                        val t = (c.getString(0) ?: "").lowercase()
                        evs.add(t)
                        val e = c.getLong(2)
                        if (e > (ends[t] ?: 0L)) ends[t] = e
                    }
                }
            }
        } catch (e: Throwable) { }
        Env.events = evs
        Env.eventEnds = ends
    }

    private fun refresh(app: Context) {
        val t = android.os.SystemClock.elapsedRealtime()
        try {
            if (has(app, Manifest.permission.ACCESS_FINE_LOCATION)) {
                val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION") val info = wm.connectionInfo
                val ssid = info?.ssid?.removeSurrounding("\"")
                Env.wifi = if (info == null || info.networkId == -1 || ssid.isNullOrBlank() || ssid == "<unknown ssid>") null else ssid
            } else Env.wifi = null
        } catch (e: Throwable) { Env.wifi = null }
        try {
            if (!has(app, Manifest.permission.ACCESS_FINE_LOCATION)) return
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (listener == null) {
                val l = object : LocationListener {
                    override fun onLocationChanged(loc: Location) { Env.lat = loc.latitude; Env.lon = loc.longitude; Env.locAt = Clock.now() }
                }
                listener = l
                try { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 120_000L, 0f, l) } catch (e: Throwable) { listener = null }
            }
            val best = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Throwable) { null } }
                .maxByOrNull { it.time }
            if (best != null) {
                val age = (System.currentTimeMillis() - best.time).coerceAtLeast(0L)
                val at = Clock.now() - age
                if (at > Env.locAt) { Env.lat = best.latitude; Env.lon = best.longitude; Env.locAt = at }
            }
            // Ask for a fresh fix now and then, since the last known one can be old.
            if (Build.VERSION.SDK_INT >= 30 && t - lastFix > 5 * 60_000L && Clock.now() - Env.locAt > 5 * 60_000L) {
                lastFix = t
                try {
                    lm.getCurrentLocation(LocationManager.NETWORK_PROVIDER, null, app.mainExecutor) { loc ->
                        if (loc != null) { Env.lat = loc.latitude; Env.lon = loc.longitude; Env.locAt = Clock.now() }
                    }
                } catch (e: Throwable) { }
            }
        } catch (e: Throwable) { }
    }
}
