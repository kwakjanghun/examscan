package kr.examscan

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * 스캔 결과와 판단을 한곳에서 관리한다.
 * 스캔 콜백, 와이파이 수신, 타이머가 모두 메인 스레드에서 돌기 때문에 잠금 없이 쓴다.
 */
object Engine {
    const val WARMUP_MS = 60000L      // 시작 후 학습 시간: 이 동안은 울리지 않는다
    const val FOLLOW_WIN_MS = 90000L  // 이 시간 동안 계속 세게 잡히면 '감독관 소지 기기'

    val devs = HashMap<String, Dev>()
    val events = ArrayList<Ev>()
    val ignored = HashSet<String>()

    var monitoring = false
    var startTime = 0L
    var nearTh = -62
    var veryTh = -50
    var vibrateOn = true
    var vibStrength = 2        // 1 약하게, 2 보통, 3 강하게
    var vibNear = true         // false면 '아주 가까움'일 때만 울림
    var vibTrack = true        // 추적 중 톡톡 진동
    var cooldownMin = 2        // 같은 기기는 이 시간(분)에 한 번만 울림
    var trackKey: String? = null
    var bleOk = false
    var wifiOk = false

    fun load(c: Context) {
        val p = c.getSharedPreferences("examscan", Context.MODE_PRIVATE)
        nearTh = p.getInt("nearTh", -62)
        vibrateOn = p.getBoolean("vibrate", true)
        vibStrength = p.getInt("vibStrength", 2)
        vibNear = p.getBoolean("vibNear", true)
        vibTrack = p.getBoolean("vibTrack", true)
        cooldownMin = p.getInt("cooldownMin", 2)
        ignored.clear()
        ignored.addAll(p.getStringSet("ignored", HashSet()) ?: HashSet())
    }

    fun save(c: Context) {
        c.getSharedPreferences("examscan", Context.MODE_PRIVATE).edit()
            .putInt("nearTh", nearTh)
            .putBoolean("vibrate", vibrateOn)
            .putInt("vibStrength", vibStrength)
            .putBoolean("vibNear", vibNear)
            .putBoolean("vibTrack", vibTrack)
            .putInt("cooldownMin", cooldownMin)
            .putStringSet("ignored", HashSet(ignored))
            .apply()
    }

    fun learning(now: Long): Boolean = monitoring && now - startTime < WARMUP_MS

    fun isRisk(d: Dev): Boolean = d.info.color != Classifier.C_ETC

    fun isIgnored(d: Dev): Boolean = ignored.contains(d.key) || ignored.contains("SIG:" + d.signature)

    /** 경보 대상: 의심 종류, 무시 안 함, 감독관 소지 기기 아님, 최근에 잡힘 */
    fun isSuspect(d: Dev, now: Long): Boolean {
        return isRisk(d) && !isIgnored(d) && !d.muted && !d.follower && now - d.lastSeen < 10000L
    }

    /** 목록에 보일 기기: 의심 종류이고, 한 번이라도 근처 기준만큼 가까이 왔고, 30초 안에 잡힌 것 */
    fun isListed(d: Dev, now: Long): Boolean {
        return isRisk(d) && !isIgnored(d) && !d.muted && !d.follower &&
            now - d.lastSeen < 30000L && d.peak >= nearTh
    }

    /** 의심 종류지만 아직 가까이 온 적 없는 기기(멀리 있음) */
    fun isFar(d: Dev, now: Long): Boolean {
        return isRisk(d) && !isIgnored(d) && !d.muted && !d.follower &&
            now - d.lastSeen < 30000L && d.peak < nearTh
    }

    /** 지금 보이는 기기를 이번 감시 동안 모두 무시 */
    fun muteAll(onlyEarly: Boolean): Int {
        var n = 0
        for (d in devs.values) {
            if (onlyEarly && !d.early) continue
            if (!d.muted) {
                d.muted = true
                n++
            }
        }
        addEvent("무시", if (onlyEarly) "처음부터 있던 기기 무시" else "지금 보이는 기기 모두 무시", "${n}대")
        return n
    }

    fun unmuteAll() {
        for (d in devs.values) d.muted = false
    }

    fun level(d: Dev): Int {
        return if (d.rssi >= veryTh) 2 else if (d.rssi >= nearTh) 1 else 0
    }

    /**
     * 폰·이어폰은 블루투스 주소를 주기적으로 바꾼다.
     * 같은 종류의 기기가 방금 끊겼고 비슷한 세기로 새 주소가 나타나면 같은 기기로 보고 이어 붙인다.
     */
    private fun findRotated(kind: String, info: Info, rssi: Int, now: Long): Dev? {
        if (kind != "BLE") return null
        var best: Dev? = null
        var bestDiff = 99
        for (c in devs.values) {
            if (c.kind != "BLE" || c.info.category != info.category) continue
            val gap = now - c.lastSeen
            if (gap < 1500L || gap > 15000L) continue
            val diff = Math.abs(c.rssi - rssi)
            if (diff <= 12 && diff < bestDiff) {
                best = c
                bestDiff = diff
            }
        }
        return best
    }

