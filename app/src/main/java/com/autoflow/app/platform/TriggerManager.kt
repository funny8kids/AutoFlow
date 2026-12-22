package com.autoflow.app.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Telephony
import android.telephony.TelephonyManager
import com.autoflow.app.AutoFlowApp
import com.autoflow.app.core.Macro
import com.autoflow.app.core.MacroEngine
import com.autoflow.app.core.MacroStore
import com.autoflow.app.core.TriggerSpec
import java.util.Calendar
import kotlin.math.sqrt

/**
 * 触发器管理：把宏里声明的触发器翻译成系统监听（闹钟 / 广播 / 传感器 / 通知服务）。
 */
class TriggerManager(
    private val app: AutoFlowApp,
    private val store: MacroStore,
    private val engine: MacroEngine,
) {
    private var batteryReceiver: BroadcastReceiver? = null
    private var connectivityReceiver: BroadcastReceiver? = null
    private var mediaReceiver: BroadcastReceiver? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var btReceiver: BroadcastReceiver? = null
    private var tickReceiver: BroadcastReceiver? = null
    private var wifiScanReceiver: BroadcastReceiver? = null
    private var genericReceiver: BroadcastReceiver? = null
    private var genericActions: Set<String> = emptySet()
    private var btProfileReceiver: BroadcastReceiver? = null
    private var wifiSignalReceiver: BroadcastReceiver? = null
    private var smsObserver: android.database.ContentObserver? = null
    private var brightnessObserver: android.database.ContentObserver? = null
    private var volumeObserver: android.database.ContentObserver? = null
    private var ringerReceiver: BroadcastReceiver? = null
    private var lastHour = -1
    private var lastSsid: String? = null
    private var lastVpn = false
    private var lastForegroundPkg: String? = null
    private var lastOnline: Boolean? = null
    private var lastWifi: Boolean? = null
    private var lastCellular: Boolean? = null
    private var lastPlugged = Int.MIN_VALUE
    private var lastBatteryPct = -1
    private val sunFired = mutableSetOf<String>()
    private val moonFired = mutableSetOf<String>()
    private var locationListener: android.location.LocationListener? = null
    private var lastLocation: Pair<Double, Double>? = null
    private var callLogObserver: android.database.ContentObserver? = null
    private var mediaObservers: MutableList<android.database.ContentObserver> = mutableListOf()
    private var mmsObserver: android.database.ContentObserver? = null
    private var lastCallId: Long = -1
    private var lastBrightness = -1
    private var lastVolume = -1
    private val sensorManager by lazy { app.getSystemService(SensorManager::class.java) }
    private val sensors = HashMap<Int, SensorEventListener>()
    private var lastShakeAt = 0L
    private var proximityNear = false
    private var lastStepTotal = -1
    private val stepFired = mutableSetOf<String>()
    private var lastDataTotal = -1
    private val dataFired = mutableSetOf<String>()
    private val lightStates = HashMap<String, Boolean>()
    private val wifiSignalStates = HashMap<String, Boolean>()
    private val airQualityStates = HashMap<String, Boolean>()
    private val weatherLastTemp = HashMap<String, Double>()
    private val weatherRainStates = HashMap<String, Boolean>()
    private val weatherUvStates = HashMap<String, Boolean>()
    private val scheduledAlarms = HashMap<String, ScheduledAlarm>()
    private val locationAnchors = HashMap<String, Pair<Double, Double>>()
    private var alarmsInitialized = false

    private data class ScheduledAlarm(
        val signature: String,
        val macroId: String,
        val kind: String,
        val index: Int,
    )

    fun refresh() {
        val macros = store.macros.value.filter { !it.isBlock }
        scheduleAlarms(macros)
        ensureBattery(macros)
        ensureConnectivity(macros)
        ensureExtraReceivers(macros)
        ensureMoreReceivers(macros)
        ensureGenericBroadcast(macros)
        ensureSensors(macros)
        ensureLocation(macros)
        ensureCallLog(macros)
        ensureMediaObservers(macros)
        ensureMmsObserver(macros)
        app.logs.info("触发器", "已刷新：${macros.count { it.enabled }} 个启用宏")
        runCatching { AutoFlowService.wake(app) }
    }

    // ---------------- 通用分发 ----------------

    private fun dispatch(type: String, label: String, match: (TriggerSpec) -> Boolean = { true }) {
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            if (macro.triggers.any { it.type == type && match(it) }) {
                engine.runWith(macro, type, label)
            }
        }
    }

    // ---------------- 闹钟 ----------------

    private fun scheduleAlarms(macros: List<Macro>) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return

        if (!alarmsInitialized) {
            // 进程重启后，系统中可能残留旧版本或已删除触发器的闹钟；首轮刷新时先清理。
            macros.forEach { macro ->
                listOf("interval", "timeOfDay").forEach { kind ->
                    runCatching { am.cancel(legacyPending(macro.id, kind)) }
                    for (i in 0 until (macro.triggers.size + 4)) {
                        runCatching { am.cancel(pending(macro.id, kind, i)) }
                    }
                }
            }
            alarmsInitialized = true
        }

        val wanted = HashMap<String, ScheduledAlarm>()
        macros.filter { it.enabled }.forEach { macro ->
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "interval" && trigger.type != "timeOfDay") return@forEachIndexed
                val key = alarmKey(macro.id, trigger.type, index)
                val signature = trigger.type + ":" +
                    trigger.params.toSortedMap().entries.joinToString(",") { "${it.key}=${it.value}" }
                val desired = ScheduledAlarm(signature, macro.id, trigger.type, index)
                wanted[key] = desired
                if (scheduledAlarms[key]?.signature != signature) {
                    runCatching { am.cancel(pending(macro.id, trigger.type, index)) }
                    armAlarm(am, macro, trigger, index)
                    scheduledAlarms[key] = desired
                }
            }
        }

        // 删除/禁用宏或移除定时触发器后，取消遗留闹钟，避免后台空转耗电。
        val stale = scheduledAlarms.keys.filter { it !in wanted.keys }
        stale.forEach { key ->
            scheduledAlarms.remove(key)?.let { old ->
                runCatching { am.cancel(pending(old.macroId, old.kind, old.index)) }
            }
        }
    }

    private fun alarmKey(macroId: String, kind: String, index: Int) = "$macroId:$kind:$index"

    private fun armAlarm(am: AlarmManager, macro: Macro, trigger: TriggerSpec, index: Int) {
        val now = System.currentTimeMillis()
        val at = when (trigger.type) {
            "interval" -> {
                val minutes = (trigger.params["minutes"]?.toLongOrNull() ?: 15L).coerceIn(1L, 7L * 24L * 60L)
                now + minutes * 60_000L
            }
            "timeOfDay" -> {
                val hour = (trigger.params["hour"]?.toIntOrNull() ?: 8).coerceIn(0, 23)
                val minute = (trigger.params["minute"]?.toIntOrNull() ?: 0).coerceIn(0, 59)
                Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
                }.timeInMillis
            }
            else -> return
        }
        val pi = pending(macro.id, trigger.type, index)
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms() ->
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                else -> am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    private fun rescheduleAfterAlarmFire(macro: Macro, kind: String, index: Int) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val resolvedIndex = if (macro.triggers.getOrNull(index)?.type == kind) {
            index
        } else {
            macro.triggers.indexOfFirst { it.type == kind }
        }
        if (resolvedIndex < 0) return
        armAlarm(am, macro, macro.triggers[resolvedIndex], resolvedIndex)
    }

    private fun pending(macroId: String, kind: String, index: Int = 0): PendingIntent {
        val intent = Intent(app, SystemEventReceiver::class.java).apply {
            action = ACTION_ALARM
            putExtra(EXTRA_MACRO_ID, macroId)
            putExtra(EXTRA_KIND, kind)
            putExtra(EXTRA_TRIGGER_INDEX, index)
        }
        return PendingIntent.getBroadcast(
            app, (macroId + kind + "#" + index).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun legacyPending(macroId: String, kind: String): PendingIntent {
        val intent = Intent(app, SystemEventReceiver::class.java).apply {
            action = ACTION_ALARM
            putExtra(EXTRA_MACRO_ID, macroId)
            putExtra(EXTRA_KIND, kind)
        }
        return PendingIntent.getBroadcast(
            app, (macroId + kind).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // ---------------- 电量 / 温度 ----------------

    private fun ensureBattery(macros: List<Macro>) {
        val batteryTypes = setOf(
            "battery", "batteryTemp", "batteryFull", "chargingAc", "chargingUsb",
            "chargingWireless", "batteryVoltage", "batteryHealth",
        )
        val need = macros.any { m -> m.enabled && m.triggers.any { it.type in batteryTypes } }
        if (need && batteryReceiver == null) {
            batteryReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)

                    if (level >= 0 && scale > 0) {
                        val pct = level * 100 / scale
                        val previousPct = lastBatteryPct
                        lastBatteryPct = pct
                        if (pct >= 100 && previousPct in 0..99) dispatch("batteryFull", "电量已充满")
                        dispatch("battery", "电量 $pct%") { t ->
                            val threshold = t.params["level"]?.toIntOrNull() ?: 20
                            if ((t.params["direction"] ?: "below") == "below") {
                                pct <= threshold && (previousPct < 0 || previousPct > threshold)
                            } else {
                                pct >= threshold && (previousPct < 0 || previousPct < threshold)
                            }
                        }
                    }
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    if (plugged != lastPlugged) {
                        val hadPrevious = lastPlugged != Int.MIN_VALUE
                        lastPlugged = plugged
                        if (hadPrevious) {
                            when (plugged) {
                                BatteryManager.BATTERY_PLUGGED_AC -> dispatch("chargingAc", "接通交流电")
                                BatteryManager.BATTERY_PLUGGED_USB -> dispatch("chargingUsb", "接通 USB 电")
                                BatteryManager.BATTERY_PLUGGED_WIRELESS -> dispatch("chargingWireless", "无线充电")
                            }
                        }
                    }
                    val voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                    if (voltage > 0) {
                        dispatch("batteryVoltage", "电压 $voltage mV") { t ->
                            voltage <= (t.params["mv"]?.toIntOrNull() ?: 3600)
                        }
                    }
                    val health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)
                    if (health > 0 && health != BatteryManager.BATTERY_HEALTH_GOOD) {
                        dispatch("batteryHealth", "电池健康异常（$health）")
                    }
                    if (tempTenths != Int.MIN_VALUE) {
                        val celsius = tempTenths / 10.0
                        dispatch("batteryTemp", "电池 $celsius°C") { t ->
                            val threshold = t.params["celsius"]?.toDoubleOrNull() ?: 40.0
                            if ((t.params["direction"] ?: "above") == "above") celsius >= threshold else celsius <= threshold
                        }
                    }
                }
            }
            register(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } else if (!need) {
            batteryReceiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
            batteryReceiver = null
        }
    }

    // ---------------- 网络 / WiFi SSID ----------------

    private fun ensureConnectivity(macros: List<Macro>) {
        val networkTypes = setOf(
            "connectivity", "wifiSsid", "wifiSsidChanged", "wifiLost",
            "vpnConnected", "vpnDisconnected", "mobileDataConnected", "mobileDataDisconnected",
        )
        val need = macros.any { m -> m.enabled && m.triggers.any { it.type in networkTypes } }
        if (need && connectivityReceiver == null) {
            connectivityReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = handleNetwork()
            }
            register(connectivityReceiver, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION))
        } else if (!need) {
            connectivityReceiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
            connectivityReceiver = null
        }

        val needRssi = macros.any { m -> m.enabled && m.triggers.any { it.type == "wifiSignal" } }
        if (needRssi && wifiSignalReceiver == null) {
            wifiSignalReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val rssi = intent.getIntExtra(WifiManager.EXTRA_NEW_RSSI, Int.MIN_VALUE)
                    if (rssi != Int.MIN_VALUE) onWifiSignal(rssi)
                }
            }
            register(wifiSignalReceiver, IntentFilter(WifiManager.RSSI_CHANGED_ACTION))
        } else if (!needRssi) {
            wifiSignalReceiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
            wifiSignalReceiver = null
        }
    }

    private fun handleNetwork() {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val online = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val wifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true

        val previousOnline = lastOnline
        lastOnline = online
        if (previousOnline != null && previousOnline != online) {
            dispatch("connectivity", if (online) "网络可用" else "网络断开") { t ->
                (t.params["state"] ?: "online") == if (online) "online" else "offline"
            }
        }

        val previousCellular = lastCellular
        lastCellular = cellular
        if (previousCellular != null && previousCellular != cellular) {
            if (cellular) dispatch("mobileDataConnected", "移动数据已连接")
            else dispatch("mobileDataDisconnected", "移动数据断开")
        }

        val previousWifi = lastWifi
        lastWifi = wifi
        if (previousWifi == true && !wifi) dispatch("wifiLost", "WiFi 已断开")

        val vpn = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
        if (vpn != lastVpn) {
            lastVpn = vpn
            if (vpn) dispatch("vpnConnected", "VPN 已连接") else dispatch("vpnDisconnected", "VPN 已断开")
        }

        val ssid = currentSsid()
        if (ssid != null) {
            if (ssid != lastSsid) {
                lastSsid = ssid
                dispatch("wifiSsidChanged", "WiFi 切换到 $ssid")
                dispatch("wifiSsid", "WiFi $ssid") { t ->
                    t.params["ssid"].orEmpty().equals(ssid, ignoreCase = true)
                }
            }
        } else {
            lastSsid = null
        }
    }

    @Suppress("DEPRECATION")
    private fun currentSsid(): String? = runCatching {
        val wm = app.applicationContext.getSystemService(WifiManager::class.java)
        wm.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }.getOrNull()

    private fun networkAvailable(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    // ---------------- 媒体键 / USB ----------------

    private fun ensureExtraReceivers(macros: List<Macro>) {
        val needMedia = macros.any { m -> m.enabled && m.triggers.any { it.type == "mediaButton" } }
        if (needMedia && mediaReceiver == null) {
            mediaReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    dispatch("mediaButton", "媒体按键")
                }
            }
            register(mediaReceiver, IntentFilter(Intent.ACTION_MEDIA_BUTTON))
        } else if (!needMedia) {
            mediaReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            mediaReceiver = null
        }

        val needUsb = macros.any { m -> m.enabled && m.triggers.any { it.type == "usbConnected" } }
        if (needUsb && usbReceiver == null) {
            usbReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val connected = intent.getBooleanExtra("connected", false)
                    dispatch("usbConnected", if (connected) "USB 已连接" else "USB 已断开") { t ->
                        (t.params["state"] ?: "on") == if (connected) "on" else "off"
                    }
                }
            }
            register(usbReceiver, IntentFilter("android.hardware.usb.action.USB_STATE"))
        } else if (!needUsb) {
            usbReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            usbReceiver = null
        }
    }

    /** 通用广播触发器：按宏里填写的 Action 动态注册一个接收器。 */
    private fun ensureGenericBroadcast(macros: List<Macro>) {
        val wanted = macros.filter { it.enabled }
            .flatMap { m ->
                m.triggers.filter { it.type == "broadcast" }
                    .mapNotNull { it.params["action"]?.trim()?.takeIf { a -> a.isNotEmpty() } }
            }
            .toSet()

        if (wanted == genericActions && genericReceiver != null) return

        genericReceiver?.let { runCatching { app.unregisterReceiver(it) } }
        genericReceiver = null
        genericActions = wanted
        if (wanted.isEmpty()) return

        val filter = IntentFilter()
        wanted.forEach { filter.addAction(it) }
        genericReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action ?: return
                dispatch("broadcast", "广播 $action") { t -> t.params["action"] == action }
            }
        }
        register(genericReceiver, filter)
    }

    private fun ensureMoreReceivers(macros: List<Macro>) {
        val needBt = macros.any { m ->
            m.enabled && m.triggers.any { it.type == "bluetoothConnected" || it.type == "bluetoothDisconnected" }
        }
        if (needBt && btReceiver == null) {
            btReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED ->
                            dispatch("bluetoothConnected", "蓝牙已连接")
                        android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                            dispatch("bluetoothDisconnected", "蓝牙已断开")
                    }
                }
            }
            register(
                btReceiver,
                IntentFilter().apply {
                    addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
                    addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
                },
            )
        } else if (!needBt) {
            btReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            btReceiver = null
        }

        val needRinger = macros.any { m -> m.enabled && m.triggers.any { it.type == "ringerModeChanged" } }
        if (needRinger && ringerReceiver == null) {
            ringerReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val mode = app.getSystemService(android.media.AudioManager::class.java).ringerMode
                    val key = when (mode) {
                        android.media.AudioManager.RINGER_MODE_SILENT -> "silent"
                        android.media.AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                        else -> "normal"
                    }
                    dispatch("ringerModeChanged", "铃声模式: $key") { t ->
                        (t.params["mode"] ?: "normal") == key
                    }
                }
            }
            register(ringerReceiver, IntentFilter(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION))
        } else if (!needRinger) {
            ringerReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            ringerReceiver = null
        }

        val tickTypes = setOf("timeTick", "hourChanged", "sunriseSunset", "moonPhase")
        val needTick = macros.any { m -> m.enabled && m.triggers.any { it.type in tickTypes } }
        if (needTick && tickReceiver == null) {
            lastHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            tickReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    dispatch("timeTick", "每分钟")
                    checkSunTimes()
                    checkMoonPhase()
                    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                    if (hour != lastHour) {
                        lastHour = hour
                        dispatch("hourChanged", "整点 $hour 点")
                    }
                }
            }
            register(tickReceiver, IntentFilter(Intent.ACTION_TIME_TICK))
        } else if (!needTick) {
            tickReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            tickReceiver = null
        }

        val needScan = macros.any { m -> m.enabled && m.triggers.any { it.type == "wifiScanResults" } }
        if (needScan && wifiScanReceiver == null) {
            wifiScanReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) =
                    dispatch("wifiScanResults", "WiFi 扫描完成")
            }
            register(wifiScanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        } else if (!needScan) {
            wifiScanReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            wifiScanReceiver = null
        }

        val handler = android.os.Handler(android.os.Looper.getMainLooper())

        val needA2dp = macros.any { m -> m.enabled && m.triggers.any { it.type == "bluetoothA2dp" } }
        if (needA2dp && btProfileReceiver == null) {
            btProfileReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val state = intent.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1)
                    if (state == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                        dispatch("bluetoothA2dp", "蓝牙音频已连接")
                    }
                }
            }
            register(
                btProfileReceiver,
                IntentFilter("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED"),
            )
        } else if (!needA2dp) {
            btProfileReceiver?.let { runCatching { app.unregisterReceiver(it) } }
            btProfileReceiver = null
        }

        val needSmsSent = macros.any { m -> m.enabled && m.triggers.any { it.type == "smsSent" } }
        if (needSmsSent && smsObserver == null) {
            smsObserver = object : android.database.ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    dispatch("smsSent", "短信已发送")
                }
            }
            runCatching {
                app.contentResolver.registerContentObserver(
                    android.net.Uri.parse("content://sms/sent"),
                    true,
                    smsObserver!!,
                )
            }
        } else if (!needSmsSent) {
            smsObserver?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
            smsObserver = null
        }
        val needBrightness = macros.any {
            m -> m.enabled && m.triggers.any { it.type == "brightnessChanged" || it.type == "brightnessAt" }
        }
        if (needBrightness && brightnessObserver == null) {
            brightnessObserver = object : android.database.ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    val value = runCatching {
                        android.provider.Settings.System.getInt(
                            app.contentResolver,
                            android.provider.Settings.System.SCREEN_BRIGHTNESS,
                            -1,
                        )
                    }.getOrDefault(-1)
                    if (value != lastBrightness && value >= 0) {
                        lastBrightness = value
                        dispatch("brightnessChanged", "亮度 $value")
                        dispatch("brightnessAt", "亮度 $value") { t ->
                            value >= (t.params["level"]?.toIntOrNull() ?: 200)
                        }
                    }
                }
            }
            runCatching {
                app.contentResolver.registerContentObserver(
                    android.provider.Settings.System.getUriFor(
                        android.provider.Settings.System.SCREEN_BRIGHTNESS
                    ),
                    true,
                    brightnessObserver!!,
                )
            }
        } else if (!needBrightness) {
            brightnessObserver?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
            brightnessObserver = null
        }

        val needVolume = macros.any {
            m -> m.enabled && m.triggers.any { it.type == "volumeChanged" || it.type == "volumeAt" }
        }
        if (needVolume && volumeObserver == null) {
            volumeObserver = object : android.database.ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    val am = app.getSystemService(android.media.AudioManager::class.java)
                    val value = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    if (value != lastVolume) {
                        lastVolume = value
                        dispatch("volumeChanged", "音量 $value")
                        dispatch("volumeAt", "音量 $value") { t ->
                            value >= (t.params["level"]?.toIntOrNull() ?: 10)
                        }
                    }
                }
            }
            runCatching {
                app.contentResolver.registerContentObserver(
                    android.provider.Settings.System.CONTENT_URI,
                    true,
                    volumeObserver!!,
                )
                app.contentResolver.registerContentObserver(
                    android.provider.Settings.System.getUriFor("volume_music"),
                    true,
                    volumeObserver!!,
                )
            }
        } else if (!needVolume) {
            volumeObserver?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
            volumeObserver = null
        }
    }

    // ---------------- 传感器 ----------------

    private fun ensureSensors(macros: List<Macro>) {
        val needStepDetect = macros.any { m -> m.enabled && m.triggers.any { it.type == "stepDetected" } }
        if (needStepDetect) {
            registerSensor(android.hardware.Sensor.TYPE_STEP_DETECTOR) {
                dispatch("stepDetected", "走了一步")
            }
        } else unregisterSensor(android.hardware.Sensor.TYPE_STEP_DETECTOR)

        val needStepCount = macros.any { m -> m.enabled && m.triggers.any { it.type == "stepCounter" } }
        if (needStepCount) {
            registerSensor(android.hardware.Sensor.TYPE_STEP_COUNTER) { event ->
                handleStepCounter(event.values[0].toInt())
            }
        } else unregisterSensor(android.hardware.Sensor.TYPE_STEP_COUNTER)

        val needPressure = macros.any { m -> m.enabled && m.triggers.any { it.type == "pressureChange" } }
        if (needPressure) {
            registerSensor(android.hardware.Sensor.TYPE_PRESSURE) { event ->
                val hpa = event.values[0]
                dispatch("pressureChange", "气压 ${hpa.toInt()} hPa") { t ->
                    val threshold = t.params["hpa"]?.toFloatOrNull() ?: 1013f
                    if ((t.params["direction"] ?: "above") == "above") hpa >= threshold else hpa <= threshold
                }
            }
        } else unregisterSensor(android.hardware.Sensor.TYPE_PRESSURE)

        val needAmbient = macros.any { m -> m.enabled && m.triggers.any { it.type == "ambientTemp" } }
        if (needAmbient) {
            registerSensor(android.hardware.Sensor.TYPE_AMBIENT_TEMPERATURE) { event ->
                val celsius = event.values[0]
                dispatch("ambientTemp", "环境 ${celsius.toInt()} ℃") { t ->
                    val threshold = t.params["celsius"]?.toFloatOrNull() ?: 30f
                    if ((t.params["direction"] ?: "above") == "above") celsius >= threshold else celsius <= threshold
                }
            }
        } else unregisterSensor(android.hardware.Sensor.TYPE_AMBIENT_TEMPERATURE)

        val needShake = macros.any { m -> m.enabled && m.triggers.any { it.type == "shake" } }
        val needProximity = macros.any { m -> m.enabled && m.triggers.any { it.type == "proximity" } }
        val needLight = macros.any { m -> m.enabled && m.triggers.any { it.type == "lightLevel" } }

        if (needShake) registerSensor(Sensor.TYPE_ACCELEROMETER) { event ->
            val gx = event.values[0] / SensorManager.GRAVITY_EARTH
            val gy = event.values[1] / SensorManager.GRAVITY_EARTH
            val gz = event.values[2] / SensorManager.GRAVITY_EARTH
            val g = sqrt((gx * gx + gy * gy + gz * gz).toDouble())
            val now = System.currentTimeMillis()
            if (g > 2.0 && now - lastShakeAt > 1200) {
                lastShakeAt = now
                val strength = (((g - 2.0) / 0.4).toInt() + 1).coerceIn(1, 3)
                dispatch("shake", "摇晃设备") { t ->
                    (t.params["strength"]?.toIntOrNull() ?: 2).coerceIn(1, 3) <= strength
                }
            }
        } else unregisterSensor(Sensor.TYPE_ACCELEROMETER)

        if (needProximity) registerSensor(Sensor.TYPE_PROXIMITY) { event ->
            val max = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.maximumRange ?: 5f
            val near = event.values[0] < max
            if (near != proximityNear) {
                proximityNear = near
                dispatch("proximity", if (near) "接近" else "离开") { t ->
                    (t.params["state"] ?: "near") == if (near) "near" else "far"
                }
            }
        } else unregisterSensor(Sensor.TYPE_PROXIMITY)

        if (needLight) registerSensor(Sensor.TYPE_LIGHT) { event ->
            handleLightLevel(event.values[0])
        } else unregisterSensor(Sensor.TYPE_LIGHT)
    }

    /** 步数达标：同一阈值只触发一次，传感器重启（计数值回退）后重置。 */
    private fun handleStepCounter(total: Int) {
        if (total < lastStepTotal) stepFired.clear()
        lastStepTotal = total
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "stepCounter") return@forEachIndexed
                val target = trigger.params["steps"]?.toIntOrNull() ?: 5000
                val key = "${macro.id}:$index"
                if (total >= target && stepFired.add(key)) matched = true
            }
            if (matched) engine.runWith(macro, "stepCounter", "步数 $total")
        }
    }

    /** 光线阈值按「每条触发器」做边沿判断，支持任意阈值而不是固定 500 lux。 */
    private fun handleLightLevel(lux: Float) {
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "lightLevel") return@forEachIndexed
                val threshold = trigger.params["lux"]?.toFloatOrNull() ?: 500f
                val direction = trigger.params["direction"] ?: "above"
                val condition = if (direction == "above") lux >= threshold else lux <= threshold
                val key = "${macro.id}:$index:$threshold:$direction"
                val previous = lightStates[key]
                lightStates[key] = condition
                if (condition && previous != true) matched = true
            }
            if (matched) engine.runWith(macro, "lightLevel", "光线 ${lux.toInt()} lux")
        }
    }

    private fun registerSensor(type: Int, onEvent: (SensorEvent) -> Unit) {
        if (sensors.containsKey(type)) return
        val manager = sensorManager ?: return
        val sensor = manager.getDefaultSensor(type) ?: return
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) = onEvent(event)
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        sensors[type] = listener
    }

    private fun unregisterSensor(type: Int) {
        sensors.remove(type)?.let { runCatching { sensorManager?.unregisterListener(it) } }
    }

    private fun register(receiver: BroadcastReceiver?, filter: IntentFilter) {
        if (receiver == null) return
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(receiver, filter)
        }
    }

    // ---------------- 系统事件入口 ----------------

    fun onSystemEvent(intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            ACTION_ALARM -> {
                val id = intent.getStringExtra(EXTRA_MACRO_ID) ?: return
                val kind = intent.getStringExtra(EXTRA_KIND) ?: "interval"
                val index = intent.getIntExtra(EXTRA_TRIGGER_INDEX, -1)
                store.macros.value.firstOrNull { it.id == id && it.enabled && !it.isBlock }?.let { macro ->
                    engine.runWith(macro, kind, if (kind == "interval") "定时循环" else "每日定时")
                    rescheduleAfterAlarmFire(macro, kind, index)
                }
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                // 进程可能刚被系统拉起，先确保定时器与监听器已恢复。
                runCatching { refresh() }
                dispatch("boot", "开机完成")
                AutoFlowService.start(app)
            }
            Intent.ACTION_SHUTDOWN -> dispatch("shutdown", "关机")
            Intent.ACTION_SCREEN_ON -> {
                dispatch("screen", "屏幕亮起") { it.params["state"] != "off" }
                val km = app.getSystemService(android.app.KeyguardManager::class.java)
                if (km?.isKeyguardLocked != true) dispatch("screenOnUnlocked", "亮屏并解锁")
            }
            Intent.ACTION_SCREEN_OFF -> {
                dispatch("screen", "屏幕熄灭") { it.params["state"] == "off" }
                val km = app.getSystemService(android.app.KeyguardManager::class.java)
                if (km?.isKeyguardLocked == true) dispatch("keyguardLocked", "屏幕已锁定")
            }
            Intent.ACTION_USER_UNLOCKED -> dispatch("userUnlocked", "用户解锁完成")
            Intent.ACTION_BATTERY_OKAY -> dispatch("batteryOkay", "电量恢复正常")
            Intent.ACTION_WALLPAPER_CHANGED -> dispatch("wallpaperChanged", "壁纸更换")
            "android.intent.action.SIM_STATE_CHANGED" -> dispatch("simStateChanged", "SIM 卡状态变化")
            "android.intent.action.PACKAGE_SUSPENDED" -> {
                val pkg = intent.data?.schemeSpecificPart ?: return
                dispatch("packageSuspended", "应用被暂停: $pkg") { t ->
                    val want = t.params["package"].orEmpty()
                    want.isBlank() || want == pkg
                }
            }
            "android.intent.action.PACKAGE_UNSUSPENDED" -> {
                val pkg = intent.data?.schemeSpecificPart ?: return
                dispatch("packageUnsuspended", "应用已恢复: $pkg") { t ->
                    val want = t.params["package"].orEmpty()
                    want.isBlank() || want == pkg
                }
            }
            android.app.UiModeManager.ACTION_ENTER_CAR_MODE -> dispatch("carModeEnter", "进入车载模式")
            android.app.UiModeManager.ACTION_EXIT_CAR_MODE -> dispatch("carModeExit", "退出车载模式")
            android.app.UiModeManager.ACTION_ENTER_DESK_MODE -> dispatch("deskModeEnter", "进入桌面模式")
            android.app.UiModeManager.ACTION_EXIT_DESK_MODE -> dispatch("deskModeExit", "退出桌面模式")
            Intent.ACTION_CONFIGURATION_CHANGED -> {
                val o = app.resources.configuration.orientation
                val landscape = o == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                dispatch("rotationChange", if (landscape) "横屏" else "竖屏")
                dispatch("screenOrientation", if (landscape) "横屏" else "竖屏") { t ->
                    (t.params["orientation"] ?: "portrait") == if (landscape) "landscape" else "portrait"
                }
            }
            Intent.ACTION_DEVICE_STORAGE_OK -> dispatch("storageOk", "存储已恢复")
            Intent.ACTION_DATE_CHANGED -> dispatch("dayChanged", "日期已变化")
            Intent.ACTION_PACKAGE_DATA_CLEARED -> {
                val pkg = intent.data?.schemeSpecificPart ?: return
                dispatch("packageDataCleared", "数据被清除: $pkg") { t ->
                    val want = t.params["package"].orEmpty()
                    want.isBlank() || want == pkg
                }
            }
            Intent.ACTION_MEDIA_MOUNTED -> dispatch("mediaMounted", "外部存储已挂载")
            Intent.ACTION_MEDIA_UNMOUNTED -> dispatch("mediaRemoved", "外部存储已移除")
            "android.nfc.action.NDEF_DISCOVERED" -> dispatch("nfcTag", "扫描到 NFC 标签")
            Intent.ACTION_DEVICE_STORAGE_LOW -> dispatch("storageLow", "存储空间不足")
            "android.os.action.DEVICE_IDLE_MODE_CHANGED" -> {
                val idle = app.getSystemService(android.os.PowerManager::class.java)?.isDeviceIdleMode == true
                dispatch("deviceIdle", if (idle) "进入低电耗" else "退出低电耗") { t ->
                    (t.params["state"] ?: "on") == if (idle) "on" else "off"
                }
            }
            Intent.ACTION_INPUT_METHOD_CHANGED -> dispatch("inputMethodChanged", "输入法切换")
            Intent.ACTION_MANAGED_PROFILE_ADDED -> dispatch("managedProfileAdded", "添加工作资料")
            Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE -> dispatch("externalAppsAvailable", "外部存储可用")
            Intent.ACTION_PACKAGE_FULLY_REMOVED -> {
                val pkg = intent.data?.schemeSpecificPart ?: return
                dispatch("packageFullyRemoved", "彻底卸载 $pkg") { t ->
                    val want = t.params["package"].orEmpty()
                    want.isBlank() || want == pkg
                }
            }
            Intent.ACTION_USER_PRESENT -> dispatch("userPresent", "解锁设备")
            Intent.ACTION_BATTERY_LOW -> dispatch("lowBattery", "低电量")
            "android.os.action.POWER_SAVE_MODE_CHANGED" -> {
                val on = app.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
                dispatch("powerSave", if (on) "省电模式开启" else "省电模式关闭") { t ->
                    (t.params["state"] ?: "on") == if (on) "on" else "off"
                }
            }
            Intent.ACTION_LOCALE_CHANGED -> dispatch("localeChange", "语言已切换")
            Intent.ACTION_TIMEZONE_CHANGED -> dispatch("timezoneChange", "时区已改变")
            Intent.ACTION_TIME_CHANGED -> dispatch("timeChange", "系统时间被修改")
            Intent.ACTION_MY_PACKAGE_REPLACED -> dispatch("packageReplaced", "应用已更新")
            Intent.ACTION_DOCK_EVENT -> {
                val state = intent.getIntExtra(Intent.EXTRA_DOCK_STATE, -1)
                val docked = state > 0
                dispatch("dock", if (docked) "插入底座" else "拔出底座") { t ->
                    (t.params["state"] ?: "on") == if (docked) "on" else "off"
                }
            }
            Intent.ACTION_DREAMING_STARTED -> dispatch("dreamStart", "屏保开始")
            Intent.ACTION_DREAMING_STOPPED -> dispatch("dreamStop", "屏保结束")
            "android.nfc.action.ADAPTER_STATE_CHANGED" -> {
                val state = intent.getIntExtra("android.nfc.extra.ADAPTER_STATE", -1)
                val on = state == 3
                dispatch("nfcState", if (on) "NFC 打开" else "NFC 关闭") { t ->
                    (t.params["state"] ?: "on") == if (on) "on" else "off"
                }
            }
            Intent.ACTION_POWER_CONNECTED -> dispatch("powerConnected", "插入电源")
            Intent.ACTION_POWER_DISCONNECTED -> dispatch("powerDisconnected", "断开电源")
            Intent.ACTION_HEADSET_PLUG -> {
                val plugged = intent.getIntExtra("state", 0) == 1
                dispatch("headset", if (plugged) "插入耳机" else "拔出耳机") { t ->
                    (t.params["state"] ?: "on") == if (plugged) "on" else "off"
                }
            }
            Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                val on = intent.getBooleanExtra("state", false)
                dispatch("airplane", if (on) "飞行模式开启" else "飞行模式关闭") { t ->
                    (t.params["state"] ?: "on") == if (on) "on" else "off"
                }
            }
            WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)
                val on = state == WifiManager.WIFI_STATE_ENABLED
                dispatch("wifi", if (on) "WiFi 开启" else "WiFi 关闭") { t ->
                    (t.params["state"] ?: "on") == if (on) "on" else "off"
                }
                if (on) handleNetwork()
            }
            Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED -> {
                val pkg = intent.data?.schemeSpecificPart ?: return
                val type = if (action == Intent.ACTION_PACKAGE_ADDED) "packageAdded" else "packageRemoved"
                dispatch(type, if (type == "packageAdded") "安装 $pkg" else "卸载 $pkg") { t ->
                    val want = t.params["package"].orEmpty()
                    want.isBlank() || want == pkg
                }
            }
            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
                val key = when (state) {
                    TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
                    TelephonyManager.EXTRA_STATE_OFFHOOK -> "offhook"
                    else -> "idle"
                }
                dispatch("callState", "通话: $key") { t -> (t.params["state"] ?: "ringing") == key }
            }
            Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> {
                val body = runCatching {
                    Telephony.Sms.Intents.getMessagesFromIntent(intent).joinToString("") { it.messageBody.orEmpty() }
                }.getOrDefault("")
                dispatch("smsReceived", "收到短信") { t ->
                    val contains = t.params["contains"].orEmpty()
                    contains.isBlank() || body.contains(contains, ignoreCase = true)
                }
            }
        }
    }

    fun onAppForeground(packageName: String) {
        val previous = lastForegroundPkg
        lastForegroundPkg = packageName
        if (previous != null && previous != packageName) {
            dispatch("appLeftForeground", "离开 $previous") { t ->
                val want = t.params["package"].orEmpty()
                want.isBlank() || want == previous
            }
        }
        dispatch("appForeground", "切换到 $packageName") { t ->
            val want = t.params["package"].orEmpty()
            want.isBlank() || want == packageName
        }
    }

    fun onMediaPlaybackChanged(playing: Boolean) {
        dispatch("mediaPlaybackChanged", if (playing) "开始播放" else "停止播放") { t ->
            (t.params["state"] ?: "playing") == if (playing) "playing" else "stopped"
        }
    }

    private val firedCalendar = mutableSetOf<String>()

    fun onCalendarEvent(eventId: Long, begin: Long) {
        val minutesUntil = ((begin - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0)
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            val key = "${macro.id}:$eventId:$begin"
            if (key in firedCalendar) return@forEach
            val matched = macro.triggers.any { t ->
                t.type == "calendarEvent" &&
                    minutesUntil <= (t.params["minutes"]?.toIntOrNull() ?: 0).coerceAtLeast(0)
            }
            if (matched) {
                firedCalendar.add(key)
                if (firedCalendar.size > 500) firedCalendar.clear()
                engine.runWith(macro, "calendarEvent", "日历事件 $minutesUntil 分钟后")
            }
        }
    }

    fun onNotificationRemoved(packageName: String) {
        dispatch("notificationRemoved", "通知被移除: $packageName") { t ->
            val want = t.params["package"].orEmpty()
            want.isBlank() || want == packageName
        }
    }

    fun onNotificationText(packageName: String, text: String) {
        dispatch("notificationText", "通知含文字: $packageName") { t ->
            val want = t.params["text"].orEmpty()
            want.isBlank() || text.contains(want, ignoreCase = true)
        }
    }

    fun currentForegroundPkg(): String? = lastForegroundPkg

    /** MMS 观察者：监听 content://mms。 */
    private fun ensureMmsObserver(macros: List<Macro>) {
        val need = macros.any { m -> m.enabled && m.triggers.any { it.type == "mmsReceived" } }
        if (need && mmsObserver == null) {
            mmsObserver = object : android.database.ContentObserver(
                android.os.Handler(android.os.Looper.getMainLooper()),
            ) {
                private var lastFire = 0L
                override fun onChange(selfChange: Boolean) {
                    val now = System.currentTimeMillis()
                    if (now - lastFire < 3_000L) return
                    lastFire = now
                    dispatch("mmsReceived", "收到彩信") { _ -> true }
                }
            }
            app.contentResolver.registerContentObserver(
                android.net.Uri.parse("content://mms"), true, mmsObserver!!,
            )
        } else if (!need && mmsObserver != null) {
            runCatching { app.contentResolver.unregisterContentObserver(mmsObserver!!) }
            mmsObserver = null
        }
    }

    /** 系统相库观察者：新照片 / 新视频。 */
    private fun ensureMediaObservers(macros: List<Macro>) {
        val photo = macros.any { m -> m.enabled && m.triggers.any { it.type == "newPhotoTaken" } }
        val video = macros.any { m -> m.enabled && m.triggers.any { it.type == "newVideoTaken" } }
        val need = photo || video
        if (need && mediaObservers.isEmpty()) {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            fun make(kind: String, uri: android.net.Uri): android.database.ContentObserver {
                return object : android.database.ContentObserver(handler) {
                    private var lastFire = 0L
                    override fun onChange(selfChange: Boolean) {
                        val now = System.currentTimeMillis()
                        if (now - lastFire < 3_000L) return
                        lastFire = now
                        dispatch(
                            if (kind == "photo") "newPhotoTaken" else "newVideoTaken",
                            if (kind == "photo") "拍了新照片" else "录了新视频",
                        ) { _ -> true }
                    }
                }
            }
            // 只要需要相册观察器就同时注册照片/视频两个 URI，
            // 避免先有照片宏、后启用视频宏时第二个观察者永远没注册。
            make("photo", android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI).let {
                mediaObservers.add(it)
                app.contentResolver.registerContentObserver(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, it,
                )
            }
            make("video", android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI).let {
                mediaObservers.add(it)
                app.contentResolver.registerContentObserver(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, it,
                )
            }
        } else if (!need && mediaObservers.isNotEmpty()) {
            mediaObservers.forEach { runCatching { app.contentResolver.unregisterContentObserver(it) } }
            mediaObservers.clear()
        }
    }

    /**
     * 天气轮询结果统一入口：按每个宏自己的经纬度匹配，并做阈值边沿判断，
     * 避免多个坐标互相串用、同一阈值每 15 分钟重复触发。
     */
    fun onWeatherObservation(lat: Double, lon: Double, tempCelsius: Double, precipMm: Double, uv: Double) {
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matchedType: String? = null
            var matchedLabel = ""
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "weatherChange" && trigger.type != "weatherRain" && trigger.type != "uvIndexHigh") {
                    return@forEachIndexed
                }
                if (!matchesLocation(trigger, lat, lon)) return@forEachIndexed
                val key = "${macro.id}:$index"
                when (trigger.type) {
                    "weatherChange" -> {
                        val previous = weatherLastTemp[key]
                        weatherLastTemp[key] = tempCelsius
                        val delta = trigger.params["delta"]?.toDoubleOrNull() ?: 3.0
                        if (previous != null && Math.abs(tempCelsius - previous) >= delta) {
                            matchedType = "weatherChange"
                            matchedLabel = "气温 $previous → $tempCelsius ℃"
                        }
                    }
                    "weatherRain" -> {
                        val raining = precipMm > 0.0
                        val previous = weatherRainStates[key]
                        weatherRainStates[key] = raining
                        if (raining && previous != true) {
                            matchedType = "weatherRain"
                            matchedLabel = "开始下雨（降水 ${precipMm}mm）"
                        }
                    }
                    "uvIndexHigh" -> {
                        val threshold = trigger.params["uv"]?.toDoubleOrNull() ?: 6.0
                        val high = uv >= threshold
                        val previous = weatherUvStates[key]
                        weatherUvStates[key] = high
                        if (high && previous != true) {
                            matchedType = "uvIndexHigh"
                            matchedLabel = "紫外线指数 $uv"
                        }
                    }
                }
            }
            matchedType?.let { type -> engine.runWith(macro, type, matchedLabel) }
        }
    }

    private fun matchesLocation(trigger: TriggerSpec, lat: Double, lon: Double): Boolean {
        val tLat = trigger.params["lat"]?.toDoubleOrNull() ?: return false
        val tLon = trigger.params["lon"]?.toDoubleOrNull() ?: return false
        return Math.abs(tLat - lat) < 1e-4 && Math.abs(tLon - lon) < 1e-4
    }

    fun onAirQualityObservation(lat: Double, lon: Double, aqi: Int) {
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "airQuality" || !matchesLocation(trigger, lat, lon)) return@forEachIndexed
                val threshold = trigger.params["aqi"]?.toIntOrNull() ?: 100
                val condition = if ((trigger.params["direction"] ?: "above") == "above") {
                    aqi >= threshold
                } else {
                    aqi <= threshold
                }
                val key = "${macro.id}:$index:$threshold:${trigger.params["direction"] ?: "above"}"
                val previous = airQualityStates[key]
                airQualityStates[key] = condition
                if (condition && previous != true) matched = true
            }
            if (matched) engine.runWith(macro, "airQuality", "AQI $aqi")
        }
    }

    private var lastA11y: Boolean? = null

    fun onAccessibilityStateChange(on: Boolean) {
        dispatch("accessibilityStateChanged", if (on) "无障碍已开启" else "无障碍已关闭") { t ->
            (t.params["state"] ?: "on") == if (on) "on" else "off"
        }
    }

    /** 月相近似（Meeus 简化式）：返回月龄天数 0-29.53。 */
    private fun moonAgeDays(cal: java.util.Calendar): Double {
        val knownNewMoon = java.util.Calendar.getInstance().apply {
            set(2000, 0, 6, 18, 14, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val synodic = 29.530588853
        val days = (cal.timeInMillis - knownNewMoon) / 86_400_000.0
        return days % synodic
    }

    fun checkMoonPhase() {
        val watched = store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "moonPhase" }
        }
        if (!watched) return
        val cal = java.util.Calendar.getInstance()
        val dayKey = "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.DAY_OF_YEAR)}"
        val age = moonAgeDays(cal)
        // 以四个主要月相（新月/上弦/满月/下弦）为中心划分，避免旧实现里「满月」只覆盖 1.8 天。
        val phase = when {
            age < 3.69 || age >= 25.92 -> "new"
            age < 11.08 -> "first"
            age < 18.46 -> "full"
            else -> "last"
        }
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "moonPhase") return@forEachIndexed
                if ((trigger.params["phase"] ?: "full") != phase) return@forEachIndexed
                val key = "${macro.id}:$index:$dayKey:$phase"
                if (moonFired.add(key)) matched = true
            }
            if (matched) {
                if (moonFired.size > 500) moonFired.clear()
                engine.runWith(macro, "moonPhase", "月相：$phase")
            }
        }
    }

    fun onRoamingChange(on: Boolean) {
        dispatch("roamingChanged", if (on) "漫游已开启" else "漫游已关闭") { t ->
            (t.params["state"] ?: "on") == if (on) "on" else "off"
        }
    }

    fun onLocationServiceChange(on: Boolean) {
        dispatch("locationServiceChange", if (on) "定位已开启" else "定位已关闭") { t ->
            (t.params["state"] ?: "on") == if (on) "on" else "off"
        }
    }

    fun onDndChange(on: Boolean) {
        dispatch("dndChange", if (on) "勿扰已开启" else "勿扰已关闭") { t ->
            (t.params["state"] ?: "on") == if (on) "on" else "off"
        }
    }

    /** 通话记录观察者：未接来电 / 拨出电话（需 READ_CALL_LOG）。 */
    private fun ensureCallLog(macros: List<Macro>) {
        val need = macros.any { m ->
            m.enabled && m.triggers.any { it.type == "callMissed" || it.type == "callOutgoing" }
        }
        if (need && callLogObserver == null) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                app, android.Manifest.permission.READ_CALL_LOG,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
            callLogObserver = object : android.database.ContentObserver(
                android.os.Handler(android.os.Looper.getMainLooper()),
            ) {
                override fun onChange(selfChange: Boolean) {
                    runCatching {
                        app.contentResolver.query(
                            android.provider.CallLog.Calls.CONTENT_URI,
                            arrayOf(
                                android.provider.CallLog.Calls._ID,
                                android.provider.CallLog.Calls.TYPE,
                                android.provider.CallLog.Calls.NUMBER,
                            ),
                            null, null,
                            android.provider.CallLog.Calls.DATE + " DESC",
                        )?.use { cur ->
                            if (cur.moveToFirst()) {
                                val id = cur.getLong(0)
                                val type = cur.getInt(1)
                                val number = cur.getString(2) ?: ""
                                if (id != lastCallId) {
                                    lastCallId = id
                                    when (type) {
                                        android.provider.CallLog.Calls.MISSED_TYPE ->
                                            dispatch("callMissed", "未接来电 $number") { _ -> true }
                                        android.provider.CallLog.Calls.OUTGOING_TYPE ->
                                            dispatch("callOutgoing", "拨出电话 $number") { _ -> true }
                                        5 -> dispatch("callRejected", "来电被拒接 $number") { _ -> true }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            app.contentResolver.registerContentObserver(
                android.provider.CallLog.Calls.CONTENT_URI, true, callLogObserver!!,
            )
        } else if (!need && callLogObserver != null) {
            runCatching { app.contentResolver.unregisterContentObserver(callLogObserver!!) }
            callLogObserver = null
        }
    }

    fun onDataUsed(totalMb: Int) {
        if (totalMb < lastDataTotal) dataFired.clear()
        lastDataTotal = totalMb
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "dataUsed") return@forEachIndexed
                val target = trigger.params["mb"]?.toIntOrNull() ?: 500
                if (totalMb >= target && dataFired.add("${macro.id}:$index")) matched = true
            }
            if (matched) {
                if (dataFired.size > 500) dataFired.clear()
                engine.runWith(macro, "dataUsed", "累计流量 $totalMb MB")
            }
        }
    }

    /** 本地天文计算：返回指定日出/日落的 UTC 毫秒；-1 极夜 / -2 极昼。 */
    private fun sunTimeUtc(lat: Double, lon: Double, sunrise: Boolean, cal: java.util.Calendar): Long {
        val dayOfYear = cal.get(java.util.Calendar.DAY_OF_YEAR)
        val gamma = 2 * Math.PI / 365.0 * (dayOfYear - 1)
        val eqTime = 229.18 * (0.000075 + 0.001868 * Math.cos(gamma) - 0.032077 * Math.sin(gamma) -
            0.014615 * Math.sin(2 * gamma))
        val decl = 0.006918 - 0.399912 * Math.cos(gamma) + 0.070257 * Math.sin(gamma) -
            0.006758 * Math.cos(2 * gamma) + 0.000907 * Math.sin(2 * gamma) -
            0.002697 * Math.cos(3 * gamma) + 0.00148 * Math.sin(3 * gamma)
        val latRad = Math.toRadians(lat)
        val cosOmega = Math.cos(Math.toRadians(90.833)) / (Math.cos(latRad) * Math.cos(decl)) -
            Math.tan(latRad) * Math.tan(decl)
        if (cosOmega > 1.0) return -1L
        if (cosOmega < -1.0) return -2L
        val omega = Math.acos(cosOmega)
        val minutes = if (sunrise) 720.0 - 4 * (lon + Math.toDegrees(omega)) - eqTime
        else 720.0 - 4 * (lon - Math.toDegrees(omega)) - eqTime
        val utcMidnight = (cal.clone() as java.util.Calendar).apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            set(java.util.Calendar.ZONE_OFFSET, 0)
            set(java.util.Calendar.DST_OFFSET, 0)
        }.timeInMillis
        return utcMidnight + (minutes * 60_000).toLong()
    }

    /** 每分钟 tick 时检查日出/日落是否到达；优先使用触发器里配置的经纬度。 */
    fun checkSunTimes() {
        val watched = store.macros.value.any { m ->
            m.enabled && m.triggers.any { it.type == "sunriseSunset" }
        }
        if (!watched) return
        val cal = java.util.Calendar.getInstance()
        val dayKey = "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.DAY_OF_YEAR)}"
        val now = System.currentTimeMillis()
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matchedKind: String? = null
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "sunriseSunset") return@forEachIndexed
                val kind = trigger.params["kind"] ?: "sunrise"
                val key = "${macro.id}:$index:$dayKey:$kind"
                if (key in sunFired) return@forEachIndexed
                val (lat, lon) = resolveCoordinates(trigger)
                val utc = sunTimeUtc(lat, lon, kind == "sunrise", cal)
                if (utc <= 0) return@forEachIndexed
                val local = utc + java.util.TimeZone.getDefault().getOffset(utc)
                // 放宽到 10 分钟窗口，避免 Doze 或设备刚解锁时错过整分钟 tick。
                if (now >= local && now - local < 10 * 60_000L) {
                    if (sunFired.add(key)) matchedKind = kind
                }
            }
            if (matchedKind != null) {
                if (sunFired.size > 500) sunFired.clear()
                engine.runWith(
                    macro, "sunriseSunset",
                    if (matchedKind == "sunrise") "日出" else "日落",
                )
            }
        }
    }

    /** 取触发器配置的经纬度；留空时用最近位置，最后回退到北京（保持旧宏兼容）。 */
    private fun resolveCoordinates(trigger: TriggerSpec): Pair<Double, Double> {
        val lat = trigger.params["lat"]?.toDoubleOrNull()
        val lon = trigger.params["lon"]?.toDoubleOrNull()
        if (lat != null && lon != null) return lat to lon
        lastLocation?.let { return it }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            runCatching {
                val lm = app.getSystemService(android.location.LocationManager::class.java)
                val last = lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                    ?: lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                    ?: lm?.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)
                if (last != null) {
                    lastLocation = last.latitude to last.longitude
                    return last.latitude to last.longitude
                }
            }
        }
        return 39.9 to 116.4
    }

    /** 位置变化监听（PASSIVE 提供者，节能）。 */
    private fun ensureLocation(macros: List<Macro>) {
        val need = macros.any { m -> m.enabled && m.triggers.any { it.type == "locationChange" } }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (need && locationListener == null && granted) {
            val lm = app.getSystemService(android.location.LocationManager::class.java)
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(location: android.location.Location) {
                    val current = location.latitude to location.longitude
                    lastLocation = current
                    store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
                        var matched = false
                        macro.triggers.forEachIndexed { index, trigger ->
                            if (trigger.type != "locationChange") return@forEachIndexed
                            val key = "${macro.id}:$index"
                            val anchor = locationAnchors[key]
                            if (anchor == null) {
                                locationAnchors[key] = current
                            } else {
                                val dist = FloatArray(1)
                                android.location.Location.distanceBetween(
                                    anchor.first, anchor.second, current.first, current.second, dist,
                                )
                                val threshold = trigger.params["meters"]?.toFloatOrNull() ?: 200f
                                if (dist[0] >= threshold) {
                                    locationAnchors[key] = current
                                    matched = true
                                }
                            }
                        }
                        if (matched) engine.runWith(macro, "locationChange", "位置已移动")
                    }
                }
            }
            locationListener = listener
            runCatching {
                lm?.requestLocationUpdates(
                    android.location.LocationManager.PASSIVE_PROVIDER, 60_000L, 20f, listener,
                    android.os.Looper.getMainLooper(),
                )
            }
        } else if (!need && locationListener != null) {
            runCatching {
                app.getSystemService(android.location.LocationManager::class.java)
                    ?.removeUpdates(locationListener!!)
            }
            locationListener = null
        }
    }

    fun onLowMemory() {
        dispatch("lowMemory", "系统内存不足")
    }

    fun onWifiSignal(rssi: Int) {
        store.macros.value.filter { it.enabled && !it.isBlock }.forEach { macro ->
            var matched = false
            macro.triggers.forEachIndexed { index, trigger ->
                if (trigger.type != "wifiSignal") return@forEachIndexed
                val threshold = trigger.params["rssi"]?.toIntOrNull() ?: -75
                val weak = rssi <= threshold
                val key = "${macro.id}:$index:$threshold"
                val previous = wifiSignalStates[key]
                wifiSignalStates[key] = weak
                if (weak && previous != true) matched = true
            }
            if (matched) engine.runWith(macro, "wifiSignal", "WiFi 信号 $rssi dBm")
        }
    }

    fun onMusicActive() {
        dispatch("musicActive", "检测到音频播放")
    }

    fun onNotificationPosted(packageName: String) {
        dispatch("notification", "通知: $packageName") { t ->
            val want = t.params["package"].orEmpty()
            want.isBlank() || want == packageName
        }
    }

    companion object {
        const val ACTION_ALARM = "com.autoflow.app.ALARM"
        const val EXTRA_MACRO_ID = "macro_id"
        const val EXTRA_KIND = "kind"
        const val EXTRA_TRIGGER_INDEX = "trigger_index"
    }
}
