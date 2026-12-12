package kr.examscan

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** 추적 화면의 색 구간 눈금: 왼쪽은 멀다, 오른쪽은 가깝다 */
class GaugeView(c: Context) : View(c) {
    var frac: Float = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cols = intArrayOf(
        0xFF7B8CFF.toInt(), 0xFF2E9BFF.toInt(), 0xFF19C8C0.toInt(), 0xFF22C55E.toInt(),
        0xFFA3E635.toInt(), 0xFFFFB300.toInt(), 0xFFFF5A36.toInt()
    )

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = h * 0.5f
        val gap = h * 0.08f
        val sw = (w - gap * 6f) / 7f
        for (i in 0 until 7) {
            p.color = cols[i]
            val x = i * (sw + gap)
            canvas.drawRect(x, top, x + sw, h * 0.9f, p)
        }
        val m = h * 0.22f
        val x = (frac.coerceIn(0f, 1f) * (w - 2f * m)) + m
        val path = Path()
        path.moveTo(x - m, h * 0.08f)
        path.lineTo(x + m, h * 0.08f)
        path.lineTo(x, h * 0.42f)
        path.close()
        p.color = 0xFF1C1C1E.toInt()
        canvas.drawPath(path, p)
    }
}

/** 추적 화면의 최근 30초 꺾은선 */
class SparkView(c: Context) : View(c) {
    var times: LongArray = LongArray(0)
    var values: IntArray = IntArray(0)
    var threshold: Int = -70
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun yOf(v: Int): Float {
        val f = ((v + 95).toFloat() / 65f).coerceIn(0f, 1f)   // -95..-30
        return height * (0.95f - 0.9f * f)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val d = resources.displayMetrics.density
        dash.color = 0xFFD4380D.toInt()
        dash.style = Paint.Style.STROKE
        dash.strokeWidth = 1f * d
        dash.pathEffect = DashPathEffect(floatArrayOf(4f * d, 4f * d), 0f)
        val ty = yOf(threshold)
        canvas.drawLine(0f, ty, w, ty, dash)
        if (values.isEmpty()) return
        val now = System.currentTimeMillis()
        line.color = 0xFF22C55E.toInt()
        line.style = Paint.Style.STROKE
        line.strokeWidth = 2.5f * d
        line.strokeJoin = Paint.Join.ROUND
        val path = Path()
        var lastX = 0f
        var lastY = 0f
        for (i in values.indices) {
            val age = (now - times[i]).toFloat() / 30000f
            val x = w * (1f - age.coerceIn(0f, 1f))
            val y = yOf(values[i])
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            lastX = x
            lastY = y
        }
        canvas.drawPath(path, line)
        dot.color = 0xFFFF5A36.toInt()
        canvas.drawCircle(lastX, lastY, 4.5f * d, dot)
    }
}
