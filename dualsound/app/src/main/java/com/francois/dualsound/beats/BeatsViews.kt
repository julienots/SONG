package com.francois.dualsound.beats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val ACCENT = 0xFF33C7FF.toInt()
private const val ACCENT2 = 0xFFFF5CA8.toInt()
private const val CARD = 0xFF1B2028.toInt()
private const val GRID = 0xFF2A313C.toInt()
private const val TEXT2 = 0xFF9AA5B1.toInt()

/** Forme d'onde : glisser pour défiler, pincer pour zoomer, toucher pour choisir un morceau. */
class WaveformView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var song: Stereo? = null
    private var peaksMin = FloatArray(0)
    private var peaksMax = FloatArray(0)
    private val bucket = 256

    var slices: SliceSet? = null
        set(v) { field = v; invalidate() }
    var selected = -1
        set(v) { field = v; invalidate() }
    /** Position du curseur posé par l'utilisateur (pour « Couper ici »). */
    var cursor = -1
        private set
    var playhead = -1
        set(v) { if (field != v) { field = v; invalidate() } }
    var beatOffset = 0
    var beatFrames = 0.0

    var onSliceTapped: ((index: Int, frame: Int) -> Unit)? = null

    private var viewStart = 0.0
    private var viewLen = 1.0

    private val wavePaint = Paint().apply { color = ACCENT; strokeWidth = 1f }
    private val selPaint = Paint().apply { color = 0x3333C7FF }
    private val cutPaint = Paint().apply { color = ACCENT2; strokeWidth = 2f }
    private val beatPaint = Paint().apply { color = GRID; strokeWidth = 1f }
    private val headPaint = Paint().apply { color = Color.WHITE; strokeWidth = 2f }
    private val cursorPaint = Paint().apply { color = 0xFFFFD54F.toInt(); strokeWidth = 2f }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TEXT2; textSize = 26f }

    fun setSong(s: Stereo?) {
        song = s
        if (s != null) {
            val n = (s.frames + bucket - 1) / bucket
            peaksMin = FloatArray(n); peaksMax = FloatArray(n)
            for (b in 0 until n) {
                var lo = 0f; var hi = 0f
                val end = min(s.frames, (b + 1) * bucket)
                for (i in b * bucket until end) {
                    val v = (s.l[i] + s.r[i]) * 0.5f
                    if (v < lo) lo = v; if (v > hi) hi = v
                }
                peaksMin[b] = lo; peaksMax[b] = hi
            }
            viewStart = 0.0; viewLen = s.frames.toDouble()
        }
        cursor = -1
        invalidate()
    }

    fun zoom(factor: Double, centerFrame: Double = viewStart + viewLen / 2) {
        val s = song ?: return
        val newLen = (viewLen / factor).coerceIn(SR * 0.05, s.frames.toDouble())
        viewStart = (centerFrame - (centerFrame - viewStart) * newLen / viewLen).coerceIn(0.0, s.frames - newLen)
        viewLen = newLen
        invalidate()
    }

    /** Recentre la vue sur le morceau [index]. */
    fun focusSlice(index: Int) {
        val set = slices ?: return
        val s = song ?: return
        val a = set.start(index); val b = set.end(index)
        if (a < viewStart || b > viewStart + viewLen) {
            viewStart = ((a + b) / 2.0 - viewLen / 2).coerceIn(0.0, max(0.0, s.frames - viewLen))
            invalidate()
        }
    }

    private fun xToFrame(x: Float) = (viewStart + x / width * viewLen).toInt()
    private fun frameToX(f: Double) = ((f - viewStart) / viewLen * width).toFloat()

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(d.scaleFactor.toDouble(), xToFrame(d.focusX).toDouble()); return true }
    })
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val s = song ?: return false
            viewStart = (viewStart + dx / width * viewLen).coerceIn(0.0, max(0.0, s.frames - viewLen))
            invalidate(); return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val s = song ?: return false
            val f = xToFrame(e.x).coerceIn(0, s.frames - 1)
            cursor = f
            val idx = slices?.indexAt(f) ?: -1
            onSliceTapped?.invoke(idx, f)
            invalidate(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoom(2.0, xToFrame(e.x).toDouble()); return true }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestures.onTouchEvent(event)
        return true
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(CARD)
        val s = song
        if (s == null) { c.drawText("Importe une musique pour voir sa forme d'onde", 20f, height / 2f, textPaint); return }
        val h = height.toFloat(); val mid = h / 2
        val set = slices
        if (set != null && selected in 0 until set.count) {
            c.drawRect(frameToX(set.start(selected).toDouble()), 0f, frameToX(set.end(selected).toDouble()), h, selPaint)
        }
        if (beatFrames > 0 && viewLen / beatFrames < 400) {
            var t = beatOffset.toDouble()
            while (t > viewStart) t -= beatFrames
            while (t < viewStart + viewLen) { val x = frameToX(t); c.drawLine(x, 0f, x, h, beatPaint); t += beatFrames }
        }
        val framesPerPx = viewLen / width
        for (x in 0 until width) {
            val a = (viewStart + x * framesPerPx).toInt(); val b = max(a + 1, (viewStart + (x + 1) * framesPerPx).toInt())
            var lo = 0f; var hi = 0f
            if (framesPerPx >= bucket) {
                for (k in a / bucket until min(peaksMin.size, b / bucket + 1)) { lo = min(lo, peaksMin[k]); hi = max(hi, peaksMax[k]) }
            } else {
                for (i in a until min(b, s.frames)) { val v = (s.l[i] + s.r[i]) * 0.5f; lo = min(lo, v); hi = max(hi, v) }
            }
            c.drawLine(x.toFloat(), mid - hi * mid * 0.95f, x.toFloat(), mid - lo * mid * 0.95f + 1, wavePaint)
        }
        if (set != null) {
            for (i in 1 until set.cuts.size - 1) {
                val x = frameToX(set.cuts[i].toDouble())
                if (x in 0f..width.toFloat()) c.drawLine(x, 0f, x, h, cutPaint)
            }
            if (set.count <= 400) for (i in 0 until set.count) {
                val x = frameToX(set.start(i).toDouble())
                if (x > -40 && x < width && (frameToX(set.end(i).toDouble()) - x) > 34) c.drawText("${i + 1}", x + 4, 26f, textPaint)
            }
        }
        if (cursor >= 0) { val x = frameToX(cursor.toDouble()); c.drawLine(x, 0f, x, h, cursorPaint) }
        if (playhead >= 0) { val x = frameToX(playhead.toDouble()); c.drawLine(x, 0f, x, h, headPaint) }
        val sec = viewStart / SR
        c.drawText("%d:%04.1f".format((sec / 60).toInt(), sec % 60), 8f, h - 10, textPaint)
    }
}

