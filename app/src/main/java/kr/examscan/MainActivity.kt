package kr.examscan

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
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

@SuppressLint("SetTextI18n")
class MainActivity : Activity() {

    // ---- 색 ----
    private val cBg = 0xFFF5F6F8.toInt()
    private val cInk = 0xFF1C1C1E.toInt()
    private val cSub = 0xFF6B7280.toInt()
    private val cLine = 0xFFECEEF1.toInt()
    private val cRed = 0xFFD4380D.toInt()
    private val cGreen = 0xFF148A3C.toInt()
    private val cWhite = 0xFFFFFFFF.toInt()
    private val cTabOff = 0xFF8A9099.toInt()

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var page = "main"
    private var examDim = false

    private val trackTimes = ArrayList<Long>()
    private val trackVals = ArrayList<Int>()
    private var trackMax = -200
    private var trackStart = 0L
    private var trackName = ""
    private var lastSampleCount = 0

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
    private lateinit var band: LinearLayout
    private lateinit var bandTitle: TextView
    private lateinit var bandSub: TextView
    private lateinit var btnStart: TextView
    private lateinit var btnDim: TextView
    private lateinit var btnVib: TextView
    private lateinit var newList: LinearLayout
    private lateinit var newTitle: TextView
    private lateinit var listHint: TextView
    private lateinit var earlyHead: TextView
    private lateinit var earlyList: LinearLayout
    private lateinit var mutedCard: LinearLayout
    private lateinit var mutedHead: TextView
    private lateinit var mutedList: LinearLayout
    private lateinit var footNote: TextView
    private lateinit var trWhy: TextView

    /** 목록 한 줄의 바뀌는 부분: 순서가 같으면 줄을 다시 만들지 않고 글자만 바꾼다 */
    private class RowV(val cat: TextView, val l2: TextView, val l3: TextView, val word: TextView, val num: TextView)
    private val rowCache = HashMap<String, RowV>()
    private var newKeys = "-"
    private var earlyKeys = "-"
    private var mutedKeys = "-"
    private var showEarly = false
    private var showMuted = false

    private lateinit var trTitle: TextView
    private lateinit var trSub: TextView
    private lateinit var trNum: TextView
    private lateinit var trLabel: TextView
    private lateinit var trAge: TextView
    private lateinit var trGauge: GaugeView
    private lateinit var trSpark: SparkView

    private lateinit var logSummary: TextView
    private lateinit var logList: LinearLayout
    private lateinit var setLabel: TextView

    // =====================================================================
    // 생명 주기
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.load(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = cBg
        window.navigationBarColor = cWhite
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        buildUi()
        showPage("main")
        val need = neededPerms().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        running = true
        handler.post(uiLoop)
        if (Engine.trackKey != null) handler.post(trackLoop)
    }

    override fun onPause() {
        super.onPause()
        running = false
        handler.removeCallbacksAndMessages(null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page == "track") {
            stopTrack()
        } else if (page != "main") {
            showPage("main")
        } else if (Engine.monitoring) {
            AlertDialog.Builder(this)
                .setMessage("감시를 끄고 앱을 닫을까요?")
                .setPositiveButton("끄고 닫기") { _, _ ->
                    stopScan()
                    finish()
                }
                .setNegativeButton("계속 감시", null)
                .show()
        } else {
            finish()
        }
    }

    /** 앱이 완전히 닫히면 스캔도 끈다 */
    override fun onDestroy() {
        if (isFinishing) stopScan()
        super.onDestroy()
    }

    private fun stopScan() {
        try {
            stopService(Intent(this, ScanService::class.java))
        } catch (e: Exception) {
        }
        Engine.monitoring = false
        Engine.trackKey = null
    }

    // =====================================================================
    // 권한·상태
    // =====================================================================

    private fun neededPerms(): List<String> {
        val l = ArrayList<String>()
        l.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) l.add(Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l
    }

    private fun hasPerms(): Boolean {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
        ) return false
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

    private fun problem(): String? {
        if (!hasPerms()) return "권한을 허용해 주세요"
        if (!locationOn()) return "위치(GPS)를 켜 주세요"
        if (!bluetoothOn()) return "블루투스를 켜 주세요"
        return null
    }

