package kr.examscan

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock

/**
 * 화면이 꺼져도 계속 스캔하는 서비스.
 * 안드로이드 규칙상 상단에 '스캔 중' 알림이 떠 있어야 하며, 소리는 내지 않는다.
 */
@SuppressLint("MissingPermission")
class ScanService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wifi: WifiManager? = null
    private var scanner: BluetoothLeScanner? = null
    private var bleOn = false
    private var bleFiltered = false
    private var rxOn = false
    private var wake: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    /** 최근 앱 목록에서 밀어 닫으면 스캔도 끈다 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            if (!running) {
                // 꺼져 있던 서비스가 중지 요청으로 켜진 경우: 규칙상 잠깐 알림을 띄운 뒤 바로 끈다
                try {
                    startForeground(1, buildNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } catch (e: Exception) {
                }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, buildNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        running = true
        if (!Engine.monitoring) {
            Engine.monitoring = true
            Engine.startTime = System.currentTimeMillis()
            for (d in Engine.devs.values) {
                d.follower = false
                d.muted = false
                d.early = true
            }
            Engine.addEvent("시작", "감시 시작", "근처 기준 " + Engine.nearTh + " dBm")
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wake == null) {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "examscan:scan")
                wake?.acquire(4 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
        }
        startWifi()
        startBle(!isScreenOn())
        registerScreen()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        stopBle()
        try {
            if (rxOn) unregisterReceiver(wifiRx)
        } catch (e: Exception) {
        }
        rxOn = false
        try {
            unregisterReceiver(screenRx)
        } catch (e: Exception) {
        }
        try {
            wake?.release()
        } catch (e: Exception) {
        }
        wake = null
        if (Engine.monitoring) {
            Engine.monitoring = false
            Engine.addEvent("중지", "감시 중지", "")
        }
        Engine.bleOk = false
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 알림

    private fun buildNotice(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel("scan", "스캔 상태", NotificationManager.IMPORTANCE_LOW)
        ch.setSound(null, null)
        ch.enableVibration(false)
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ScanService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val act = Notification.Action.Builder(null, "중지", stop).build()
        return Notification.Builder(this, "scan")
            .setContentTitle("시험 감독 스캐너")
            .setContentText("주변 무선 기기를 살피는 중")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(open)
            .addAction(act)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    // ---------------------------------------------------------------- 화면 켜짐·꺼짐

    private fun isScreenOn(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isInteractive
    }

    private val screenRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            // 화면이 꺼지면 필터 없는 블루투스 스캔이 멈추므로, 필터를 건 스캔으로 바꾼다
            val off = i?.action == Intent.ACTION_SCREEN_OFF
            if (off != bleFiltered) {
                stopBle()
                startBle(off)
            }
        }
    }

    private fun registerScreen() {
        try {
            val f = IntentFilter()
            f.addAction(Intent.ACTION_SCREEN_ON)
            f.addAction(Intent.ACTION_SCREEN_OFF)
            registerReceiver(screenRx, f)
        } catch (e: Exception) {
        }
    }

    // ---------------------------------------------------------------- 블루투스

    private val bleCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            onBle(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) onBle(r)
        }

        override fun onScanFailed(errorCode: Int) {
            bleOn = false
            Engine.bleOk = false
        }
    }

    /** 화면이 꺼졌을 때 쓰는 필터: 휴대폰·이어폰·워치를 만드는 주요 제조사와 서비스 */
    private fun filters(): List<ScanFilter> {
        val l = ArrayList<ScanFilter>()
        val makers = intArrayOf(0x004C, 0x0075, 0x00E0, 0x038F, 0x027D, 0x0157, 0x0087, 0x01AB, 0x058E, 0x0006, 0x000A, 0x0002D5)
        for (m in makers) {
            l.add(ScanFilter.Builder().setManufacturerData(m, ByteArray(0)).build())
        }
        val uuids = arrayOf("0000fe2c", "0000fd5a", "0000fd69", "0000feaa", "0000fe9f")
        for (u in uuids) {
            l.add(ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString("$u-0000-1000-8000-00805f9b34fb")).build())
        }
        return l
    }

    private fun startBle(filtered: Boolean) {
        if (bleOn) return
        try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val ad = bm.adapter ?: return
            if (!ad.isEnabled) return
            val sc = ad.bluetoothLeScanner ?: return
            val st = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            if (filtered) sc.startScan(filters(), st, bleCb) else sc.startScan(null, st, bleCb)
            scanner = sc
            bleOn = true
            bleFiltered = filtered
            Engine.bleOk = true
        } catch (e: Exception) {
            bleOn = false
            Engine.bleOk = false
        }
    }

    private fun stopBle() {
        try {
            if (bleOn) scanner?.stopScan(bleCb)
        } catch (e: Exception) {
        }
        bleOn = false
    }

    private fun onBle(result: ScanResult) {
        val addr = result.device?.address ?: return
        val rec = result.scanRecord
        val name = rec?.deviceName ?: ""
        val info = Classifier.ble(name, rec?.manufacturerSpecificData, rec?.serviceUuids)
        Engine.upsert("BLE:$addr", "BLE", name, info, result.rssi, System.currentTimeMillis(), true)
    }

    // ---------------------------------------------------------------- 와이파이

    private val wifiRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            readWifi()
        }
    }

    private fun startWifi() {
        try {
            if (wifi == null) wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!rxOn) {
                val f = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(wifiRx, f, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(wifiRx, f)
                }
                rxOn = true
            }
            Engine.wifiOk = true
        } catch (e: Exception) {
            Engine.wifiOk = false
        }
    }

    private fun readWifi() {
        try {
            val list = wifi?.scanResults ?: return
            val now = System.currentTimeMillis()
            val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
            for (r in list) {
                val bssid = r.BSSID ?: continue
                if ((nowUs - r.timestamp) / 1000L > 30000L) continue
                @Suppress("DEPRECATION")
                val ssid = r.SSID ?: ""
                val info = Classifier.wifi(ssid, bssid, r.frequency)
                Engine.upsert("WIFI:$bssid", "WIFI", ssid, info, r.level, now, false)
            }
        } catch (e: Exception) {
        }
    }

    // ---------------------------------------------------------------- 1초 주기

    private var lastWifiAsk = 0L

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (Engine.monitoring && now - Engine.startTime > 3 * 60 * 60 * 1000L) {
                stopSelf()
                return
            }
            if (now - lastWifiAsk > 15000L) {
                lastWifiAsk = now
                try {
                    @Suppress("DEPRECATION")
                    wifi?.startScan()
                } catch (e: Exception) {
                }
                readWifi()
            }
            if (!bleOn) startBle(!isScreenOn())
            val fire = Engine.tick(now)
            if (fire == 2) Engine.buzz(this@ScanService, Engine.PAT_VERY)
            else if (fire == 1) Engine.buzz(this@ScanService, Engine.PAT_NEAR)
            handler.postDelayed(this, 1000L)
        }
    }
}