/** Grille du séquenceur : une ligne par piste, 16 pas. Toucher une case l'allume/l'éteint. */
class SequencerView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var pattern: Pattern? = null
        set(v) { field = v; requestLayout(); invalidate() }
    var currentStep = -1
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Note utilisée quand on allume une case d'une piste mélodique. */
    var defaultNoteFor: (Track) -> Int = { 60 }
    var onTrackLabelTapped: ((Int) -> Unit)? = null
    var onChanged: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val rowH = 40 * density
    private val labelW = 86 * density
    private val onPaint = Paint().apply { color = ACCENT }
    private val melPaint = Paint().apply { color = ACCENT2 }
    private val offPaint = Paint().apply { color = 0xFF262D38.toInt() }
    private val offBeatPaint = Paint().apply { color = 0xFF2F3846.toInt() }
    private val headPaint = Paint().apply { color = 0x44FFFFFF }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12 * density }
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 9 * density; textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rows = pattern?.tracks?.size ?: 0
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (max(1, rows) * rowH).toInt())
    }

    private fun cellW() = (width - labelW) / STEPS

    override fun onDraw(c: Canvas) {
        val p = pattern ?: return
        val cw = cellW()
        for ((r, t) in p.tracks.withIndex()) {
            val top = r * rowH
            var name = t.name
            while (labelPaint.measureText(name) > labelW - 8 && name.length > 3) name = name.dropLast(2) + "…"
            c.drawText(name, 4 * density, top + rowH / 2 + 5 * density, labelPaint)
            for (s in 0 until STEPS) {
                val left = labelW + s * cw
                rect.set(left + 2, top + 3, left + cw - 2, top + rowH - 3)
                val v = t.steps[s]
                val paint = when {
                    v != OFF -> if (t.source.melodic || (t.source is SoundSource.Slice && v != 60)) melPaint else onPaint
                    (s / 4) % 2 == 0 -> offPaint
                    else -> offBeatPaint
                }
                c.drawRoundRect(rect, 6f, 6f, paint)
                if (v != OFF && (t.source.melodic || t.source is SoundSource.Slice && v != 60)) {
                    val label = if (t.source is SoundSource.Slice) (if (v > 60) "+" else "") + (v - 60) else NOTE_NAMES_FR[v % 12].take(3)
                    c.drawText(label, rect.centerX(), rect.centerY() + 3 * density, notePaint)
                }
                if (s == currentStep) c.drawRoundRect(rect, 6f, 6f, headPaint)
            }
        }
    }

    private var downX = 0f; private var downY = 0f
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val p = pattern ?: return false
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; return true }
            MotionEvent.ACTION_UP -> {
                if (abs(e.x - downX) > 20 * density || abs(e.y - downY) > 20 * density) return true
                val r = (e.y / rowH).toInt()
                if (r !in p.tracks.indices) return true
                if (e.x < labelW) { onTrackLabelTapped?.invoke(r); return true }
                val s = ((e.x - labelW) / cellW()).toInt().coerceIn(0, STEPS - 1)
                val t = p.tracks[r]
                t.steps[s] = if (t.steps[s] == OFF) defaultNoteFor(t) else OFF
                invalidate(); onChanged?.invoke()
                return true
            }
        }
        return true
    }
}
