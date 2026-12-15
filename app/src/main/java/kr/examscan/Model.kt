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
    var early: Boolean = false     // 학습 중(처음부터) 잡힌 기기
    var muted: Boolean = false     // 이번 감시 동안 무시
    var peak: Int = -200           // 나타난 뒤 가장 센 신호
    var merged: Int = 0            // 주소가 바뀌어 이어 붙인 횟수
    val sTimes = ArrayList<Long>()
    val sVals = ArrayList<Int>()

    fun kindLabel(): String = if (kind == "WIFI") "와이파이" else "블루투스"

    /** "같은 유형 모두 무시"에 쓰는 묶음 키 */
    val signature: String
        get() = kind + "|" + info.category + "|" + name
}

/** 분류 결과: 종류 이름, 부가 설명, 아이콘 글자, 아이콘 색, 판단 근거 */
class Info(val category: String, val detail: String, val icon: String, val color: Int, val why: String)

/** 기록 한 줄 */
class Ev(val time: Long, val type: String, val title: String, val sub: String)

object Classifier {
    private val C_PHONE = 0xFFFF5A36.toInt()
    private val C_WIFI = 0xFFFFB300.toInt()
    private val C_EAR = 0xFF2E9BFF.toInt()
    private val C_WATCH = 0xFF22C55E.toInt()
    private val C_GLASS = 0xFF7B8CFF.toInt()
    val C_ETC = 0xFFB0B5BD.toInt()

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
            return Info("기기 간 직접 연결", detail, "직결", C_GLASS,
                "와이파이 이름이 DIRECT-로 시작합니다. 안경·카메라·프린터 등이 폰과 직접 연결할 때 쓰는 방식입니다.")
        }
        val hot = listOf("galaxy", "iphone", "androidap", "android", "pixel", "핫스팟", "hotspot")
        for (h in hot) {
            if (s.contains(h)) return Info("폰 핫스팟 추정", detail, "핫스팟", C_WIFI,
                "와이파이 이름에 '$h'가 들어 있습니다. 휴대폰 핫스팟의 기본 이름 형식입니다.")
        }
        if (local) {
            return Info("핫스팟·임시 와이파이 추정", detail, "핫스팟", C_WIFI,
                "공유기가 아닌 무작위 주소를 쓰는 와이파이입니다. 폰 핫스팟일 수 있지만, 일부 공유기도 이렇게 보일 수 있습니다.")
        }
        return Info("공유기", detail, "WiFi", C_ETC, "제조사 고유 주소를 쓰는 일반 공유기입니다.")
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
            var why = "애플 제조사 코드가 담긴 신호입니다."
            var nearby = false
            while (i + 1 < apple.size) {
                val type = apple[i].toInt() and 0xFF
                val len = apple[i + 1].toInt() and 0xFF
                val p = i + 2
                when (type) {
                    0x02 -> {
                        cat = "고정 비콘(iBeacon)"; icon = "비콘"; color = C_ETC
                        why = "위치 안내용 고정 비콘 신호입니다."
                    }
                    0x07 -> {
                        cat = "에어팟 계열 이어폰"; icon = "이어"; color = C_EAR
                        why = "애플 이어폰(에어팟·비츠)이 보내는 신호입니다."
                    }
                    0x12 -> if (!nearby) {
                        // 꺼졌거나 주인과 떨어진 기기의 신호: 컨닝에 쓸 수 없으므로 경보 대상에서 뺀다
                        cat = "애플 '나의 찾기' 신호"; detail = "꺼졌거나 혼자 있는 애플 기기·태그"; icon = "찾기"; color = C_ETC
                        why = "'나의 찾기'용 신호입니다. 전원이 꺼진 아이폰, 주인과 떨어진 아이패드·에어팟, 에어태그 등이 보냅니다. 사용 중인 기기가 아니어서 경보하지 않습니다."
                    }
                    0x10 -> {
                        nearby = true
                        color = C_PHONE
                        cat = "애플 폰·패드"
                        icon = "폰"
                        why = "애플 기기가 주변 기기에 자기 상태를 알리는 신호(Nearby Info)입니다. 주로 켜져 있는 아이폰·아이패드·맥이 보냅니다."
                        if (p < apple.size) {
                            val code = apple[p].toInt() and 0x0F
                            detail = "상태 " + appleActivity(code)
                            why = why + " 신호에 담긴 상태 값은 '" + appleActivity(code) + "'(코드 " +
                                Integer.toHexString(code).uppercase() + ")입니다. 상태 해석은 실험 단계라 틀릴 수 있습니다."
                        }
                    }
                }
                i = p + len
            }
            return Info(cat, detail, icon, color, why)
        }

        // 2) 이름으로 판단
        val ear = listOf("buds", "airpods", "earbud", "wf-", "wh-", "jbl", "qcy", "tone", "soundcore")
        for (k in ear) if (n.contains(k)) return Info("무선 이어폰 추정", "", "이어", C_EAR,
            "기기 이름에 '$k'가 들어 있습니다. 이어폰에 흔한 이름입니다.")
        val watch = listOf("watch", "band", "fit", "amazfit", "garmin")
        for (k in watch) if (n.contains(k)) return Info("스마트워치·밴드 추정", "", "워치", C_WATCH,
            "기기 이름에 '$k'가 들어 있습니다. 워치·밴드에 흔한 이름입니다.")
        val glass = listOf("meta", "ray-ban", "rayban", "glass", "rokid", "xreal")
        for (k in glass) if (n.contains(k)) return Info("스마트안경 추정", "", "안경", C_GLASS,
            "기기 이름에 '$k'가 들어 있습니다. 스마트안경에 흔한 이름입니다.")

        // 3) 제조사 코드
        if (mfg != null) {
            for (j in 0 until mfg.size()) {
                when (mfg.keyAt(j)) {
                    0x0075 -> return Info("삼성 기기", "폰·워치·버즈·태그·가전", "삼성", C_PHONE,
                        "삼성 제조사 코드가 담긴 신호입니다. 갤럭시 폰·워치·버즈·스마트태그뿐 아니라 TV·청소기 같은 가전일 수도 있습니다.")
                    0x00E0 -> return Info("구글 기기", "", "구글", C_PHONE, "구글 제조사 코드가 담긴 신호입니다.")
                    0x0006 -> return Info("윈도우 PC", "", "PC", C_ETC, "마이크로소프트 제조사 코드입니다. 주로 노트북·PC입니다.")
                    0x01AB, 0x058E -> return Info("메타 기기", "안경일 수 있음", "안경", C_GLASS,
                        "메타 제조사 코드가 담긴 신호입니다. 레이밴 메타 안경일 수 있습니다.")
                }
            }
        }

        // 4) 서비스 UUID
        if (uuids != null) {
            for (u in uuids) {
                val s = u.toString().lowercase()
                if (s.startsWith("0000fe2c")) return Info("빠른 연결 기기", "이어폰 등", "이어", C_EAR,
                    "구글 빠른 연결(Fast Pair) 신호입니다. 주로 무선 이어폰이 보냅니다.")
                if (s.startsWith("0000fd5a") || s.startsWith("0000fd69")) return Info("삼성 찾기 신호", "", "찾기", C_PHONE,
                    "삼성 '내 디바이스 찾기'용 신호입니다. 갤럭시 기기나 스마트태그가 보냅니다.")
                if (s.startsWith("0000feaa")) return Info("구글 찾기·비콘 신호", "", "찾기", C_PHONE,
                    "구글 '내 기기 찾기' 또는 비콘 신호입니다. 안드로이드 기기나 태그가 보냅니다.")
            }
        }
        val why = if (n.isNotEmpty()) "이름('$name')만으로는 종류를 알 수 없습니다." else "이름도 제조사 정보도 없는 신호입니다."
        return Info("기타 블루투스 기기", "", "BT", C_ETC, why)
    }
}
