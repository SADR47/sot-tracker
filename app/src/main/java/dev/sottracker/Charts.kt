package dev.sottracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

private fun Context.c(id: Int) = getColor(id)

/**
 * The home-screen ring. 100% = full circle. Shows remaining battery, then the drain since
 * unplugging split into screen-on and screen-off portions, then (dim) what was never charged.
 */
class RingGaugeView(ctx: Context) : View(ctx) {
    var level = 0f
    var startLevel = 0f
    var onDrop = 0.0
    var offDrop = 0.0
    var charging = false
    var big = ""
    var top = ""
    var sub = ""

    private val dp = resources.displayMetrics.density
    private val stroke = 16 * dp
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.BUTT
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = RectF()

    override fun onMeasure(w: Int, h: Int) {
        val size = min(MeasureSpec.getSize(w), (260 * dp).toInt())
        setMeasuredDimension(MeasureSpec.getSize(w), size)
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2 - stroke / 2 - 2 * dp
        box.set(cx - r, cy - r, cx + r, cy + r)

        arc.color = context.c(R.color.line)
        canvas.drawArc(box, 0f, 360f, false, arc)

        var a = -90f
        fun seg(pct: Double, color: Int) {
            if (pct <= 0) return
            val sweep = (pct * 3.6).toFloat()
            arc.color = color
            canvas.drawArc(box, a, sweep, false, arc)
            a += sweep
        }
        seg(level.toDouble(), context.c(R.color.accent))
        if (!charging) {
            // Scale the on/off split to the actual drop so the ring always adds up.
            val consumed = (startLevel - level).toDouble().coerceAtLeast(0.0)
            val tracked = onDrop + offDrop
            val k = if (tracked > 0) consumed / tracked else 0.0
            seg(onDrop * k, context.c(R.color.screen_on))
            seg(offDrop * k, context.c(R.color.screen_off))
        }

        txt.color = context.c(R.color.text2)
        txt.textSize = 14 * dp
        txt.typeface = Typeface.DEFAULT
        canvas.drawText(top, cx, cy - 30 * dp, txt)

        txt.color = context.c(R.color.text)
        txt.textSize = 40 * dp
        txt.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(big, cx, cy + 14 * dp, txt)

        txt.color = context.c(R.color.text2)
        txt.textSize = 14 * dp
        txt.typeface = Typeface.DEFAULT
        canvas.drawText(sub, cx, cy + 40 * dp, txt)
    }
}