    fun upsert(key: String, kind: String, name: String, info: Info, rssi: Int, now: Long, smooth: Boolean) {
        var d = devs[key]
        if (d == null) {
            val old = findRotated(kind, info, rssi, now)
            d = Dev(key, kind, name, info, rssi, old?.firstSeen ?: now, now)
            if (old != null) {
                d.early = old.early
                d.muted = old.muted
                d.follower = old.follower
                d.alertedAt = old.alertedAt
                d.alertLevel = old.alertLevel
                d.peak = old.peak
                d.merged = old.merged + 1
                d.sTimes.addAll(old.sTimes)
                d.sVals.addAll(old.sVals)
                if (name.isEmpty()) d.name = old.name
                if (trackKey == old.key) trackKey = key
                devs.remove(old.key)
            } else {
                d.early = !monitoring || learning(now)
            }
            devs[key] = d
        } else {
            d.rssi = if (smooth) (d.rssi * 2 + rssi) / 3 else rssi
            d.lastSeen = now
            if (name.isNotEmpty()) d.name = name
            d.info = info
        }
        d.sTimes.add(now)
        d.sVals.add(rssi)
        if (rssi > d.peak) d.peak = rssi
    }

    fun addEvent(type: String, title: String, sub: String) {
        events.add(Ev(System.currentTimeMillis(), type, title, sub))
        if (events.size > 2000) events.removeAt(0)
    }

    /** 감독관과 함께 움직이는 기기인지: 일정 시간 내내 끊김 없이 세게 잡혔는가 */
    private fun updateFollower(d: Dev, now: Long) {
        if (d.follower) {
            // 30초 넘게 안 잡히거나 확실히 약해지면 해제
            if (now - d.lastSeen > 30000L || d.rssi < nearTh - 12) d.follower = false
            return
        }
        if (now - d.firstSeen < FOLLOW_WIN_MS) return
        var n = 0
        var strong = 0
        var prev = now - FOLLOW_WIN_MS
        var maxGap = 0L
        for (i in d.sTimes.indices) {
            val t = d.sTimes[i]
            if (t < now - FOLLOW_WIN_MS) continue
            n++
            if (d.sVals[i] >= nearTh) strong++
            if (t - prev > maxGap) maxGap = t - prev
            prev = t
        }
        if (now - prev > maxGap) maxGap = now - prev
        if (n >= 6 && maxGap < 20000L && strong * 100 >= n * 85) {
            d.follower = true
            addEvent("제외", "내 기기로 판단", d.info.category + " · 계속 가까이 따라다님")
        }
    }

    /**
     * 1초마다 호출. 오래된 기기 정리, 소지 기기 판단, 경보 판단.
     * 새로 울려야 할 가장 높은 단계(0, 1, 2)를 돌려준다.
     */
    fun tick(now: Long): Int {
        val it = devs.values.iterator()
        while (it.hasNext()) {
            val d = it.next()
            val limit = if (d.kind == "WIFI") 90000L else 40000L
            if (now - d.lastSeen > limit && d.key != trackKey) {
                it.remove()
                continue
            }
            while (d.sTimes.isNotEmpty() && now - d.sTimes[0] > 150000L) {
                d.sTimes.removeAt(0)
                d.sVals.removeAt(0)
            }
            updateFollower(d, now)
        }
        if (!monitoring || learning(now) || trackKey != null) return 0

        val cool = cooldownMin * 60000L
        var fire = 0
        for (d in devs.values) {
            if (!isSuspect(d, now)) continue
            val lv = level(d)
            if (lv == 0) {
                if (now - d.alertedAt > cool) d.alertLevel = 0
                continue
            }
            if (lv > d.alertLevel || now - d.alertedAt > cool) {
                d.alertLevel = lv
                d.alertedAt = now
                val word = if (lv == 2) "아주 가까움" else "근처"
                addEvent("경보", d.info.category, word + " · " + d.rssi + " dBm · " + d.kindLabel())
                if (lv > fire && (lv == 2 || vibNear)) fire = lv
            }
        }
        return fire
    }

    /** 지금 화면 색 띠 단계: 0 조용함, 1 근처, 2 아주 가까움 */
    fun bandLevel(now: Long): Int {
        if (!monitoring || learning(now)) return 0
        var b = 0
        for (d in devs.values) {
            if (isSuspect(d, now)) {
                val lv = level(d)
                if (lv > b) b = lv
            }
        }
        return b
    }

    fun buzz(c: Context, pattern: LongArray) {
        if (!vibrateOn) return
        try {
            @Suppress("DEPRECATION")
            val v = c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val amp = when (vibStrength) {
                1 -> 70
                3 -> 255
                else -> 160
            }
            if (v.hasAmplitudeControl()) {
                // 짝수 칸은 쉬는 시간, 홀수 칸은 진동
                val a = IntArray(pattern.size) { if (it % 2 == 1) amp else 0 }
                v.vibrate(VibrationEffect.createWaveform(pattern, a, -1))
            } else {
                v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        } catch (e: Exception) {
        }
    }

    /** 설정 화면의 '시험 진동' 버튼용 */
    fun testBuzz(c: Context) {
        val was = vibrateOn
        vibrateOn = true
        buzz(c, PAT_NEAR)
        vibrateOn = was
    }

    val PAT_NEAR = longArrayOf(0L, 120L, 100L, 120L)
    val PAT_VERY = longArrayOf(0L, 400L, 150L, 400L, 150L, 400L)
}
