package com.autoflow.app.platform

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import androidx.core.content.ContextCompat
import com.autoflow.app.AutoFlowApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台服务：保活进程 + 轮询前台应用（应用切换触发器）。
 */
class AutoFlowService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastForeground: String? = null
    private var lastMusic = false
    private var weatherInFlight = false
    private var airInFlight = false
    private var calendarInFlight = false
    private var lastLocationOn: Boolean? = null
    private var lastDndOn: Boolean? = null
    private var lastRoaming: Boolean? = null
    private var lastA11y: Boolean? = null

    private var highFreqLastPoll = 0L
    private var calendarLastPoll = 0L
    private var dataLastPoll = 0L
    private var weatherLastPoll = 0L
    private var airLastPoll = 0L
    private var sysStateLastPoll = 0L
    private var roamingLastPoll = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 亮屏立即恢复高频轮询；灭屏后由自适应调度自动降频。
            wakePoller()
        }
    }

    /**
     * 自适应轮询：只有真正启用了对应触发器的能力才会被调度。
     * 原来固定每 3 秒唤醒并执行 8 个 poll，灭屏/空闲时耗电明显；
     * 现在按各触发器所需频率取最近到期时间，亮屏前台轮询 3s，灭屏降到 60s 以上。
     */
    private val poller = object : Runnable {
        override fun run() {
            val app = runCatching { AutoFlowApp.app() }.getOrNull()
            if (app == null) {
                handler.postDelayed(this, 30_000L)
                return
            }
            val types = app.store.macros.value.asSequence()
                .filter { it.enabled && !it.isBlock }
                .flatMap { it.triggers.asSequence() }
                .map { it.type }
                .toHashSet()
            fun active(vararg names: String) = names.any { it in types }

            val now = System.currentTimeMillis()
            val screenOn = runCatching {
                getSystemService(PowerManager::class.java)?.isInteractive != false
            }.getOrDefault(true)
            var nextAt = Long.MAX_VALUE

            fun runIfDue(
                enabled: Boolean,
                intervalMs: Long,
                last: Long,
                block: () -> Unit,
            ): Long {
                if (!enabled) return Long.MAX_VALUE
                val dueAt = if (last == 0L) now else last + intervalMs
                if (now >= dueAt) {
                    runCatching(block)
                    return now + intervalMs
                }
                return dueAt
            }

            val highFreq = active(
                "appForeground", "appLeftForeground", "musicActive", "mediaPlaybackChanged",
            )
            if (highFreq && screenOn) {
                nextAt = minOf(nextAt, runIfDue(true, 3_000L, highFreqLastPoll) {
                    pollForeground()
                    pollMusic()
                })
                if (highFreqLastPoll == 0L || now - highFreqLastPoll >= 3_000L) highFreqLastPoll = now
            } else if (highFreq) {
                // 灭屏时不做 3 秒级前台应用/音乐轮询，屏幕亮起由 screenReceiver 立即唤醒。
                nextAt = minOf(nextAt, now + 60_000L)
            }

            val calendarActive = active("calendarEvent")
            nextAt = minOf(nextAt, runIfDue(calendarActive, 30_000L, calendarLastPoll) { pollCalendar() })
            if (calendarActive && (calendarLastPoll == 0L || now - calendarLastPoll >= 30_000L)) {
                calendarLastPoll = now
            }

            val dataActive = active("dataUsed")
            nextAt = minOf(nextAt, runIfDue(dataActive, 300_000L, dataLastPoll) { pollDataUsed() })
            if (dataActive && (dataLastPoll == 0L || now - dataLastPoll >= 300_000L)) dataLastPoll = now

            val weatherActive = active("weatherChange", "weatherRain", "uvIndexHigh")
            nextAt = minOf(nextAt, runIfDue(weatherActive, 900_000L, weatherLastPoll) { pollWeather() })
            if (weatherActive && (weatherLastPoll == 0L || now - weatherLastPoll >= 900_000L)) {
                weatherLastPoll = now
            }

            val airActive = active("airQuality")
            nextAt = minOf(nextAt, runIfDue(airActive, 1_800_000L, airLastPoll) { pollAirQuality() })
            if (airActive && (airLastPoll == 0L || now - airLastPoll >= 1_800_000L)) airLastPoll = now

            val systemActive = active("locationServiceChange", "dndChange", "accessibilityStateChanged")
            nextAt = minOf(nextAt, runIfDue(systemActive, 30_000L, sysStateLastPoll) { pollSystemStates() })
            if (systemActive && (sysStateLastPoll == 0L || now - sysStateLastPoll >= 30_000L)) {
                sysStateLastPoll = now
            }

            val roamingActive = active("roamingChanged")
            nextAt = minOf(nextAt, runIfDue(roamingActive, 30_000L, roamingLastPoll) { pollRoaming() })
            if (roamingActive && (roamingLastPoll == 0L || now - roamingLastPoll >= 30_000L)) {
                roamingLastPoll = now
            }
            if (nextAt == Long.MAX_VALUE) nextAt = now + 300_000L

            val maxSleep = when {
                highFreq && screenOn -> 3_000L
                highFreq || calendarActive || systemActive || roamingActive -> 60_000L
                dataActive -> 300_000L
                weatherActive -> 900_000L
                airActive -> 1_800_000L
                else -> 300_000L
            }
            val delay = (nextAt - now).coerceIn(250L, maxSleep)
            handler.postDelayed(this, delay)
        }
    }

    private fun wakePoller() {
        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    override fun onCreate() {
        super.onCreate()
        serviceRunning = true
        createChannel()
        if (!safeStartForeground()) {
            stopSelf()
            return
        }
        registerScreenReceiver()
        wakePoller()
    }

    private fun registerScreenReceiver() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenReceiver, filter)
            }
        }
    }

    /** 前台服务启动在 Android 12+ 可能被系统拒绝，失败时安静退出而不是崩溃。 */
    private fun safeStartForeground(): Boolean = try {
        startForeground(NOTIF_ID, buildNotification())
        true
    } catch (t: Throwable) {
        runCatching {
            android.util.Log.w("AutoFlow", "startForeground failed: ${t.message}")
        }
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!safeStartForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        wakePoller()
        return START_STICKY
    }

    override fun onDestroy() {
        serviceRunning = false
        handler.removeCallbacks(poller)
        runCatching { unregisterReceiver(screenReceiver) }
        ioScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, "AutoFlow 后台服务", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "保持自动化触发器在后台运行"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun hasUsageAccess(): Boolean = runCatching {
        val appOps = getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun pollForeground() {
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val watched = app.store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "appForeground" || it.type == "appLeftForeground" }
        }
        if (!watched || !hasUsageAccess()) return

        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 6000, now) ?: return
        val event = UsageEvents.Event()
        var latest: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val resumed = if (Build.VERSION.SDK_INT >= 29) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            if (resumed) latest = event.packageName
        }
        val pkg = latest ?: return
        if (pkg != lastForeground) {
            lastForeground = pkg
            app.triggers.onAppForeground(pkg)
        }
    }

    private fun pollCalendar() {
        val now = System.currentTimeMillis()
        if (calendarInFlight) return
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val calendarTriggers = app.store.macros.value
            .filter { it.enabled && !it.isBlock }
            .flatMap { it.triggers }
            .filter { it.type == "calendarEvent" }
        if (calendarTriggers.isEmpty()) return
        if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val maxAheadMinutes = calendarTriggers.maxOfOrNull {
            (it.params["minutes"]?.toIntOrNull() ?: 0).coerceIn(0, 7 * 24 * 60)
        } ?: 0
        val windowEnd = now + maxOf(5, maxAheadMinutes + 2) * 60_000L
        calendarInFlight = true
        ioScope.launch {
            try {
                val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
                    .appendPath(now.toString())
                    .appendPath(windowEnd.toString())
                    .build()
                val projection = arrayOf(
                    android.provider.CalendarContract.Instances.EVENT_ID,
                    android.provider.CalendarContract.Instances.BEGIN,
                )
                contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        app.triggers.onCalendarEvent(cursor.getLong(0), cursor.getLong(1))
                    }
                }
            } catch (_: Throwable) {
                // 权限被撤回或日历提供者异常：下个轮询周期再试。
            } finally {
                calendarInFlight = false
            }
        }
    }

    /** 流量累计（自开机，TrafficStats），5 分钟一次。 */
    private fun pollDataUsed() {
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val watched = app.store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "dataUsed" }
        }
        if (!watched) return
        val rx = android.net.TrafficStats.getTotalRxBytes()
        val tx = android.net.TrafficStats.getTotalTxBytes()
        val mb = ((rx + tx) / 1024L / 1024L).toInt()
        app.triggers.onDataUsed(mb)
    }

    /** 天气轮询（Open-Meteo 免费 API），15 分钟一次；坐标取第一个宏的参数。 */
    /**
     * 天气轮询（Open-Meteo 免费 API），15 分钟一次。
     * 支持多个不同坐标的宏；网络请求放在 IO 线程，绝不阻塞主线程。
     */
    private fun pollWeather() {
        if (weatherInFlight) return
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val coords = app.store.macros.value
            .filter { it.enabled && !it.isBlock }
            .flatMap { it.triggers }
            .filter { it.type == "weatherChange" || it.type == "weatherRain" || it.type == "uvIndexHigh" }
            .mapNotNull { t ->
                val lat = t.params["lat"]?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = t.params["lon"]?.toDoubleOrNull() ?: return@mapNotNull null
                lat to lon
            }
            .distinct()
        if (coords.isEmpty()) return
        weatherInFlight = true
        ioScope.launch {
            try {
                coords.forEach { (lat, lon) ->
                    runCatching {
                        val url = java.net.URL(
                            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,precipitation,uv_index",
                        )
                        val conn = url.openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 10_000
                        conn.readTimeout = 10_000
                        val text = conn.inputStream.use { it.readBytes().decodeToString() }
                        conn.disconnect()
                        val current = org.json.JSONObject(text).getJSONObject("current")
                        val temp = current.getDouble("temperature_2m")
                        val precip = current.optDouble("precipitation", 0.0)
                        val uv = current.optDouble("uv_index", 0.0)
                        app.triggers.onWeatherObservation(lat, lon, temp, precip, uv)
                    }.onFailure { app.logs.warn("AutoFlowService", "天气拉取失败($lat,$lon): ${it.message}") }
                }
            } finally {
                weatherInFlight = false
            }
        }
    }

    /** 空气质量轮询（Open-Meteo air-quality），30 分钟一次；按坐标分组并放到 IO 线程。 */
    private fun pollAirQuality() {
        if (airInFlight) return
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val coords = app.store.macros.value
            .filter { it.enabled && !it.isBlock }
            .flatMap { it.triggers }
            .filter { it.type == "airQuality" }
            .mapNotNull { t ->
                val lat = t.params["lat"]?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = t.params["lon"]?.toDoubleOrNull() ?: return@mapNotNull null
                lat to lon
            }
            .distinct()
        if (coords.isEmpty()) return
        airInFlight = true
        ioScope.launch {
            try {
                coords.forEach { (lat, lon) ->
                    runCatching {
                        val conn = java.net.URL(
                            "https://api.open-meteo.com/v1/air-quality?latitude=$lat&longitude=$lon&current=us_aqi",
                        ).openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 10_000
                        conn.readTimeout = 10_000
                        val text = conn.inputStream.use { it.readBytes().decodeToString() }
                        conn.disconnect()
                        val aqi = org.json.JSONObject(text).getJSONObject("current").getInt("us_aqi")
                        app.triggers.onAirQualityObservation(lat, lon, aqi)
                    }.onFailure { app.logs.warn("AutoFlowService", "空气质量拉取失败($lat,$lon): ${it.message}") }
                }
            } finally {
                airInFlight = false
            }
        }
    }

    /** 定位服务 / 勿扰模式 / 无障碍状态检查，由自适应调度每 30 秒调用。 */
    private fun pollSystemStates() {
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val macros = app.store.macros.value.filter { it.enabled }
        val watchedLoc = macros.any { m -> m.triggers.any { it.type == "locationServiceChange" } }
        val watchedDnd = macros.any { m -> m.triggers.any { it.type == "dndChange" } }
        val watchedA11y = macros.any { m -> m.triggers.any { it.type == "accessibilityStateChanged" } }
        if (!watchedLoc && !watchedDnd && !watchedA11y) return

        if (watchedLoc) {
            runCatching {
                val on = android.provider.Settings.Secure.getInt(
                    contentResolver, android.provider.Settings.Secure.LOCATION_MODE, 0,
                ) != 0
                if (lastLocationOn != null && on != lastLocationOn) {
                    app.triggers.onLocationServiceChange(on)
                }
                lastLocationOn = on
            }
        }
        if (watchedDnd) {
            runCatching {
                val filter = getSystemService(NotificationManager::class.java).currentInterruptionFilter
                val on = filter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL &&
                    filter != android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                if (lastDndOn != null && on != lastDndOn) {
                    app.triggers.onDndChange(on)
                }
                lastDndOn = on
            }
        }

        if (app.store.macros.value.any { m ->
                m.enabled && m.triggers.any { it.type == "accessibilityStateChanged" }
            }
        ) {
            runCatching {
                val on = AutoAccessibilityService.isEnabled(this@AutoFlowService) ||
                    AutoAccessibilityService.isConnected()
                if (lastA11y != null && on != lastA11y) {
                    app.triggers.onAccessibilityStateChange(on)
                }
                lastA11y = on
            }
        }
    }

    /** 漫游状态检查，由自适应调度每 30 秒调用。 */
    private fun pollRoaming() {
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val watched = app.store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "roamingChanged" }
        }
        if (!watched) return
        runCatching {
            val on = getSystemService(android.telephony.TelephonyManager::class.java)?.isNetworkRoaming == true
            if (lastRoaming != null && on != lastRoaming) {
                app.triggers.onRoamingChange(on)
            }
            lastRoaming = on
        }
    }

    private fun pollMusic() {
        val app = runCatching { AutoFlowApp.app() }.getOrNull() ?: return
        val watched = app.store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "musicActive" || it.type == "mediaPlaybackChanged" }
        }
        if (!watched) return
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        val playing = am.isMusicActive
        if (playing && !lastMusic) app.triggers.onMusicActive()
        if (playing != lastMusic) app.triggers.onMediaPlaybackChanged(playing)
        lastMusic = playing
    }

    private fun buildNotification(): Notification {
        val enabled = runCatching {
            AutoFlowApp.app().store.macros.value.count { it.enabled && !it.isBlock }
        }.getOrDefault(0)

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, com.autoflow.app.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_SERVICE)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setSmallIcon(com.autoflow.app.R.drawable.ic_notification)
            .setContentTitle("AutoFlow 正在后台运行")
            .setContentText("$enabled 个宏已启用 · 自适应轮询守护中")
            .setContentIntent(openApp)
            .setShowWhen(false)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setPriority(Notification.PRIORITY_LOW)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_SERVICE = "autoflow_service"
        private const val NOTIF_ID = 1001

        @Volatile
        private var serviceRunning = false

        fun start(context: Context) {
            // Android 13+ 未授予通知权限时，前台服务仍可运行（通知栏不展示，任务管理器可见）；
            // 不能因此放弃启动，否则应用切换/音乐/天气等轮询触发器会全部失效。
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, AutoFlowService::class.java))
            }
        }

        /** 宏配置变化后唤醒已运行中的调度器；未启动时交由 Activity/Boot 启动，避免冷启动阶段额外拉起 FGS。 */
        fun wake(context: Context) {
            if (!serviceRunning) return
            runCatching {
                context.startService(Intent(context, AutoFlowService::class.java))
            }
        }
    }
}