/** Battery % over time for one cycle, with screen-on periods shaded. */
class CurveChartView(ctx: Context) : View(ctx) {
    var cycle: Cycle? = null
    var endTs = 0L

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * dp
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1 * dp }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * dp }
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (170 * dp).toInt())
    }

    /** x position the user is touching, or null. */
    private var touchX: Float? = null
    private val hideTouch = Runnable { touchX = null; invalidate() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                removeCallbacks(hideTouch)
                touchX = e.x
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                postDelayed(hideTouch, 2500)
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val c = cycle ?: return
        val left = 30 * dp
        val right = width - 4 * dp
        val topY = 8 * dp
        val bottom = height - 22 * dp
        val t0 = c.start
        val t1 = maxOf(endTs, c.end, t0 + 1)
        fun x(t: Long) = left + (right - left) * ((t - t0).toFloat() / (t1 - t0))
        fun y(l: Float) = bottom - (bottom - topY) * (l / 100f)

        // Screen-on shading
        fill.color = context.getColor(R.color.screen_on)
        fill.alpha = 70
        for (s in c.spans) if (s.screenOn) canvas.drawRect(x(s.start), topY, x(s.end), bottom, fill)

        // Grid + level labels
        grid.color = context.getColor(R.color.line)
        label.color = context.getColor(R.color.text2)
        label.textAlign = Paint.Align.RIGHT
        for (l in listOf(0f, 50f, 100f)) {
            canvas.drawLine(left, y(l), right, y(l), grid)
            canvas.drawText("${l.toInt()}", left - 6 * dp, y(l) + 4 * dp, label)
        }

        // Curve
        val pts = c.points
        if (pts.size >= 2) {
            val p = Path()
            p.moveTo(x(pts[0].first), y(pts[0].second))
            for (i in 1 until pts.size) {
                // Step-ish: hold level until the next reading, then move.
                p.lineTo(x(pts[i].first), y(pts[i - 1].second))
                p.lineTo(x(pts[i].first), y(pts[i].second))
            }
            val area = Path(p).apply {
                lineTo(x(pts.last().first), bottom); lineTo(x(pts[0].first), bottom); close()
            }
            fill.color = context.getColor(R.color.accent)
            fill.alpha = 14
            canvas.drawPath(area, fill)
            line.color = context.getColor(R.color.accent)
            canvas.drawPath(p, line)
        }

        // Time labels
        label.textAlign = Paint.Align.LEFT
        canvas.drawText(timeFmt.format(Date(t0)), left, height - 4 * dp, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(if (c.ongoing) "now" else timeFmt.format(Date(t1)), right, height - 4 * dp, label)
        label.textAlign = Paint.Align.CENTER
        canvas.drawText(timeFmt.format(Date((t0 + t1) / 2)), (left + right) / 2, height - 4 * dp, label)

        // Touch marker: time, level and screen state at that point
        val tx = touchX ?: return
        val xClamped = tx.coerceIn(left, right)
        val t = t0 + ((xClamped - left) / (right - left) * (t1 - t0)).toLong()
        val lvl = pts.lastOrNull { it.first <= t }?.second ?: pts.firstOrNull()?.second ?: return
        val on = c.spans.firstOrNull { t >= it.start && t < it.end }?.screenOn
        grid.color = context.getColor(R.color.text2)
        canvas.drawLine(xClamped, topY, xClamped, bottom, grid)
        fill.color = context.getColor(R.color.accent); fill.alpha = 255
        canvas.drawCircle(xClamped, y(lvl), 5 * dp, fill)
        val tip = "${timeFmt.format(Date(t))} · ${lvl.toInt()}%" + when (on) { true -> " · screen on"; false -> " · screen off"; null -> "" }
        tipPaint.color = context.getColor(R.color.text)
        val w = tipPaint.measureText(tip) + 16 * dp
        val bx = (xClamped - w / 2).coerceIn(0f, width - w)
        tipBox.set(bx, topY, bx + w, topY + 24 * dp)
        fill.color = context.getColor(R.color.surface2); fill.alpha = 240
        canvas.drawRoundRect(tipBox, 8 * dp, 8 * dp, fill)
        canvas.drawText(tip, bx + 8 * dp, topY + 16.5f * dp, tipPaint)
    }

    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * dp }
    private val tipBox = RectF()
}

/** Projected SOT per cycle as bars, with a dashed line at the average. */
class BarChartView(ctx: Context) : View(ctx) {
    /** (label, projected SOT ms). */
    var bars: List<Pair<String, Long>> = emptyList()
    var average = 0L

    private val dp = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * dp
        pathEffect = DashPathEffect(floatArrayOf(6 * dp, 5 * dp), 0f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * dp; textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (180 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val topY = 18 * dp
        val bottom = height - 20 * dp
        val maxV = maxOf(bars.maxOf { it.second }, average, 1L) * 1.1f
        val slot = width.toFloat() / bars.size
        val bw = min(slot * 0.62f, 28 * dp)
        label.color = context.getColor(R.color.text2)

        bars.forEachIndexed { i, (lbl, v) ->
            val cx = slot * i + slot / 2
            val h = (bottom - topY) * (v / maxV)
            rect.set(cx - bw / 2, bottom - h, cx + bw / 2, bottom)
            bar.color = context.getColor(if (v >= average) R.color.accent else R.color.screen_on)
            canvas.drawRoundRect(rect, 5 * dp, 5 * dp, bar)
            canvas.drawText(lbl, cx, height - 4 * dp, label)
        }
        if (average > 0) {
            val y = bottom - (bottom - topY) * (average / maxV)
            avgPaint.color = context.getColor(R.color.text2)
            canvas.drawLine(0f, y, width.toFloat(), y, avgPaint)
        }
    }
}
