package kr.examscan

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    // ---- 색 ----
    private val cBg = 0xFFF5F6F8.toInt()
    private val cInk = 0xFF1C1C1E.toInt()
    private val cSub = 0xFF6B7280.toInt()
    private val cLine = 0xFFECEEF1.toInt()
    private val cRed = 0xFFD4380D.toInt()
    private val cGreen = 0xFF148A3C.toInt()
    private val cGreenBg = 0xFFE6F8EC.toInt()
    private val cWhite = 0xFFFFFFFF.toInt()
    private val cTabOff = 0xFF8A9099.toInt()

    // ---- 상태 ----
    private val handler = Handler(Looper.getMainLooper())
    private val devs = HashMap<String, Dev>()
    private val baseline = HashSet<String>()
    private val baseRssi = HashMap<String, Int>()
    private var baselineTime = 0L
    private var baseWifi = 0
    private var baseBle = 0
    private val ignoredKeys = HashSet<String>()
    private val ignoredSigs = HashSet<String>()
    private val events = ArrayList<Ev>()
    private var threshold = -70
    private var vibrateOn = true
    private var monitoring = false
    private var showBaseline = false
    private var page = "main"
    private var running = false

    private var trackKey: String? = null
    private val trackTimes = ArrayList<Long>()
    private val trackVals = ArrayList<Int>()
    private var trackMax = -200
    private var trackStart = 0L
    private var trackName = ""

    private var wifi: WifiManager? = null
    private var scanner: BluetoothLeScanner? = null
    private var rxOn = false
    private var bleOn = false

    private val hhmm = SimpleDateFormat("HH:mm", Locale.KOREA)
    private val hhmmss = SimpleDateFormat("HH:mm:ss", Locale.KOREA)

    // ---- 화면 요소 ----
    private lateinit var pageMain: View
    private lateinit var pageTrack: View
    private lateinit var pageLog: View
    private lateinit var pageSet: View
    private lateinit var tabMain: TextView
    private lateinit var tabLog: TextView
    private lateinit var tabSet: TextView
    private lateinit var tabBar: View

    private lateinit var chip: TextView
    private lateinit var statNew: TextView
    private lateinit var statBle: TextView
    private lateinit var statWifi: TextView
    private lateinit var listTitle: TextView
    private lateinit var listHint: TextView
    private lateinit var devList: LinearLayout
    private lateinit var btnMonitor: TextView
    private lateinit var noteBase: TextView

    private lateinit var trTitle: TextView
    private lateinit var trSub: TextView
    private lateinit var trNum: TextView
    private lateinit var trLabel: TextView
    private lateinit var trAge: TextView
    private lateinit var trGauge: GaugeView
    private lateinit var trSpark: SparkView
    private lateinit var trTrend: TextView

    private lateinit var logSummary: TextView
    private lateinit var logList: LinearLayout
    private lateinit var setLabel: TextView

    // =====================================================================
    // 생명 주기
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = cBg
        window.navigationBarColor = cWhite
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

        val prefs = getSharedPreferences("examscan", Context.MODE_PRIVATE)
        threshold = prefs.getInt("threshold", -70)
        vibrateOn = prefs.getBoolean("vibrate", true)

        buildUi()
        showPage("main")

        val need = neededPerms().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        running = true
        if (hasPerms()) startScans()
        handler.post(tick)
        if (trackKey != null) handler.post(trackLoop)
    }

    override fun onPause() {
        super.onPause()
        running = false
        handler.removeCallbacksAndMessages(null)
        stopScans()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page == "track") {
            stopTrack()
        } else if (page != "main") {
            showPage("main")
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // =====================================================================
    // 권한과 스캔
    // =====================================================================

    private fun neededPerms(): List<String> {
        val l = ArrayList<String>()
        l.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) l.add(Manifest.permission.BLUETOOTH_SCAN)
        return l
    }

    private fun hasPerms(): Boolean {
        for (p in neededPerms()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false
        }
        return true
    }

    private fun locationOn(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return lm.isLocationEnabled
    }

    private fun bluetoothOn(): Boolean {
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val ad = bm.adapter ?: return false
        return ad.isEnabled
    }

    private val wifiRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            readWifi()
        }
    }

    private val bleCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            onBle(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) onBle(r)
        }

        override fun onScanFailed(errorCode: Int) {
            bleOn = false
        }
    }

    private fun startScans() {
        try {
            if (wifi == null) {
                wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            }
            if (!rxOn) {
                val f = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(wifiRx, f, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(wifiRx, f)
                }
                rxOn = true
            }
            handler.post(wifiLoop)
        } catch (e: Exception) {
            // 와이파이 스캔을 쓸 수 없는 경우에도 블루투스는 계속한다
        }
        startBle()
    }

    private fun startBle() {
        if (bleOn) return
        try {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val ad = bm.adapter ?: return
            if (!ad.isEnabled) return
            val sc = ad.bluetoothLeScanner ?: return
            val st = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            sc.startScan(null, st, bleCb)
            scanner = sc
            bleOn = true
        } catch (e: Exception) {
            bleOn = false
        }
    }

    private fun stopScans() {
        try {
            if (rxOn) {
                unregisterReceiver(wifiRx)
                rxOn = false
            }
        } catch (e: Exception) {
        }
        try {
            if (bleOn) scanner?.stopScan(bleCb)
        } catch (e: Exception) {
        }
        bleOn = false
    }

    /** 와이파이 스캔 요청. 시스템 제한(2분에 4회)에 걸리면 요청만 무시된다. */
    private val wifiLoop = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                @Suppress("DEPRECATION")
                wifi?.startScan()
            } catch (e: Exception) {
            }
            readWifi()
            handler.postDelayed(this, 15000L)
        }
    }

    private fun readWifi() {
        try {
            val list = wifi?.scanResults ?: return
            val now = System.currentTimeMillis()
            for (r in list) {
                val bssid = r.BSSID ?: continue
                @Suppress("DEPRECATION")
                val ssid = r.SSID ?: ""
                // 30초 넘게 지난 결과는 지금 있는 기기로 보지 않는다
                val ageMs = (android.os.SystemClock.elapsedRealtimeNanos() / 1000L - r.timestamp) / 1000L
                if (ageMs > 30000L) continue
                val info = Classifier.wifi(ssid, bssid, r.frequency)
                upsert("WIFI:$bssid", "WIFI", ssid, info, r.level, now, false)
            }
        } catch (e: Exception) {
        }
    }

    private fun onBle(result: ScanResult) {
        val addr = result.device?.address ?: return
        val rec = result.scanRecord
        val name = rec?.deviceName ?: ""
        val info = Classifier.ble(name, rec?.manufacturerSpecificData, rec?.serviceUuids)
        upsert("BLE:$addr", "BLE", name, info, result.rssi, System.currentTimeMillis(), true)
    }

    private fun upsert(key: String, kind: String, name: String, info: Info, rssi: Int, now: Long, smooth: Boolean) {
        val d = devs[key]
        if (d == null) {
            devs[key] = Dev(key, kind, name, info, rssi, now, now)
        } else {
            d.rssi = if (smooth) (d.rssi * 2 + rssi) / 3 else rssi
            d.lastSeen = now
            if (name.isNotEmpty()) d.name = name
            d.info = info
        }
        if (key == trackKey) {
            trackTimes.add(now)
            trackVals.add(rssi)
            if (rssi > trackMax) trackMax = rssi
        }
    }

    // =====================================================================
    // 판단
    // =====================================================================

    private fun isIgnored(d: Dev): Boolean {
        return ignoredKeys.contains(d.key) || ignoredSigs.contains(d.signature)
    }

    private fun isNew(d: Dev): Boolean {
        return !baseline.contains(d.key) && !isIgnored(d)
    }

    /** 기준에 있던 기기인데 기준 저장 때보다 신호가 15dB 이상 세진 경우: 가까이 들어왔다는 뜻 */
    private fun isCloser(d: Dev): Boolean {
        if (isIgnored(d)) return false
        val b = baseRssi[d.key] ?: return false
        return d.rssi - b >= 15
    }

    /** 경보·목록 대상: 새 기기이거나, 기준 기기인데 가까워진 경우 */
    private fun isSuspect(d: Dev): Boolean = isNew(d) || isCloser(d)

    /** 휴대폰·핫스팟·이어폰·워치·안경처럼 컨닝에 쓰일 수 있는 종류인지 */
    private fun isRiskType(d: Dev): Boolean = d.info.color != 0xFFB0B5BD.toInt()

    /** 기준 저장 전에 의심 기기를 보여 주고, 감독관이 정상으로 체크한 것만 기준에 넣는다 */
    private fun reviewBaseline() {
        val risky = devs.values.filter { isRiskType(it) && !isIgnored(it) }.sortedBy { -it.rssi }.take(40)
        if (risky.isEmpty()) {
            saveBaseline(HashSet())
            render()
            return
        }
        val labels = risky.map { it.info.category + "  " + it.rssi + " dBm\n" + describe(it) }.toTypedArray()
        // 약한 신호(멀리 있는 기기)는 정상으로 미리 체크, 센 신호는 체크 해제해 두어 계속 감시
        val checked = BooleanArray(risky.size) { risky[it].rssi < threshold }
        AlertDialog.Builder(this)
            .setTitle("기준에 넣기 전 확인")
            .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
            .setPositiveButton("체크한 것만 정상으로 저장") { _, _ ->
                val keep = HashSet<String>()
                for (i in risky.indices) if (!checked[i]) keep.add(risky[i].key)
                saveBaseline(keep)
                render()
            }
            .setNegativeButton("취소", null)
            .show()
        toast("체크한 기기 = 정상(기준에 포함). 체크 안 한 기기는 계속 감시합니다")
    }

    private fun saveBaseline(watch: Set<String>) {
        baseline.clear()
        baseRssi.clear()
        baseWifi = 0
        baseBle = 0
        for (d in devs.values) {
            if (watch.contains(d.key)) continue
            baseline.add(d.key)
            baseRssi[d.key] = d.rssi
            if (d.kind == "WIFI") baseWifi++ else baseBle++
        }
        baselineTime = System.currentTimeMillis()
        val extra = if (watch.isEmpty()) "" else " · 감시 대상 ${watch.size}대 지정"
        addEvent("기준", "기준 저장", "와이파이 $baseWifi · 블루투스 $baseBle$extra")
        toast("기준 ${baseline.size}대 저장" + (if (watch.isEmpty()) "" else ", ${watch.size}대는 계속 감시"))
    }

    private fun toggleMonitor() {
        if (monitoring) {
            monitoring = false
            addEvent("중지", "감시 중지", "")
        } else {
            if (baselineTime == 0L) {
                reviewBaseline()
                return
            }
            monitoring = true
            addEvent("시작", "감시 시작", "경보 기준 $threshold dBm")
        }
        render()
    }

    private fun addEvent(type: String, title: String, sub: String) {
        events.add(Ev(System.currentTimeMillis(), type, title, sub))
        if (events.size > 2000) events.removeAt(0)
    }

    private fun describe(d: Dev): String {
        val k = if (d.kind == "WIFI") "와이파이" else "블루투스"
        val extra = if (d.kind == "WIFI") d.info.detail
        else if (d.name.isNotEmpty() && d.info.detail.isNotEmpty()) d.name + " · " + d.info.detail
        else if (d.name.isNotEmpty()) d.name
        else d.info.detail
        // 이름 없는 블루투스 기기는 주소 끝자리로 구분한다
        val tag = if (d.kind == "BLE" && d.name.isEmpty()) d.key.takeLast(5) else ""
        val ex = if (tag.isEmpty()) extra else if (extra.isEmpty()) tag else "$extra · $tag"
        return if (ex.isEmpty()) k else "$k · $ex"
    }

    /** 1초마다: 사라진 기기 정리, 경보 판단, 화면 갱신 */
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            if (hasPerms() && !bleOn) startBle()

            val it = devs.values.iterator()
            while (it.hasNext()) {
                val d = it.next()
                val limit = if (d.kind == "WIFI") 90000L else 30000L
                if (now - d.lastSeen > limit && d.key != trackKey) it.remove()
            }

            if (monitoring) {
                var fired = false
                for (d in devs.values) {
                    if (isSuspect(d) && d.rssi >= threshold && now - d.alertedAt > 120000L) {
                        d.alertedAt = now
                        val why = if (isCloser(d)) " · 기준 " + baseRssi[d.key] + "에서 가까워짐" else ""
                        addEvent("경보", d.info.category, describe(d) + " · " + d.rssi + " dBm" + why)
                        fired = true
                    }
                }
                if (fired) buzzAlert()
            }
            render()
            handler.postDelayed(this, 1000L)
        }
    }

    // =====================================================================
    // 추적
    // =====================================================================

    private fun startTrack(key: String) {
        val d = devs[key] ?: return
        trackKey = key
        trackTimes.clear()
        trackVals.clear()
        trackMax = d.rssi
        trackStart = System.currentTimeMillis()
        trackName = d.info.category
        showPage("track")
        handler.removeCallbacks(trackLoop)
        handler.post(trackLoop)
    }

    private fun stopTrack() {
        if (trackKey != null) {
            val sec = (System.currentTimeMillis() - trackStart) / 1000L
            addEvent("추적", trackName, "최대 $trackMax dBm · ${sec}초간")
        }
        trackKey = null
        handler.removeCallbacks(trackLoop)
        showPage("main")
    }

    /** 가까울수록 짧은 간격으로 진동한다 */
    private val trackLoop = object : Runnable {
        override fun run() {
            val key = trackKey ?: return
            if (!running) return
            val d = devs[key]
            val now = System.currentTimeMillis()
            var delay = 1000L
            if (d != null && now - d.lastSeen < 4000L) {
                buzz(35L)
                delay = ((-d.rssi - 35) * 25L).coerceIn(120L, 1500L)
            }
            renderTrack()
            handler.postDelayed(this, delay)
        }
    }

    private fun buzz(ms: Long) {
        if (!vibrateOn) return
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
        }
    }

    private fun buzzAlert() {
        if (!vibrateOn) return
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 200L, 120L, 200L, 120L, 200L), -1))
        } catch (e: Exception) {
        }
    }

    // =====================================================================
    // 화면 그리기 도우미
    // =====================================================================

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun tv(text: String, sp: Float, color: Int, bold: Boolean): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.DEFAULT_BOLD
        t.includeFontPadding = false
        return t
    }

    private fun round(color: Int, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(radiusDp).toFloat()
        return g
    }

    private fun lp(w: Int, h: Int, weight: Float, top: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, h, weight)
        p.topMargin = dp(top)
        return p
    }

    private val mp = ViewGroup.LayoutParams.MATCH_PARENT
    private val wc = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun col(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        return l
    }

    private fun row(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        return l
    }

    private fun card(): LinearLayout {
        val l = col()
        l.background = round(cWhite, 24)
        l.setPadding(dp(20), dp(16), dp(20), dp(16))
        return l
    }

    private fun button(text: String, bg: Int, fg: Int): TextView {
        val b = tv(text, 14f, fg, true)
        b.gravity = Gravity.CENTER
        b.background = round(bg, 16)
        b.isClickable = true
        b.isFocusable = true
        b.minHeight = dp(50)
        return b
    }

    private fun divider(): View {
        val v = View(this)
        v.setBackgroundColor(cLine)
        v.layoutParams = LinearLayout.LayoutParams(mp, dp(1))
        return v
    }

    private fun pageWrap(inner: LinearLayout): ScrollView {
        val s = ScrollView(this)
        s.isFillViewport = true
        inner.setPadding(dp(14), dp(22), dp(14), dp(16))
        s.addView(inner, ViewGroup.LayoutParams(mp, wc))
        return s
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    // =====================================================================
    // 화면 구성
    // =====================================================================

    private fun buildUi() {
        val root = col()
        root.setBackgroundColor(cBg)

        val content = FrameLayout(this)
        pageMain = buildMain()
        pageTrack = buildTrack()
        pageLog = buildLog()
        pageSet = buildSettings()
        content.addView(pageMain)
        content.addView(pageTrack)
        content.addView(pageLog)
        content.addView(pageSet)
        root.addView(content, LinearLayout.LayoutParams(mp, 0, 1f))

        val tabs = row()
        tabs.setBackgroundColor(cWhite)
        tabMain = tab("감시") { showPage("main") }
        tabLog = tab("기록") { showPage("log") }
        tabSet = tab("설정") { showPage("set") }
        tabs.addView(tabMain, LinearLayout.LayoutParams(0, dp(60), 1f))
        tabs.addView(tabLog, LinearLayout.LayoutParams(0, dp(60), 1f))
        tabs.addView(tabSet, LinearLayout.LayoutParams(0, dp(60), 1f))
        tabBar = tabs
        root.addView(tabs, LinearLayout.LayoutParams(mp, wc))

        setContentView(root)
    }

    private fun tab(label: String, onClick: () -> Unit): TextView {
        val t = tv(label, 14f, cTabOff, true)
        t.gravity = Gravity.CENTER
        t.isClickable = true
        t.setOnClickListener { onClick() }
        return t
    }

    private fun showPage(p: String) {
        page = p
        pageMain.visibility = if (p == "main") View.VISIBLE else View.GONE
        pageTrack.visibility = if (p == "track") View.VISIBLE else View.GONE
        pageLog.visibility = if (p == "log") View.VISIBLE else View.GONE
        pageSet.visibility = if (p == "set") View.VISIBLE else View.GONE
        tabBar.visibility = if (p == "track") View.GONE else View.VISIBLE
        tabMain.setTextColor(if (p == "main") cRed else cTabOff)
        tabLog.setTextColor(if (p == "log") cRed else cTabOff)
        tabSet.setTextColor(if (p == "set") cRed else cTabOff)
        render()
    }

    private fun stat(label: String): Pair<LinearLayout, TextView> {
        val c = col()
        val n = tv("0", 28f, cInk, true)
        c.addView(n)
        c.addView(tv(label, 13f, cSub, false), lp(wc, wc, 0f, 2))
        return Pair(c, n)
    }

    private fun buildMain(): View {
        val p = col()

        val head = row()
        head.setPadding(dp(8), 0, dp(8), 0)
        head.addView(tv("감시", 34f, cInk, true), LinearLayout.LayoutParams(0, wc, 1f))
        chip = tv("대기", 13f, cSub, true)
        chip.setPadding(dp(13), dp(7), dp(13), dp(7))
        chip.background = round(cWhite, 99)
        head.addView(chip)
        p.addView(head)

        val stats = card()
        stats.orientation = LinearLayout.HORIZONTAL
        val s1 = stat("새 기기")
        val s2 = stat("블루투스")
        val s3 = stat("와이파이")
        statNew = s1.second
        statBle = s2.second
        statWifi = s3.second
        statNew.setTextColor(cRed)
        stats.addView(s1.first, LinearLayout.LayoutParams(0, wc, 1f))
        stats.addView(s2.first, LinearLayout.LayoutParams(0, wc, 1f))
        stats.addView(s3.first, LinearLayout.LayoutParams(0, wc, 1f))
        p.addView(stats, lp(mp, wc, 0f, 14))

        val list = card()
        list.setPadding(dp(20), dp(16), dp(20), dp(6))
        val lh = row()
        listTitle = tv("새로 나타난 기기", 18f, cInk, true)
        lh.addView(listTitle, LinearLayout.LayoutParams(0, wc, 1f))
        listHint = tv("", 12f, cSub, false)
        lh.addView(listHint)
        list.addView(lh)
        val dv = divider()
        list.addView(dv, lp(mp, dp(1), 0f, 10))
        devList = col()
        list.addView(devList)
        p.addView(list, lp(mp, wc, 0f, 12))

        val btns = row()
        val bBase = button("기준 저장", cWhite, cInk)
        bBase.setOnClickListener { reviewBaseline() }
        btnMonitor = button("감시 시작", cInk, cWhite)
        btnMonitor.setOnClickListener { toggleMonitor() }
        btns.addView(bBase, LinearLayout.LayoutParams(0, wc, 1f))
        val bp = LinearLayout.LayoutParams(0, wc, 1f)
        bp.leftMargin = dp(10)
        btns.addView(btnMonitor, bp)
        p.addView(btns, lp(mp, wc, 0f, 12))

        noteBase = tv("", 12f, cSub, false)
        noteBase.setPadding(dp(8), 0, dp(8), 0)
        p.addView(noteBase, lp(mp, wc, 0f, 10))

        val cb = CheckBox(this)
        cb.text = "기준에 있던 기기도 함께 보기"
        cb.setTextColor(cSub)
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        cb.setOnCheckedChangeListener { _, on ->
            showBaseline = on
            render()
        }
        p.addView(cb, lp(wc, wc, 0f, 4))

        return pageWrap(p)
    }

    private fun buildTrack(): View {
        val p = col()

        val back = tv("‹ 감시", 14f, cSub, true)
        back.gravity = Gravity.CENTER_VERTICAL
        back.minHeight = dp(44)
        back.setPadding(dp(8), 0, dp(8), 0)
        back.isClickable = true
        back.setOnClickListener { stopTrack() }
        p.addView(back)

        trTitle = tv("", 30f, cInk, true)
        trTitle.setPadding(dp(8), 0, dp(8), 0)
        p.addView(trTitle)
        trSub = tv("", 13f, cSub, false)
        trSub.setPadding(dp(8), 0, dp(8), 0)
        p.addView(trSub, lp(mp, wc, 0f, 4))

        val c1 = card()
        val nr = row()
        nr.gravity = Gravity.BOTTOM
        trNum = tv("--", 84f, cRed, true)
        nr.addView(trNum)
        val unit = tv("dBm", 15f, cSub, false)
        unit.setPadding(dp(8), 0, 0, dp(12))
        nr.addView(unit)
        c1.addView(nr)
        val lr = row()
        trLabel = tv("", 20f, cInk, true)
        lr.addView(trLabel, LinearLayout.LayoutParams(0, wc, 1f))
        trAge = tv("", 12f, cSub, false)
        lr.addView(trAge)
        c1.addView(lr, lp(mp, wc, 0f, 8))
        trGauge = GaugeView(this)
        c1.addView(trGauge, lp(mp, dp(34), 0f, 12))
        val ends = row()
        ends.addView(tv("멀다 -90", 12f, cSub, false), LinearLayout.LayoutParams(0, wc, 1f))
        ends.addView(tv("가깝다 -30", 12f, cSub, false))
        c1.addView(ends, lp(mp, wc, 0f, 6))
        p.addView(c1, lp(mp, wc, 0f, 14))

        val c2 = card()
        val ch = row()
        ch.addView(tv("최근 30초", 18f, cInk, true), LinearLayout.LayoutParams(0, wc, 1f))
        trTrend = tv("점선은 경보 기준", 12f, cSub, false)
        ch.addView(trTrend)
        c2.addView(ch)
        trSpark = SparkView(this)
        c2.addView(trSpark, lp(mp, dp(96), 0f, 8))
        p.addView(c2, lp(mp, wc, 0f, 12))

        val hint = tv("가까워질수록 진동이 빨라집니다. 통로를 천천히 걸으며 숫자가 0에 가까워지는 쪽으로 이동하세요.", 13f, cSub, false)
        hint.setPadding(dp(8), 0, dp(8), 0)
        hint.setLineSpacing(dp(3).toFloat(), 1f)
        p.addView(hint, lp(mp, wc, 0f, 12))

        val btns = row()
        val bIgnore = button("이 기기 무시", cWhite, cInk)
        bIgnore.setOnClickListener {
            val k = trackKey
            if (k != null) ignoredKeys.add(k)
            stopTrack()
        }
        val bEnd = button("추적 종료", cInk, cWhite)
        bEnd.setOnClickListener { stopTrack() }
        btns.addView(bIgnore, LinearLayout.LayoutParams(0, wc, 1f))
        val bp = LinearLayout.LayoutParams(0, wc, 1f)
        bp.leftMargin = dp(10)
        btns.addView(bEnd, bp)
        p.addView(btns, lp(mp, wc, 0f, 16))

        return pageWrap(p)
    }

    private fun buildLog(): View {
        val p = col()
        val head = row()
        head.setPadding(dp(8), 0, dp(8), 0)
        head.addView(tv("기록", 34f, cInk, true), LinearLayout.LayoutParams(0, wc, 1f))
        val save = tv("CSV로 저장", 13f, cWhite, true)
        save.gravity = Gravity.CENTER
        save.setPadding(dp(16), 0, dp(16), 0)
        save.minHeight = dp(44)
        save.background = round(cInk, 99)
        save.isClickable = true
        save.setOnClickListener { saveCsv() }
        head.addView(save)
        p.addView(head)

        val sum = card()
        sum.setPadding(dp(20), dp(14), dp(20), dp(14))
        logSummary = tv("", 13f, cSub, false)
        sum.addView(logSummary)
        p.addView(sum, lp(mp, wc, 0f, 14))

        val c = card()
        c.setPadding(dp(20), dp(6), dp(20), dp(6))
        logList = col()
        c.addView(logList)
        p.addView(c, lp(mp, wc, 0f, 12))
        return pageWrap(p)
    }

    private fun buildSettings(): View {
        val p = col()
        val title = tv("설정", 34f, cInk, true)
        title.setPadding(dp(8), 0, dp(8), 0)
        p.addView(title)

        val c1 = card()
        setLabel = tv("", 16f, cInk, true)
        c1.addView(setLabel)
        c1.addView(tv("이 값보다 신호가 센 새 기기가 나타나면 경보합니다. 0에 가까울수록 가까운 기기만 잡습니다.", 12f, cSub, false), lp(mp, wc, 0f, 6))
        val sb = SeekBar(this)
        sb.max = 50
        sb.progress = (threshold + 90).coerceIn(0, 50)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                threshold = -90 + v
                setLabel.text = "경보 기준  $threshold dBm"
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                getSharedPreferences("examscan", Context.MODE_PRIVATE).edit().putInt("threshold", threshold).apply()
            }
        })
        c1.addView(sb, lp(mp, dp(44), 0f, 8))
        p.addView(c1, lp(mp, wc, 0f, 14))

        val c2 = card()
        val cb = CheckBox(this)
        cb.text = "경보와 추적에 진동 사용"
        cb.setTextColor(cInk)
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        cb.isChecked = vibrateOn
        cb.setOnCheckedChangeListener { _, on ->
            vibrateOn = on
            getSharedPreferences("examscan", Context.MODE_PRIVATE).edit().putBoolean("vibrate", on).apply()
        }
        c2.addView(cb)
        p.addView(c2, lp(mp, wc, 0f, 12))

        val bClear = button("무시한 기기 목록 지우기", cWhite, cInk)
        bClear.setOnClickListener {
            ignoredKeys.clear()
            ignoredSigs.clear()
            toast("무시 목록을 지웠습니다")
        }
        p.addView(bClear, lp(mp, wc, 0f, 12))

        val c3 = card()
        c3.addView(tv("알아 둘 점", 16f, cInk, true))
        val info = tv(
            "· 이 앱은 와이파이와 블루투스 신호를 내는 기기만 찾습니다. LTE·5G 통신 자체나 무선을 모두 끈 기기는 볼 수 없습니다.\n" +
                "· 경보는 확인이 필요한 자리를 알려 줄 뿐, 부정행위 판정이 아닙니다.\n" +
                "· 기준에 있던 기기라도 기준 저장 때보다 신호가 15dB 이상 세지면(가까이 들어오면) 다시 경보합니다.\n" +
                "· 와이파이는 시스템 제한으로 느리게 갱신됩니다. 개발자 옵션에서 'Wi-Fi 검색 제한'을 끄면 빨라집니다.\n" +
                "· 블루투스 기기는 주소가 주기적으로 바뀌어, 같은 기기가 새 기기로 다시 나타날 수 있습니다. 목록에서 길게 눌러 무시할 수 있습니다.\n" +
                "· 화면이 꺼지면 스캔이 멈추므로, 앱을 켜 둔 동안 화면이 꺼지지 않게 해 두었습니다.",
            13f, cSub, false
        )
        info.setLineSpacing(dp(4).toFloat(), 1f)
        c3.addView(info, lp(mp, wc, 0f, 8))
        p.addView(c3, lp(mp, wc, 0f, 12))

        setLabel.text = "경보 기준  $threshold dBm"
        return pageWrap(p)
    }

    // =====================================================================
    // 화면 갱신
    // =====================================================================

    private fun render() {
        if (page == "main") renderMain()
        if (page == "log") renderLog()
        if (page == "track") renderTrack()
    }

    private fun renderMain() {
        val now = System.currentTimeMillis()

        // 상태 표시
        var label = "대기"
        var fg = cSub
        var bg = cWhite
        if (!hasPerms()) {
            label = "권한 필요"
            fg = cRed
        } else if (!locationOn()) {
            label = "위치 켜기 필요"
            fg = cRed
        } else if (!bluetoothOn()) {
            label = "블루투스 꺼짐"
            fg = cRed
        } else if (monitoring) {
            label = "● 감시 중"
            fg = cGreen
            bg = cGreenBg
        }
        chip.text = label
        chip.setTextColor(fg)
        chip.background = round(bg, 99)

        var nNew = 0
        var nBle = 0
        var nWifi = 0
        val shown = ArrayList<Dev>()
        for (d in devs.values) {
            if (d.kind == "WIFI") nWifi++ else nBle++
            if (isIgnored(d)) continue
            val fresh = isSuspect(d)
            if (fresh && baselineTime != 0L) nNew++
            if (fresh || showBaseline) shown.add(d)
        }
        statNew.text = nNew.toString()
        statBle.text = nBle.toString()
        statWifi.text = nWifi.toString()

        btnMonitor.text = if (monitoring) "감시 중지" else "감시 시작"
        listTitle.text = if (baselineTime == 0L) "지금 보이는 기기" else "새로 나타난 기기"
        listHint.text = "$threshold dBm 이상 경보"
        noteBase.text = if (baselineTime == 0L) {
            "휴대폰·이어폰 같은 기기를 위쪽에 모았습니다. '기준 저장'을 누르면 정상으로 둘 기기를 직접 고를 수 있습니다."
        } else {
            "기준 저장 " + hhmm.format(Date(baselineTime)) + " · 와이파이 $baseWifi · 블루투스 $baseBle 제외"
        }

        shown.sortWith(Comparator { a, b ->
            val sa = if (baselineTime == 0L) (if (isRiskType(a)) 1 else 0) else (if (isSuspect(a) && a.rssi >= threshold) 1 else 0)
            val sb = if (baselineTime == 0L) (if (isRiskType(b)) 1 else 0) else (if (isSuspect(b) && b.rssi >= threshold) 1 else 0)
            if (sa != sb) sb - sa else b.rssi - a.rssi
        })

        devList.removeAllViews()
        if (shown.isEmpty()) {
            val e = tv("새로 나타난 기기가 없습니다", 14f, cSub, false)
            e.setPadding(0, dp(18), 0, dp(18))
            devList.addView(e)
            return
        }
        val max = if (shown.size > 40) 40 else shown.size
        for (i in 0 until max) {
            devList.addView(devRow(shown[i], now))
            if (i < max - 1) devList.addView(divider())
        }
    }

    private fun devRow(d: Dev, now: Long): View {
        val strong = isSuspect(d) && d.rssi >= threshold && baselineTime != 0L
        val r = row()
        r.setPadding(0, dp(12), 0, dp(12))
        r.isClickable = true

        val ic = tv(d.info.icon, 12f, cWhite, true)
        ic.gravity = Gravity.CENTER
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(d.info.color)
        ic.background = g
        r.addView(ic, LinearLayout.LayoutParams(dp(46), dp(46)))

        val mid = col()
        mid.setPadding(dp(12), 0, dp(8), 0)
        val cat = tv(d.info.category, 16f, cInk, true)
        cat.maxLines = 1
        cat.ellipsize = android.text.TextUtils.TruncateAt.END
        mid.addView(cat)
        val l2 = tv(describe(d), 13f, cSub, false)
        l2.maxLines = 1
        l2.ellipsize = android.text.TextUtils.TruncateAt.END
        mid.addView(l2, lp(wc, wc, 0f, 3))
        val mins = (now - d.firstSeen) / 60000L
        val since = if (isCloser(d)) "기준 " + baseRssi[d.key] + " → 가까워짐"
        else hhmm.format(Date(d.firstSeen)) + " 첫 감지" + (if (mins > 0) ", ${mins}분째" else "")
        val l3 = tv((if (strong) "경보 · " else "") + since, 12f, if (strong) cRed else cSub, false)
        mid.addView(l3, lp(wc, wc, 0f, 3))
        r.addView(mid, LinearLayout.LayoutParams(0, wc, 1f))

        val right = col()
        right.gravity = Gravity.END
        val num = tv(d.rssi.toString(), 22f, if (strong) cRed else cInk, true)
        num.maxLines = 1
        num.gravity = Gravity.END
        right.addView(num, LinearLayout.LayoutParams(mp, wc))
        val go = tv("추적 ›", 12f, cGreen, true)
        go.maxLines = 1
        go.gravity = Gravity.END
        right.addView(go, lp(mp, wc, 0f, 3))
        r.addView(right, LinearLayout.LayoutParams(dp(64), wc))

        val key = d.key
        r.setOnClickListener { startTrack(key) }
        r.setOnLongClickListener {
            rowMenu(key)
            true
        }
        return r
    }

    private fun rowMenu(key: String) {
        val d = devs[key] ?: return
        val items = arrayOf("추적", "이 기기 무시", "같은 종류 모두 무시")
        AlertDialog.Builder(this)
            .setTitle(d.info.category)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startTrack(key)
                    1 -> ignoredKeys.add(key)
                    2 -> ignoredSigs.add(d.signature)
                }
                render()
            }
            .show()
    }

    private fun renderTrack() {
        val key = trackKey ?: return
        val d = devs[key]
        val now = System.currentTimeMillis()

        // 30초 지난 표본 버리기
        while (trackTimes.isNotEmpty() && now - trackTimes[0] > 30000L) {
            trackTimes.removeAt(0)
            trackVals.removeAt(0)
        }

        if (d == null) {
            trTitle.text = trackName
            trSub.text = "신호가 사라졌습니다"
            trNum.text = "--"
            trLabel.text = "신호 없음"
            trAge.text = ""
        } else {
            val rssi = if (trackVals.isNotEmpty()) trackVals[trackVals.size - 1] else d.rssi
            val ageMs = now - d.lastSeen
            trTitle.text = d.info.category
            trSub.text = describe(d) + " · " + hhmm.format(Date(d.firstSeen)) + " 첫 감지"
            trNum.text = rssi.toString()
            trNum.setTextColor(if (rssi >= threshold) cRed else cInk)
            trLabel.text = if (ageMs > 4000L) "신호 끊김"
            else if (rssi >= -50) "매우 가까움"
            else if (rssi >= -62) "가까움"
            else if (rssi >= -75) "보통"
            else "멂"
            trAge.text = if (ageMs < 1000L) "방금 수신" else "${ageMs / 1000L}초 전 수신"
            trGauge.frac = (rssi + 90).toFloat() / 60f
            trGauge.invalidate()
        }
        trSpark.times = trackTimes.toLongArray()
        trSpark.values = trackVals.toIntArray()
        trSpark.threshold = threshold
        trSpark.invalidate()
    }

    private fun typeColor(type: String): Int {
        return when (type) {
            "경보" -> 0xFFFFD3C7.toInt()
            "추적" -> 0xFFCDE7FF.toInt()
            "기준", "시작" -> 0xFFCFF3DA.toInt()
            else -> 0xFFE5E7EB.toInt()
        }
    }

    private fun renderLog() {
        var alerts = 0
        var tracks = 0
        for (e in events) {
            if (e.type == "경보") alerts++
            if (e.type == "추적") tracks++
        }
        val day = SimpleDateFormat("M월 d일", Locale.KOREA).format(Date())
        logSummary.text = "$day · 경보 ${alerts}건 · 추적 ${tracks}건"

        logList.removeAllViews()
        if (events.isEmpty()) {
            val e = tv("아직 기록이 없습니다", 14f, cSub, false)
            e.setPadding(0, dp(18), 0, dp(18))
            logList.addView(e)
            return
        }
        val first = if (events.size > 200) events.size - 200 else 0
        for (i in events.size - 1 downTo first) {
            val e = events[i]
            val r = row()
            r.setPadding(0, dp(11), 0, dp(11))
            val ic = tv(e.type, 12f, cInk, true)
            ic.gravity = Gravity.CENTER
            val g = GradientDrawable()
            g.shape = GradientDrawable.OVAL
            g.setColor(typeColor(e.type))
            ic.background = g
            r.addView(ic, LinearLayout.LayoutParams(dp(38), dp(38)))
            val mid = col()
            mid.setPadding(dp(12), 0, dp(8), 0)
            mid.addView(tv(e.title, 15f, cInk, true))
            if (e.sub.isNotEmpty()) mid.addView(tv(e.sub, 12f, cSub, false), lp(wc, wc, 0f, 3))
            r.addView(mid, LinearLayout.LayoutParams(0, wc, 1f))
            r.addView(tv(hhmm.format(Date(e.time)), 13f, cSub, false))
            logList.addView(r)
            if (i > first) logList.addView(divider())
        }
    }

    // =====================================================================
    // 기록 저장
    // =====================================================================

    private fun csv(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

    private fun saveCsv() {
        if (events.isEmpty()) {
            toast("저장할 기록이 없습니다")
            return
        }
        try {
            val name = "examscan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
            val cv = ContentValues()
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name)
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            if (uri == null) {
                toast("저장하지 못했습니다")
                return
            }
            val sb = StringBuilder()
            sb.append("﻿시각,구분,내용,상세\n")
            for (e in events) {
                sb.append(hhmmss.format(Date(e.time))).append(',')
                    .append(csv(e.type)).append(',')
                    .append(csv(e.title)).append(',')
                    .append(csv(e.sub)).append('\n')
            }
            val out = contentResolver.openOutputStream(uri)
            if (out == null) {
                toast("저장하지 못했습니다")
                return
            }
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            out.close()
            toast("다운로드 폴더에 $name 으로 저장했습니다")
        } catch (e: Exception) {
            toast("저장하지 못했습니다")
        }
    }
}
