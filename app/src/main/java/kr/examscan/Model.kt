package kr.examscan

import android.os.ParcelUuid
import android.util.SparseArray

/** 화면과 기록에 쓰는 기기 한 대의 상태 */
class Dev(
    val key: String,      // WIFI:<BSSID> 또는 BLE:<주소>
    val kind: String,     // "WIFI" 또는 "BLE"
    var name: String,
    var info: Info,
    var rssi: Int,
    val firstSeen: Long,
    var lastSeen: Long
) {
    var alertedAt: Long = 0L
    var alertLevel: Int = 0
    var follower: Boolean = false
    val sTimes = ArrayList<Long>()
    val sVals = ArrayList<Int>()

    fun kindLabel(): String = if (kind == "WIFI") "와이파이" else "블루투스"

    /** "같은 유형 모두 무시"에 쓰는 묶음 키 */
    val signature: String
        get() = kind + "|" + info.category + "|" + name
}

/** 분류 결과: 종류 이름, 부가 설명, 아이콘 글자, 아이콘 색 */
class Info(val category: String, val detail: String, val icon: String, val color: Int)

/** 기록 한 줄 */
class Ev(val time: Long, val type: String, val title: String, val sub: String)

object Classifier {
    private val C_PHONE = 0xFFFF5A36.toInt()
    private val C_WIFI = 0xFFFFB300.toInt()
    private val C_EAR = 0xFF2E9BFF.toInt()
    private val C_WATCH = 0xFF22C55E.toInt()
    private val C_GLASS = 0xFF7B8CFF.toInt()
    private val C_ETC = 0xFFB0B5BD.toInt()

    /** 무작위(로컬 관리) MAC 주소인지: 폰 핫스팟은 대개 무작위 주소를 쓴다 */
    fun isLocalMac(mac: String): Boolean {
        if (mac.length < 2) return false
        val c = mac[1].lowercaseChar()
        return c == '2' || c == '6' || c == 'a' || c == 'e'
    }

    fun wifi(ssid: String, bssid: String, freq: Int): Info {
        val s = ssid.lowercase()
        val band = if (freq >= 5925) "6GHz" else if (freq >= 4900) "5GHz" else "2.4GHz"
        val local = isLocalMac(bssid)
        val shown = if (ssid.isEmpty()) "(이름 숨김)" else ssid
        val detail = band + " · " + shown
        if (ssid.startsWith("DIRECT-")) {
            return Info("기기 간 직접 연결", detail, "직결", C_GLASS)
        }
        val hot = listOf("galaxy", "iphone", "androidap", "android", "pixel", "핫스팟", "hotspot")
        for (h in hot) {
            if (s.contains(h)) return Info("폰 핫스팟 추정", detail, "핫스팟", C_WIFI)
        }
        if (local) {
            return Info("핫스팟·임시 와이파이 추정", detail, "핫스팟", C_WIFI)
        }
        return Info("공유기", detail, "WiFi", C_ETC)
    }

    private fun appleActivity(code: Int): String {
        return when (code) {
            0x03 -> "대기·잠금"
            0x05 -> "오디오 재생"
            0x07 -> "화면 켜짐"
            0x09 -> "영상 재생"
            0x0A -> "워치 착용"
            0x0B -> "방금 사용"
            0x0D -> "운전"
            0x0E -> "통화"
            else -> "미확인"
        }
    }

    fun ble(name: String?, mfg: SparseArray<ByteArray>?, uuids: List<ParcelUuid>?): Info {
        val n = (name ?: "").lowercase()

        // 1) 애플 기기: 제조사 코드 0x004C, 내용은 (종류, 길이, 데이터) 묶음의 연속
        val apple: ByteArray? = mfg?.get(0x004C)
        if (apple != null) {
            var i = 0
            var cat = "애플 기기"
            var detail = ""
            var icon = "애플"
            var color = C_PHONE
            while (i + 1 < apple.size) {
                val type = apple[i].toInt() and 0xFF
                val len = apple[i + 1].toInt() and 0xFF
                val p = i + 2
                when (type) {
                    0x02 -> { cat = "고정 비콘(iBeacon)"; icon = "비콘"; color = C_ETC }
                    0x07 -> { cat = "에어팟 계열 이어폰"; icon = "이어"; color = C_EAR }
                    0x12 -> { cat = "애플 '나의 찾기' 신호"; detail = "꺼졌거나 떨어진 애플 기기·태그"; icon = "찾기" }
                    0x10 -> {
                        cat = "아이폰·아이패드·맥 추정"
                        icon = "폰"
                        if (p < apple.size) {
                            val code = apple[p].toInt() and 0x0F
                            detail = appleActivity(code) + "(실험, 코드 " +
                                Integer.toHexString(code).uppercase() + ")"
                        }
                    }
                }
                i = p + len
            }
            return Info(cat, detail, icon, color)
        }

        // 2) 이름으로 판단
        val ear = listOf("buds", "airpods", "earbud", "wf-", "wh-", "jbl", "qcy", "tone", "soundcore")
        for (k in ear) if (n.contains(k)) return Info("무선 이어폰 추정", "", "이어", C_EAR)
        val watch = listOf("watch", "band", "fit", "amazfit", "garmin")
        for (k in watch) if (n.contains(k)) return Info("스마트워치·밴드 추정", "", "워치", C_WATCH)
        val glass = listOf("meta", "ray-ban", "rayban", "glass", "rokid", "xreal")
        for (k in glass) if (n.contains(k)) return Info("스마트안경 추정", "", "안경", C_GLASS)

        // 3) 제조사 코드
        if (mfg != null) {
            for (j in 0 until mfg.size()) {
                when (mfg.keyAt(j)) {
                    0x0075 -> return Info("삼성 기기", "폰·워치·버즈·태그", "삼성", C_PHONE)
                    0x00E0 -> return Info("구글 기기", "", "구글", C_PHONE)
                    0x0006 -> return Info("윈도우 PC", "", "PC", C_ETC)
                    0x01AB, 0x058E -> return Info("메타 기기", "안경일 수 있음", "안경", C_GLASS)
                }
            }
        }

        // 4) 서비스 UUID
        if (uuids != null) {
            for (u in uuids) {
                val s = u.toString().lowercase()
                if (s.startsWith("0000fe2c")) return Info("빠른 연결 기기", "이어폰 등", "이어", C_EAR)
                if (s.startsWith("0000fd5a") || s.startsWith("0000fd69")) return Info("삼성 찾기 신호", "", "찾기", C_PHONE)
                if (s.startsWith("0000feaa")) return Info("구글 찾기·비콘 신호", "", "찾기", C_PHONE)
            }
        }
        return Info("기타 블루투스 기기", "", "BT", C_ETC)
    }
}