    private fun toggleStart() {
        if (Engine.monitoring) {
            stopScan()
        } else {
            val p = problem()
            if (p != null) {
                toast(p)
                val need = neededPerms().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
                return
            }
            try {
                startForegroundService(Intent(this, ScanService::class.java))
            } catch (e: Exception) {
                toast("시작하지 못했습니다")
            }
        }
        handler.postDelayed({ render() }, 300L)
    }

    private val uiLoop = object : Runnable {
        override fun run() {
            if (!running) return
            render()
            handler.postDelayed(this, 1000L)
        }
    }

    // =====================================================================
    // 추적
    // =====================================================================

    private fun startTrack(key: String) {
        val d = Engine.devs[key] ?: return
        Engine.trackKey = key
        trackTimes.clear()
        trackVals.clear()
        lastSampleCount = d.sTimes.size
        trackMax = d.rssi
        trackStart = System.currentTimeMillis()
        trackName = d.info.category
        showPage("track")
        handler.removeCallbacks(trackLoop)
        handler.post(trackLoop)
    }

    private fun stopTrack() {
        if (Engine.trackKey != null) {
            val sec = (System.currentTimeMillis() - trackStart) / 1000L
            Engine.addEvent("추적", trackName, "최대 $trackMax dBm · ${sec}초간")
        }
        Engine.trackKey = null
        handler.removeCallbacks(trackLoop)
        showPage("main")
    }

    /** 가까울수록 짧은 간격으로 톡톡 진동 */
    private val trackLoop = object : Runnable {
        override fun run() {
            val key = Engine.trackKey ?: return
            if (!running) return
            val d = Engine.devs[key]
            val now = System.currentTimeMillis()
            var delay = 1000L
            if (d != null) {
                // 엔진에 새로 들어온 표본만 옮겨 담는다
                val n = d.sTimes.size
                var from = lastSampleCount
                if (from > n) from = 0
                for (i in from until n) {
                    trackTimes.add(d.sTimes[i])
                    trackVals.add(d.sVals[i])
                    if (d.sVals[i] > trackMax) trackMax = d.sVals[i]
                }
                lastSampleCount = n
                if (now - d.lastSeen < 4000L) {
                    if (Engine.vibTrack) Engine.buzz(this@MainActivity, longArrayOf(0L, 35L))
                    delay = ((-d.rssi - 35) * 25L).coerceIn(120L, 1500L)
                }
            }
            renderTrack()
            handler.postDelayed(this, delay)
        }
    }

    // =====================================================================
    // 화면 도우미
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
        val b = tv(text, 15f, fg, true)
        b.gravity = Gravity.CENTER
        b.background = round(bg, 16)
        b.isClickable = true
        b.isFocusable = true
        b.minHeight = dp(52)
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

    private fun describe(d: Dev): String {
        val extra = if (d.kind == "WIFI") d.info.detail
        else if (d.name.isNotEmpty() && d.info.detail.isNotEmpty()) d.name + " · " + d.info.detail
        else if (d.name.isNotEmpty()) d.name
        else d.info.detail
        val tag = if (d.kind == "BLE" && d.name.isEmpty()) d.key.takeLast(5) else ""
        val ex = if (tag.isEmpty()) extra else if (extra.isEmpty()) tag else "$extra · $tag"
        return if (ex.isEmpty()) d.kindLabel() else d.kindLabel() + " · " + ex
    }

    private fun setDim(on: Boolean) {
        examDim = on
        val a = window.attributes
        a.screenBrightness = if (on) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = a
        btnDim.text = if (on) "화면 밝게" else "화면 어둡게"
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

    private fun buildMain(): View {
        val p = col()

        val head = row()
        head.setPadding(dp(8), 0, dp(8), 0)
        head.addView(tv("감시", 34f, cInk, true), LinearLayout.LayoutParams(0, wc, 1f))
        chip = tv("정지", 13f, cSub, true)
        chip.setPadding(dp(13), dp(7), dp(13), dp(7))
        chip.background = round(cWhite, 99)
        head.addView(chip)
        p.addView(head)

        // 상태 띠: 슬쩍 봐도 알 수 있게
        band = col()
        band.setPadding(dp(22), dp(22), dp(22), dp(22))
        band.background = round(cWhite, 24)
        bandTitle = tv("", 28f, cInk, true)
        band.addView(bandTitle)
        bandSub = tv("", 14f, cSub, false)
        bandSub.setLineSpacing(dp(3).toFloat(), 1f)
        band.addView(bandSub, lp(mp, wc, 0f, 8))
        p.addView(band, lp(mp, wc, 0f, 14))

        btnStart = button("시작", cInk, cWhite)
        btnStart.minHeight = dp(60)
        btnStart.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        btnStart.setOnClickListener { toggleStart() }
        p.addView(btnStart, lp(mp, wc, 0f, 12))

        // 1) 새로 나타난 기기: 나타난 순서대로, 최신이 위
        val list = card()
        list.setPadding(dp(20), dp(16), dp(20), dp(6))
        val lh = row()
        newTitle = tv("새로 나타난 기기", 18f, cInk, true)
        lh.addView(newTitle, LinearLayout.LayoutParams(0, wc, 1f))
        listHint = tv("최신이 위", 12f, cSub, false)
        lh.addView(listHint)
        list.addView(lh)
        list.addView(divider(), lp(mp, dp(1), 0f, 10))
        newList = col()
        list.addView(newList)
        p.addView(list, lp(mp, wc, 0f, 12))

        // 2) 처음부터 있던 기기: 접어 둠
        val ec = card()
        ec.setPadding(dp(20), dp(4), dp(20), dp(4))
        earlyHead = tv("", 15f, cInk, true)
        earlyHead.gravity = Gravity.CENTER_VERTICAL
        earlyHead.minHeight = dp(48)
        earlyHead.isClickable = true
        earlyHead.setOnClickListener {
            showEarly = !showEarly
            earlyKeys = "-"
            render()
        }
        ec.addView(earlyHead)
        earlyList = col()
        ec.addView(earlyList)
        p.addView(ec, lp(mp, wc, 0f, 12))

        // 3) 무시한 기기: 접어 둠, 하나씩 되살릴 수 있음
        mutedCard = card()
        mutedCard.setPadding(dp(20), dp(4), dp(20), dp(4))
        mutedHead = tv("", 15f, cSub, true)
        mutedHead.gravity = Gravity.CENTER_VERTICAL
        mutedHead.minHeight = dp(48)
        mutedHead.isClickable = true
        mutedHead.setOnClickListener {
            showMuted = !showMuted
            mutedKeys = "-"
            render()
        }
        mutedCard.addView(mutedHead)
        mutedList = col()
        mutedCard.addView(mutedList)
        p.addView(mutedCard, lp(mp, wc, 0f, 12))

        footNote = tv("", 12f, cSub, false)
        footNote.setPadding(dp(8), 0, dp(8), 0)
        footNote.setLineSpacing(dp(3).toFloat(), 1f)
        p.addView(footNote, lp(mp, wc, 0f, 10))

        val quick = row()
        btnVib = button("", cWhite, cInk)
        btnVib.setOnClickListener {
            Engine.vibrateOn = !Engine.vibrateOn
            Engine.save(this)
            render()
        }
        btnDim = button("시험 모드(화면 어둡게)", cWhite, cInk)
        btnDim.setOnClickListener { setDim(!examDim) }
        quick.addView(btnVib, LinearLayout.LayoutParams(0, wc, 1f))
        val qp = LinearLayout.LayoutParams(0, wc, 1f)
        qp.leftMargin = dp(10)
        quick.addView(btnDim, qp)
        p.addView(quick, lp(mp, wc, 0f, 12))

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

        val cw = card()
        cw.addView(tv("이 기기는", 15f, cInk, true))
        trWhy = tv("", 13f, cSub, false)
        trWhy.setLineSpacing(dp(4).toFloat(), 1f)
        cw.addView(trWhy, lp(mp, wc, 0f, 6))
        p.addView(cw, lp(mp, wc, 0f, 12))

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
        ch.addView(tv("점선은 근처 기준", 12f, cSub, false))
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
            val k = Engine.trackKey
            if (k != null) mute(k, true)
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
        c1.addView(tv("의심 기기의 신호가 이 값보다 세면(가까우면) 진동합니다. 0에 가까울수록 더 가까이 가야 울립니다. 아주 가까움은 -50 dBm 이상입니다.", 12f, cSub, false), lp(mp, wc, 0f, 6))
        val sb = SeekBar(this)
        sb.max = 30
        sb.progress = (Engine.nearTh + 80).coerceIn(0, 30)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                Engine.nearTh = -80 + v
                setLabel.text = "근처 기준  " + Engine.nearTh + " dBm"
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                Engine.save(this@MainActivity)
            }
        })
        c1.addView(sb, lp(mp, dp(44), 0f, 8))
        p.addView(c1, lp(mp, wc, 0f, 14))

        p.addView(buildVibCard(), lp(mp, wc, 0f, 12))

        val bClear = button("무시한 기기 목록 지우기", cWhite, cInk)
        bClear.setOnClickListener {
            Engine.ignored.clear()
            Engine.save(this)
            toast("무시 목록을 지웠습니다")
        }
        p.addView(bClear, lp(mp, wc, 0f, 12))

        val c3 = card()
        c3.addView(tv("사용법", 16f, cInk, true))
        val info = tv(
            "1. 시작을 누르고 폰을 주머니에 넣은 채 통로를 천천히 돕니다.\n" +
                "2. 처음 1분은 학습 시간입니다. 이 동안 감독관이 들고 있는 워치·이어폰 같은 기기를 스스로 찾아 제외합니다.\n" +
                "3. 진동이 짧게 두 번 오면 근처, 길게 세 번 오면 아주 가까이에 의심 기기가 있다는 뜻입니다. 진동 세기와 울리는 조건은 위에서 바꿀 수 있습니다.\n" +
                "4. 시작 후 1분 동안 잡힌 기기는 '처음부터 있던 기기'로 접어 두고, 그 뒤에 나타난 기기만 '새로 나타난 기기'에 최신순으로 쌓입니다.\n" +
                "5. 기기를 누르면 무엇인지(판단 근거)와 위치 추적 화면이 나옵니다. '무시'를 누르면 이번 감시 동안 목록과 진동에서 빠지고, '무시한 기기'에서 되살릴 수 있습니다.\n\n" +
                "알아 둘 점\n" +
                "· 소리는 나지 않습니다. 진동과 화면만 씁니다.\n" +
                "· 근처 기준만큼 한 번이라도 가까이 온 기기만 목록에 올립니다. 멀리 있는 기기는 개수만 아래에 표시합니다.\n" +
                "· 애플 '나의 찾기' 신호(전원이 꺼진 아이폰, 주인과 떨어진 아이패드·에어팟, 에어태그)는 사용 중인 기기가 아니므로 경보하지 않습니다.\n" +
                "· 중지 버튼, 뒤로 가기로 닫기, 최근 앱에서 밀어 닫기, 상단 알림의 '중지' 중 하나로 스캔이 완전히 꺼집니다. 3시간이 지나면 자동으로 꺼집니다.\n" +
                "· 와이파이·블루투스 신호를 내는 기기만 찾습니다. LTE·5G 통신 자체나 무선을 모두 끈 기기는 볼 수 없습니다.\n" +
                "· 한 자리에 오래 서 있으면 근처 학생 기기를 감독관 기기로 오인할 수 있습니다. 순회하며 쓰세요.\n" +
                "· 경보는 확인할 자리를 알려 줄 뿐, 부정행위 판정이 아닙니다.\n" +
                "· 화면이 꺼져 있을 때는 주요 제조사(애플·삼성·구글 등) 기기 위주로 스캔하고, 와이파이 갱신도 느려집니다.",
            13f, cSub, false
        )
        info.setLineSpacing(dp(4).toFloat(), 1f)
        c3.addView(info, lp(mp, wc, 0f, 8))
        p.addView(c3, lp(mp, wc, 0f, 12))

        setLabel.text = "근처 기준  " + Engine.nearTh + " dBm"
        return pageWrap(p)
    }

    private fun check(text: String, on: Boolean, f: (Boolean) -> Unit): CheckBox {
        val cb = CheckBox(this)
        cb.text = text
        cb.setTextColor(cInk)
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        cb.isChecked = on
        cb.minHeight = dp(44)
        cb.setOnCheckedChangeListener { _, v ->
            f(v)
            Engine.save(this)
        }
        return cb
    }

    /** 고르기 줄: 버튼 여러 개 중 하나 선택 */
    private fun choice(labels: Array<String>, current: Int, f: (Int) -> Unit): LinearLayout {
        val r = row()
        val btns = ArrayList<TextView>()
        fun paint(sel: Int) {
            for (i in btns.indices) {
                btns[i].background = round(if (i == sel) cInk else 0xFFF1F2F4.toInt(), 12)
                btns[i].setTextColor(if (i == sel) cWhite else cInk)
            }
        }
        for (i in labels.indices) {
            val b = tv(labels[i], 14f, cInk, true)
            b.gravity = Gravity.CENTER
            b.minHeight = dp(44)
            b.isClickable = true
            b.setOnClickListener {
                paint(i)
                f(i)
                Engine.save(this)
            }
            btns.add(b)
            val bp = LinearLayout.LayoutParams(0, wc, 1f)
            if (i > 0) bp.leftMargin = dp(8)
            r.addView(b, bp)
        }
        paint(current)
        return r
    }

    private fun buildVibCard(): View {
        val c = card()
        c.addView(tv("진동", 16f, cInk, true))
        c.addView(check("진동 사용", Engine.vibrateOn) { Engine.vibrateOn = it }, lp(mp, wc, 0f, 6))

        c.addView(tv("세기", 13f, cSub, true), lp(mp, wc, 0f, 10))
        c.addView(choice(arrayOf("약하게", "보통", "강하게"), Engine.vibStrength - 1) {
            Engine.vibStrength = it + 1
            Engine.testBuzz(this)
        }, lp(mp, wc, 0f, 6))

        c.addView(tv("언제 울릴까", 13f, cSub, true), lp(mp, wc, 0f, 14))
        c.addView(choice(arrayOf("근처부터", "아주 가까울 때만"), if (Engine.vibNear) 0 else 1) {
            Engine.vibNear = it == 0
        }, lp(mp, wc, 0f, 6))

        c.addView(tv("같은 기기 다시 울림 간격", 13f, cSub, true), lp(mp, wc, 0f, 14))
        val mins = intArrayOf(1, 2, 5, 10)
        var cur = mins.indexOf(Engine.cooldownMin)
        if (cur < 0) cur = 1
        c.addView(choice(arrayOf("1분", "2분", "5분", "10분"), cur) {
            Engine.cooldownMin = mins[it]
        }, lp(mp, wc, 0f, 6))

        c.addView(check("추적 중 톡톡 진동", Engine.vibTrack) { Engine.vibTrack = it }, lp(mp, wc, 0f, 10))

        val test = button("진동 시험", 0xFFF1F2F4.toInt(), cInk)
        test.setOnClickListener { Engine.testBuzz(this) }
        c.addView(test, lp(mp, wc, 0f, 8))
        return c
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
        val p = problem()
        val learning = Engine.learning(now)

        // 상단 칩
        if (p != null && !Engine.monitoring) {
            chip.text = "확인 필요"
            chip.setTextColor(cRed)
        } else if (!Engine.monitoring) {
            chip.text = "정지"
            chip.setTextColor(cSub)
        } else if (learning) {
            chip.text = "학습 중"
            chip.setTextColor(0xFF8A5A00.toInt())
        } else {
            chip.text = "● 감시 중"
            chip.setTextColor(cGreen)
        }

        // 기기 나누기
        val fresh = ArrayList<Dev>()
        val early = ArrayList<Dev>()
        val muted = ArrayList<Dev>()
        var mine = 0
        var nBle = 0
        var nWifi = 0
        var far = 0
        var offApple = 0
        for (d in Engine.devs.values) {
            if (d.kind == "WIFI") nWifi++ else nBle++
            if (d.follower) mine++
            if (d.info.icon == "찾기" && !Engine.isRisk(d) && now - d.lastSeen < 30000L) offApple++
            if (Engine.isFar(d, now)) far++
            if (d.muted && Engine.isRisk(d) && now - d.lastSeen < 30000L) {
                muted.add(d)
                continue
            }
            if (!Engine.isListed(d, now)) continue
            if (d.early) early.add(d) else fresh.add(d)
        }
        // 순서 고정: 새 기기는 최신이 위, 나머지는 처음 잡힌 순서
        fresh.sortWith(Comparator { a, b -> if (a.firstSeen != b.firstSeen) java.lang.Long.compare(b.firstSeen, a.firstSeen) else a.key.compareTo(b.key) })
        early.sortWith(Comparator { a, b -> if (a.firstSeen != b.firstSeen) java.lang.Long.compare(a.firstSeen, b.firstSeen) else a.key.compareTo(b.key) })
        muted.sortWith(Comparator { a, b -> if (a.firstSeen != b.firstSeen) java.lang.Long.compare(a.firstSeen, b.firstSeen) else a.key.compareTo(b.key) })

        // 상태 띠
        val lv = Engine.bandLevel(now)
        if (!Engine.monitoring) {
            band.background = round(cWhite, 24)
            bandTitle.setTextColor(cInk)
            bandTitle.text = "정지됨"
            bandSub.text = p ?: "시작을 누르고 폰을 주머니에 넣은 채 통로를 돌면 됩니다."
        } else if (learning) {
            val left = (Engine.WARMUP_MS - (now - Engine.startTime)) / 1000L
            band.background = round(0xFFFFF4D6.toInt(), 24)
            bandTitle.setTextColor(0xFF8A5A00.toInt())
            bandTitle.text = "학습 중 ${left}초"
            bandSub.text = "지금 잡히는 기기는 '처음부터 있던 기기'로 모아 둡니다. 평소처럼 걸어 다니세요."
        } else if (lv == 2) {
            band.background = round(0xFFFFE3DC.toInt(), 24)
            bandTitle.setTextColor(cRed)
            bandTitle.text = "아주 가까움"
            bandSub.text = "바로 근처에 의심 기기가 있습니다. 목록에서 눌러 추적하세요."
        } else if (lv == 1) {
            band.background = round(0xFFFFF4D6.toInt(), 24)
            bandTitle.setTextColor(0xFF8A5A00.toInt())
            bandTitle.text = "근처에 의심 기기"
            bandSub.text = "주변 자리를 살펴보세요."
        } else {
            band.background = round(0xFFE6F8EC.toInt(), 24)
            bandTitle.setTextColor(cGreen)
            bandTitle.text = "조용함"
            bandSub.text = "가까운 의심 기기가 없습니다."
        }

        btnVib.text = if (Engine.vibrateOn) "진동 켜짐" else "진동 꺼짐"
        btnVib.setTextColor(if (Engine.vibrateOn) cInk else cRed)
        btnStart.text = if (Engine.monitoring) "중지" else "시작"
        btnStart.background = round(if (Engine.monitoring) cWhite else cInk, 16)
        btnStart.setTextColor(if (Engine.monitoring) cInk else cWhite)

        newTitle.text = "새로 나타난 기기 " + fresh.size
        earlyHead.text = "처음부터 있던 기기 ${early.size}대   " + (if (showEarly) "접기 ▲" else "펼치기 ▼")
        mutedHead.text = "무시한 기기 ${muted.size}대   " + (if (showMuted) "접기 ▲" else "펼치기 ▼")
        mutedCard.visibility = if (muted.isEmpty()) View.GONE else View.VISIBLE
        footNote.text = "주변 블루투스 $nBle · 와이파이 $nWifi · 내 기기로 제외 $mine" +
            "\n목록에서 뺀 것: 멀리 있는 의심 기기 $far · 꺼졌거나 혼자 있는 애플 기기 $offApple" +
            (if (Engine.ignored.isNotEmpty()) " · 항상 무시 " + Engine.ignored.size else "") +
            "\n기기를 누르면 무엇인지와 위치 추적, '무시'를 누르면 이번 감시 동안 목록과 진동에서 빠집니다."

        if (!Engine.monitoring) {
            newKeys = fill(newList, ArrayList(), newKeys, "new", now, "시작하면 여기에 표시됩니다")
        } else if (learning) {
            newKeys = fill(newList, ArrayList(), newKeys, "new", now, "학습이 끝나면 새로 나타난 기기가 여기에 쌓입니다")
        } else {
            newKeys = fill(newList, fresh, newKeys, "new", now, "아직 새로 나타난 기기가 없습니다")
        }
        earlyKeys = fill(earlyList, if (showEarly) early else ArrayList(), earlyKeys, "early", now, null)
        mutedKeys = fill(mutedList, if (showMuted) muted else ArrayList(), mutedKeys, "muted", now, null)
    }

    /** 순서가 바뀌었을 때만 줄을 새로 만들고, 아니면 글자만 고친다 */
    private fun fill(box: LinearLayout, list: List<Dev>, prev: String, mode: String, now: Long, empty: String?): String {
        val max = if (list.size > 40) 40 else list.size
        val sb = StringBuilder()
        for (i in 0 until max) sb.append(list[i].key).append('|')
        // 빈 목록 문구가 바뀌어도 다시 그리도록 문구도 키에 넣는다
        val keys = (empty ?: "") + "#" + sb.toString()
        if (keys != prev) {
            box.removeAllViews()
            if (max == 0 && empty != null) box.addView(emptyRow(empty))
            for (i in 0 until max) {
                box.addView(devRow(list[i], mode))
                if (i < max - 1) box.addView(divider())
            }
        }
        for (i in 0 until max) {
            val rv = rowCache[list[i].key] ?: continue
            updateRow(rv, list[i], now)
        }
        return keys
    }

    private fun emptyRow(s: String): View {
        val e = tv(s, 14f, cSub, false)
        e.setPadding(0, dp(18), 0, dp(18))
        return e
    }

    private fun nearWord(rssi: Int): String {
        return if (rssi >= -50) "아주 가까움"
        else if (rssi >= Engine.nearTh) "가까움"
        else if (rssi >= -75) "보통"
        else "멂"
    }

    private fun devRow(d: Dev, mode: String): View {
        val r = row()
        r.setPadding(0, dp(12), 0, dp(12))
        r.isClickable = true

        val ic = tv(d.info.icon, 12f, cWhite, true)
        ic.gravity = Gravity.CENTER
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(if (mode == "muted") 0xFFD1D5DB.toInt() else d.info.color)
        ic.background = g
        r.addView(ic, LinearLayout.LayoutParams(dp(44), dp(44)))

        val mid = col()
        mid.setPadding(dp(12), 0, dp(8), 0)
        val cat = tv("", 16f, if (mode == "muted") cSub else cInk, true)
        cat.maxLines = 1
        cat.ellipsize = TextUtils.TruncateAt.END
        mid.addView(cat)
        val l2 = tv("", 13f, cSub, false)
        l2.maxLines = 1
        l2.ellipsize = TextUtils.TruncateAt.END
        mid.addView(l2, lp(wc, wc, 0f, 3))
        val l3 = tv("", 12f, cSub, false)
        l3.maxLines = 1
        mid.addView(l3, lp(wc, wc, 0f, 3))
        val word = tv("", 13f, cInk, true)
        word.maxLines = 1
        val num = tv("", 11f, cSub, false)
        val wr = row()
        wr.addView(word)
        num.setPadding(dp(6), 0, 0, 0)
        wr.addView(num)
        mid.addView(wr, lp(wc, wc, 0f, 4))
        r.addView(mid, LinearLayout.LayoutParams(0, wc, 1f))

        // 오른쪽 버튼: 무시 또는 되살리기
        val key = d.key
        val act = tv(if (mode == "muted") "되살리기" else "무시", 13f, cInk, true)
        act.gravity = Gravity.CENTER
        act.minHeight = dp(44)
        act.setPadding(dp(14), 0, dp(14), 0)
        act.background = round(0xFFF1F2F4.toInt(), 12)
        act.isClickable = true
        act.setOnClickListener { mute(key, mode != "muted") }
        r.addView(act)

        r.setOnClickListener { startTrack(key) }
        r.setOnLongClickListener {
            rowMenu(key)
            true
        }
        rowCache[key] = RowV(cat, l2, l3, word, num)
        return r
    }

    private fun updateRow(rv: RowV, d: Dev, now: Long) {
        rv.cat.text = d.info.category
        rv.l2.text = describe(d)
        val mins = (now - d.firstSeen) / 60000L
        val isNew = !d.early && now - d.firstSeen < 60000L
        rv.l3.text = (if (isNew) "NEW · " else "") + hhmm.format(Date(d.firstSeen)) + " 첫 감지" +
            (if (mins > 0) " · ${mins}분째" else "")
        rv.l3.setTextColor(if (isNew) cRed else cSub)
        val gone = now - d.lastSeen > 10000L
        val lv = Engine.level(d)
        rv.word.text = if (gone) "신호 끊김" else nearWord(d.rssi)
        rv.word.setTextColor(if (d.muted || gone) cSub else if (lv > 0) cRed else cInk)
        rv.num.text = if (gone) "" else d.rssi.toString() + " dBm"
    }

    /** 이번 감시 동안 무시하거나 되살린다 (주소가 바뀌어 이어 붙인 기기에도 그대로 적용) */
    private fun mute(key: String, on: Boolean) {
        val d = Engine.devs[key] ?: return
        d.muted = on
        Engine.addEvent(if (on) "무시" else "되살림", d.info.category, describe(d))
        render()
    }

    private fun rowMenu(key: String) {
        val d = Engine.devs[key] ?: return
        val items = arrayOf("무엇인지 보기·추적", if (d.muted) "되살리기" else "이번 감시 동안 무시", "다음에도 항상 무시(같은 종류·이름)")
        AlertDialog.Builder(this)
            .setTitle(d.info.category)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startTrack(key)
                    1 -> mute(key, !d.muted)
                    2 -> {
                        Engine.ignored.add("SIG:" + d.signature)
                        Engine.save(this)
                        render()
                    }
                }
            }
            .show()
    }

    private fun renderTrack() {
        val key = Engine.trackKey ?: return
        val d = Engine.devs[key]
        val now = System.currentTimeMillis()
        while (trackTimes.isNotEmpty() && now - trackTimes[0] > 30000L) {
            trackTimes.removeAt(0)
            trackVals.removeAt(0)
        }
        if (d == null) {
            trTitle.text = trackName
            trSub.text = "신호가 사라졌습니다"
            trWhy.text = "신호가 30초 넘게 잡히지 않아 정보를 지웠습니다."
            trNum.text = "--"
            trLabel.text = "신호 없음"
            trAge.text = ""
        } else {
            val rssi = if (trackVals.isNotEmpty()) trackVals[trackVals.size - 1] else d.rssi
            val ageMs = now - d.lastSeen
            trTitle.text = d.info.category
            trSub.text = describe(d) + " · " + hhmm.format(Date(d.firstSeen)) + " 첫 감지"
            val mins = (now - d.firstSeen) / 60000L
            val sb = StringBuilder()
            sb.append(d.info.why).append("\n\n")
            if (d.name.isNotEmpty()) sb.append("· 기기 이름: ").append(d.name).append("\n")
            sb.append("· 신호: ").append(d.kindLabel()).append(" · 주소 끝 ").append(d.key.takeLast(5)).append("\n")
            sb.append("· 처음 잡힘: ").append(hhmm.format(Date(d.firstSeen))).append(" (").append(mins).append("분 전)\n")
            sb.append("· 구분: ").append(if (d.early) "처음부터 있던 기기" else "감시 중 새로 나타난 기기")
            if (d.merged > 0) sb.append("\n· 주소가 바뀌어 같은 기기로 이어 붙임: ").append(d.merged).append("회")
            if (d.muted) sb.append("\n· 이번 감시 동안 무시 중")
            trWhy.text = sb.toString()
            trNum.text = rssi.toString()
            trNum.setTextColor(if (rssi >= Engine.nearTh) cRed else cInk)
            trLabel.text = if (ageMs > 4000L) "신호 끊김"
            else if (rssi >= -50) "아주 가까움"
            else if (rssi >= -62) "가까움"
            else if (rssi >= -75) "보통"
            else "멂"
            trAge.text = if (ageMs < 1000L) "방금 수신" else "${ageMs / 1000L}초 전 수신"
            trGauge.frac = (rssi + 90).toFloat() / 60f
            trGauge.invalidate()
        }
        trSpark.times = trackTimes.toLongArray()
        trSpark.values = trackVals.toIntArray()
        trSpark.threshold = Engine.nearTh
        trSpark.invalidate()
    }

    private fun typeColor(type: String): Int {
        return when (type) {
            "경보" -> 0xFFFFD3C7.toInt()
            "추적" -> 0xFFCDE7FF.toInt()
            "시작" -> 0xFFCFF3DA.toInt()
            "제외" -> 0xFFFFE9B0.toInt()
            else -> 0xFFE5E7EB.toInt()
        }
    }

    private fun renderLog() {
        val ev = Engine.events
        var alerts = 0
        var tracks = 0
        for (e in ev) {
            if (e.type == "경보") alerts++
            if (e.type == "추적") tracks++
        }
        val day = SimpleDateFormat("M월 d일", Locale.KOREA).format(Date())
        logSummary.text = "$day · 경보 ${alerts}건 · 추적 ${tracks}건"
        logList.removeAllViews()
        if (ev.isEmpty()) {
            logList.addView(emptyRow("아직 기록이 없습니다"))
            return
        }
        val first = if (ev.size > 200) ev.size - 200 else 0
        for (i in ev.size - 1 downTo first) {
            val e = ev[i]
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
        val ev = Engine.events
        if (ev.isEmpty()) {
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
            for (e in ev) {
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
