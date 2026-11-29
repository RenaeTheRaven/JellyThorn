/*
 * Now Playing on the AYN Thor's bottom screen, in the Jelly5 look: the artwork, the title, a progress bar
 * to scrub by touch, the transport buttons, and for video the audio / subtitle / speed menus and the
 * "Skip intro" button. The top screen keeps the picture and the controller.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.Date
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shows [NowPlaying.current] on the bottom screen while the activity is started.
 * It waits for a bottom-screen keyboard to close rather than cover it.
 */
class BottomScreenNowPlaying(private val activity: ComponentActivity) : DefaultLifecycleObserver, KoinComponent {
    private val imageLoader: ImageLoader by inject()
    private val handler = Handler(Looper.getMainLooper())
    private var collectJob: Job? = null
    private var source: NowPlayingSource? = null
    private var presentation: PanelPresentation? = null
    private var artKey: String? = null
    private var inactiveSince = 0L

    private val tick = object : Runnable {
        override fun run() {
            update()
            if (source != null) handler.postDelayed(this, TICK_MS)
        }
    }

    private val showing: () -> Boolean = { presentation?.isShowing == true }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        BottomScreen.panels += showing
        collectJob = activity.lifecycleScope.launch {
            NowPlaying.current.collect { s ->
                source = s
                artKey = null
                inactiveSince = 0L
                handler.removeCallbacks(tick)
                if (s != null) tick.run() else hide()
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        collectJob?.cancel()
        collectJob = null
        handler.removeCallbacks(tick)
        source = null
        hide()
        BottomScreen.panels -= showing
    }

    override fun onDestroy(owner: LifecycleOwner) {
        hide()
        presentation = null
    }

    private fun hide() {
        presentation?.let { if (it.isShowing) it.dismiss() }
        artKey = null
    }

    @Suppress("ReturnCount")
    private fun update() {
        val s = source ?: return hide()
        val now = SystemClock.uptimeMillis()
        if (s.isActive) {
            inactiveSince = 0L
        } else if (inactiveSince == 0L) {
            inactiveSince = now
        }
        // ride out the gap between two tracks or episodes
        if (!s.isActive && now - inactiveSince > INACTIVE_GRACE_MS) return hide()

        var p = presentation
        if (p == null || !p.isShowing) {
            if (BottomScreen.keyboardsOpen > 0) return
            val display = BottomScreen.display(activity) ?: return
            if (p == null || p.display.displayId != display.displayId) {
                p?.dismiss()
                p = PanelPresentation(activity, display)
                presentation = p
            }
            try {
                p.show()
            } catch (e: WindowManager.InvalidDisplayException) {
                Timber.w(e, "Bottom screen went away")
                presentation = null
                return
            }
            artKey = null
        }
        p.panel.source = s
        if (s.artKey != artKey) {
            artKey = s.artKey
            loadArt(s, p)
        }
        p.panel.invalidate()
    }

    private fun loadArt(s: NowPlayingSource, p: PanelPresentation) {
        val key = s.artKey
        when (val art = s.art) {
            null -> p.setArt(null)
            is Bitmap -> p.setArt(art)
            else -> imageLoader.enqueue(
                ImageRequest.Builder(activity)
                    .data(art)
                    .allowHardware(false)
                    .target(
                        onSuccess = { image -> if (artKey == key) p.setArt(image.toBitmap()) },
                        onError = {
                            Timber.w("Now Playing art didn't load: %s", art)
                            if (artKey == key) p.setArt(null)
                        },
                    )
                    .build(),
            )
        }
    }

    private class PanelPresentation(context: Context, display: Display) : Presentation(context, display) {
        lateinit var panel: NowPlayingView
        private lateinit var backdrop: ImageView

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Never take focus from the app on the top screen: touches still arrive
            window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            Glass.load(context)
            val match = FrameLayout.LayoutParams.MATCH_PARENT
            backdrop = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = BACKDROP_ALPHA
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(RenderEffect.createBlurEffect(BACKDROP_BLUR, BACKDROP_BLUR, Shader.TileMode.CLAMP))
                }
            }
            val shade = View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(90, 7, 7, 10), Color.argb(210, 7, 7, 10), Color.rgb(7, 7, 10)),
                )
            }
            panel = NowPlayingView(context)
            val root = FrameLayout(context).apply {
                setBackgroundColor(Glass.BG_BOTTOM)
                addView(backdrop, FrameLayout.LayoutParams(match, match))
                addView(shade, FrameLayout.LayoutParams(match, match))
                addView(panel, FrameLayout.LayoutParams(match, match))
            }
            setContentView(root)
        }

        fun setArt(bitmap: Bitmap?) {
            backdrop.setImageBitmap(bitmap)
            panel.art = bitmap
        }
    }

    private companion object {
        const val TICK_MS = 250L
        const val INACTIVE_GRACE_MS = 4000L
        const val BACKDROP_ALPHA = 0.55f
        const val BACKDROP_BLUR = 90f
    }
}

/** The panel, drawn to fill the bottom screen and driven by touch. */
@SuppressLint("ViewConstructor")
class NowPlayingView(context: Context) : View(context) {
    var source: NowPlayingSource? = null
    var art: Bitmap? = null
        set(v) {
            field = v
            invalidate()
        }

    private sealed class Act {
        object Previous : Act()
        object Rewind : Act()
        object PlayPause : Act()
        object FastForward : Act()
        object Next : Act()
        object Stop : Act()
        object Skip : Act()
        object Bar : Act()
        data class Menu(val menu: NowPlayingMenu) : Act()
        data class Row(val id: Int) : Act()
        object SheetInside : Act()
        object SheetOutside : Act()
    }

    private class Hit(val rect: RectF, val act: Act)

    private val hits = ArrayList<Hit>()
    private var pressed: Act? = null
    private var scrubbing = false
    private var scrubMs = 0L
    private var pendingSeekMs = -1L
    private var pendingSeekUntil = 0L
    private var barRect = RectF()

    private var sheet: NowPlayingMenu? = null
    private var sheetScroll = 0f
    private var sheetMaxScroll = 0f
    private var sheetList = RectF()
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()

    // ---- drawing ----

    @Suppress("LongMethod")
    override fun onDraw(c: Canvas) {
        val s = source ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        val u = min(w, h) / 100f
        val pad = 6f * u
        hits.clear()

        // Header: what's going on, and the time
        val head = Glass.text(2.8f * u, Glass.TEXT3).apply { letterSpacing = 0.14f }
        val status = when {
            s.isBuffering -> "LOADING"
            s.isPlaying -> "NOW PLAYING"
            else -> "PAUSED"
        }
        c.drawText(status, pad, pad + 2.8f * u, head)
        val clock = Glass.text(3.4f * u, Glass.TEXT2).apply { textAlign = Paint.Align.RIGHT }
        c.drawText(android.text.format.DateFormat.getTimeFormat(context).format(Date()), w - pad, pad + 3f * u, clock)

        // Laid out from the bottom up; the artwork and title share what's left
        val pillH = 12f * u
        val pillsTop = h - pad - pillH
        val playD = 19f * u
        val smallD = 13f * u
        val transportCy = pillsTop - 5f * u - playD / 2f
        val timesBase = transportCy - playD / 2f - 4.5f * u
        val barY = timesBase - 5.5f * u

        // Artwork on the left, as tall as the space allows
        val top = pad + 8f * u
        val heroBottom = barY - 7f * u
        val artArea = RectF(pad, top, pad + (w - 2 * pad) * ART_MAX_WIDTH, heroBottom)
        val artRect = drawArt(c, artArea, u)

        // Title, subtitle and "Skip intro" beside it, centred on it
        val textLeft = artRect.right + 5f * u
        val textWidth = (w - pad - textLeft).toInt().coerceAtLeast(1)
        val titlePaint = TextPaint(Glass.text(5.6f * u, Glass.TEXT))
        val title = StaticLayout.Builder.obtain(s.title, 0, s.title.length, titlePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(0f, 0.92f)
            .build()
        val subPaint = TextPaint(Glass.text(3.5f * u, Glass.TEXT2, bold = false))
        val subtitle = TextUtils.ellipsize(s.subtitle, subPaint, textWidth.toFloat(), TextUtils.TruncateAt.END).toString()
        val skipLabel = s.skipLabel
        val subH = if (subtitle.isNotEmpty()) 6f * u else 0f
        val skipH = if (skipLabel != null) 13f * u else 0f
        val blockTop = artRect.centerY() - (title.height + subH + skipH) / 2f
        c.save()
        c.translate(textLeft, blockTop)
        title.draw(c)
        c.restore()
        if (subtitle.isNotEmpty()) c.drawText(subtitle, textLeft, blockTop + title.height + 4.6f * u, subPaint)
        if (skipLabel != null) drawSkip(c, textLeft, blockTop + title.height + subH + 4f * u, skipLabel, u)

        drawProgress(c, s, pad, w - pad, barY, timesBase, u)
        drawTransport(c, s, w, transportCy, smallD, playD, u)
        drawPills(c, s, pad, w - pad, pillsTop, pillH, u)
        sheet?.let { drawSheet(c, s, it, w, h, pad, u) }
    }

    private fun drawArt(c: Canvas, area: RectF, u: Float): RectF {
        if (area.height() < 10f * u) return RectF(area.left, area.centerY(), area.left, area.centerY())
        val bmp = art
        val aspect = when {
            bmp != null && bmp.height > 0 -> bmp.width.toFloat() / bmp.height
            source?.isVideo == true -> 16f / 9f
            else -> 1f
        }
        var aw = area.width()
        var ah = aw / aspect
        if (ah > area.height()) {
            ah = area.height()
            aw = ah * aspect
        }
        val r = RectF(area.left, area.centerY() - ah / 2f, area.left + aw, area.centerY() + ah / 2f)
        val radius = 3f * u
        if (bmp == null) {
            Glass.pane(c, r, radius)
            val note = Glass.text(r.height() * 0.3f, Glass.TEXT3).apply { textAlign = Paint.Align.CENTER }
            c.drawText(if (source?.isVideo == true) "▶" else "♪", r.centerX(), r.centerY() - (note.ascent() + note.descent()) / 2f, note)
            return r
        }
        fill.shader = null
        fill.color = Color.argb(110, 0, 0, 0)
        c.drawRoundRect(r.left, r.top + 1.5f * u, r.right, r.bottom + 1.5f * u, radius, radius, fill)
        c.save()
        path.reset()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        c.clipPath(path)
        c.drawBitmap(bmp, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
        c.restore()
        return r
    }

    private fun drawSkip(c: Canvas, left: Float, top: Float, label: String, u: Float) {
        val p = Glass.text(3.8f * u, Color.rgb(12, 12, 16))
        val pw = p.measureText(label) + 12f * u
        val ph = 9.5f * u
        val r = RectF(left, top, left + pw, top + ph)
        val lift = if (pressed == Act.Skip) 1f else 0f
        fill.shader = null
        fill.color = Color.argb(90, 0, 0, 0)
        c.drawRoundRect(r.left, r.top + 0.8f * u, r.right, r.bottom + 0.8f * u, ph / 2, ph / 2, fill)
        fill.color = Color.argb((242 - 40 * lift).toInt(), 255, 255, 255)
        c.drawRoundRect(r, ph / 2f, ph / 2f, fill)
        p.textAlign = Paint.Align.CENTER
        c.drawText(label, r.centerX(), r.centerY() - (p.ascent() + p.descent()) / 2f, p)
        hits += Hit(r, Act.Skip)
    }

    private fun drawProgress(c: Canvas, s: NowPlayingSource, left: Float, right: Float, y: Float, timesBase: Float, u: Float) {
        val duration = s.durationMs
        val now = SystemClock.uptimeMillis()
        val position = when {
            scrubbing -> scrubMs
            pendingSeekMs >= 0 && now < pendingSeekUntil -> pendingSeekMs
            else -> s.positionMs
        }
        val frac = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val thick = if (scrubbing) 1.6f * u else 1.1f * u
        barRect = RectF(left, y - thick / 2f, right, y + thick / 2f)
        fill.shader = null
        fill.color = Color.argb(60, 255, 255, 255)
        c.drawRoundRect(barRect, thick / 2f, thick / 2f, fill)
        fill.color = Glass.TEXT
        c.drawRoundRect(left, barRect.top, left + (right - left) * frac, barRect.bottom, thick / 2f, thick / 2f, fill)
        // chapters: small gaps in the bar
        if (duration > 0) {
            fill.color = Color.argb(200, 7, 7, 10)
            for (ch in s.chaptersMs) {
                if (ch <= 0 || ch >= duration) continue
                val x = left + (right - left) * ch / duration
                c.drawRect(x - 0.25f * u, barRect.top - 0.1f, x + 0.25f * u, barRect.bottom + 0.1f, fill)
            }
        }
        if (s.canSeek && duration > 0) {
            val kx = left + (right - left) * frac
            fill.color = Glass.TEXT
            c.drawCircle(kx, y, if (scrubbing) 3f * u else 2f * u, fill)
            hits += Hit(RectF(left - 3f * u, y - 6f * u, right + 3f * u, y + 6f * u), Act.Bar)
        }
        val tp = Glass.text(3.2f * u, if (scrubbing) Glass.TEXT else Glass.TEXT2, bold = false)
        c.drawText(formatTime(position), left, timesBase, tp)
        if (duration > 0) {
            tp.textAlign = Paint.Align.RIGHT
            c.drawText("-" + formatTime(duration - position), right, timesBase, tp)
        }
    }

    private fun drawTransport(c: Canvas, s: NowPlayingSource, w: Float, cy: Float, smallD: Float, playD: Float, u: Float) {
        val gap = 4.5f * u
        val total = 4 * smallD + playD + 4 * gap
        var x = (w - total) / 2f
        val buttons = listOf(
            Triple(Act.Previous, smallD, s.hasPrevious || s.isVideo),
            Triple(Act.Rewind, smallD, s.canSeek || s.isVideo),
            Triple(Act.PlayPause, playD, true),
            Triple(Act.FastForward, smallD, s.canSeek || s.isVideo),
            Triple(Act.Next, smallD, s.hasNext),
        )
        for ((act, d, enabled) in buttons) {
            val r = RectF(x, cy - d / 2f, x + d, cy + d / 2f)
            x += d + gap
            val down = pressed == act
            val iconColor: Int
            if (act == Act.PlayPause) {
                fill.shader = null
                fill.color = Color.argb(90, 0, 0, 0)
                c.drawCircle(r.centerX(), r.centerY() + 1f * u, d / 2f, fill)
                fill.color = if (down) Color.rgb(200, 200, 206) else Color.rgb(245, 245, 247)
                c.drawCircle(r.centerX(), r.centerY(), d / 2f, fill)
                iconColor = Color.rgb(12, 12, 16)
            } else {
                Glass.pane(c, r, d / 2f, lift = if (down) 0.8f else 0f)
                iconColor = if (enabled) Glass.TEXT else Glass.TEXT3
            }
            val ir = d * if (act == Act.PlayPause) 0.27f else 0.25f
            drawIcon(c, act, r.centerX(), r.centerY(), ir, iconColor, s)
            if (enabled) hits += Hit(RectF(r.left - gap / 2, r.top - gap / 2, r.right + gap / 2, r.bottom + gap / 2), act)
        }
    }

    private fun drawIcon(c: Canvas, act: Act, cx: Float, cy: Float, r: Float, color: Int, s: NowPlayingSource) {
        iconPaint.color = color
        iconPaint.strokeWidth = r * 0.14f
        path.reset()
        fun tri(tipX: Float, baseX: Float, half: Float) {
            path.moveTo(baseX, cy - half)
            path.lineTo(tipX, cy)
            path.lineTo(baseX, cy + half)
            path.close()
        }
        when (act) {
            Act.PlayPause -> if (s.isPlaying || s.isBuffering) {
                val bw = r * 0.42f
                val bh = r * 1.0f
                val g = r * 0.38f
                c.drawRoundRect(cx - g / 2 - bw, cy - bh, cx - g / 2, cy + bh, bw * 0.3f, bw * 0.3f, iconPaint)
                c.drawRoundRect(cx + g / 2, cy - bh, cx + g / 2 + bw, cy + bh, bw * 0.3f, bw * 0.3f, iconPaint)
            } else {
                tri(cx + r * 0.95f, cx - r * 0.6f, r * 0.95f)
            }
            Act.Previous -> {
                c.drawRoundRect(cx - r * 0.85f, cy - r * 0.75f, cx - r * 0.6f, cy + r * 0.75f, r * 0.1f, r * 0.1f, iconPaint)
                tri(cx - r * 0.5f, cx + r * 0.75f, r * 0.75f)
            }
            Act.Next -> {
                c.drawRoundRect(cx + r * 0.6f, cy - r * 0.75f, cx + r * 0.85f, cy + r * 0.75f, r * 0.1f, r * 0.1f, iconPaint)
                tri(cx + r * 0.5f, cx - r * 0.75f, r * 0.75f)
            }
            Act.Rewind -> {
                tri(cx - r * 0.95f, cx, r * 0.65f)
                tri(cx, cx + r * 0.95f, r * 0.65f)
            }
            Act.FastForward -> {
                tri(cx + r * 0.95f, cx, r * 0.65f)
                tri(cx, cx - r * 0.95f, r * 0.65f)
            }
            else -> Unit
        }
        if (!path.isEmpty) c.drawPath(path, iconPaint)
    }

    private fun drawPills(c: Canvas, s: NowPlayingSource, left: Float, right: Float, top: Float, ph: Float, u: Float) {
        val items: List<Act> = s.menus.map { Act.Menu(it) } + Act.Stop
        val gap = 2.5f * u
        val pw = (right - left - gap * (items.size - 1)) / items.size
        var x = left
        for (act in items) {
            val r = RectF(x, top, x + pw, top + ph)
            x += pw + gap
            Glass.pane(c, r, 3.5f * u, lift = if (pressed == act) 0.8f else 0f)
            val p = TextPaint(Glass.text(3.4f * u, Glass.TEXT)).apply { textAlign = Paint.Align.CENTER }
            if (act is Act.Menu) {
                // the menu's name small on top, what's chosen below
                val label = Glass.text(2.4f * u, Glass.TEXT3).apply {
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.12f
                }
                c.drawText(act.menu.title.uppercase(), r.centerX(), r.top + ph * 0.36f, label)
                val chosen = s.options(act.menu).firstOrNull { it.checked }?.title?.let(::shortTrackName) ?: "—"
                val shown = TextUtils.ellipsize(chosen, p, pw - 4f * u, TextUtils.TruncateAt.END).toString()
                c.drawText(shown, r.centerX(), r.top + ph * 0.74f, p)
            } else {
                c.drawText("Stop", r.centerX(), r.centerY() - (p.ascent() + p.descent()) / 2f, p)
            }
            hits += Hit(r, act)
        }
    }

    @Suppress("LongParameterList")
    private fun drawSheet(c: Canvas, s: NowPlayingSource, menu: NowPlayingMenu, w: Float, h: Float, pad: Float, u: Float) {
        hits.clear() // the sheet takes every touch while it's up
        hits += Hit(RectF(0f, 0f, w, h), Act.SheetOutside)
        fill.shader = null
        fill.color = Color.argb(150, 0, 0, 0)
        c.drawRect(0f, 0f, w, h, fill)

        val options = s.options(menu)
        val rowH = 10f * u
        val headH = 13f * u
        val bottom = h - pad
        val top = max(pad + 6f * u, bottom - headH - rowH * options.size - 3f * u)
        val r = RectF(pad, top, w - pad, bottom)
        Glass.pane(c, r, 4f * u, base = Color.argb(235, 24, 26, 34))
        hits += Hit(r, Act.SheetInside)
        c.drawText(menu.title, r.left + 5f * u, r.top + 8.5f * u, Glass.text(4.4f * u, Glass.TEXT))

        sheetList = RectF(r.left, r.top + headH, r.right, r.bottom - 1.5f * u)
        sheetMaxScroll = max(0f, rowH * options.size - sheetList.height())
        sheetScroll = sheetScroll.coerceIn(0f, sheetMaxScroll)
        c.save()
        c.clipRect(sheetList)
        val tp = TextPaint(Glass.text(3.8f * u, Glass.TEXT, bold = false))
        var y = sheetList.top - sheetScroll
        for (o in options) {
            val row = RectF(r.left + 2f * u, y, r.right - 2f * u, y + rowH)
            y += rowH
            if (row.bottom < sheetList.top || row.top > sheetList.bottom) continue
            val act = Act.Row(o.id)
            if (o.checked || pressed == act) {
                fill.color = Color.argb(if (pressed == act) 70 else 38, 255, 255, 255)
                c.drawRoundRect(row, 2.5f * u, 2.5f * u, fill)
            }
            val label = TextUtils.ellipsize(o.title, tp, row.width() - 14f * u, TextUtils.TruncateAt.END).toString()
            c.drawText(label, row.left + 3f * u, row.centerY() - (tp.ascent() + tp.descent()) / 2f, tp)
            if (o.checked) {
                val ck = Glass.text(4.2f * u, Glass.TEXT).apply { textAlign = Paint.Align.RIGHT }
                c.drawText("✓", row.right - 3f * u, row.centerY() - (ck.ascent() + ck.descent()) / 2f, ck)
            }
            val visible = RectF(row)
            if (visible.intersect(sheetList)) hits += Hit(visible, act)
        }
        c.restore()
    }

    // ---- touch ----

    private fun hitAt(x: Float, y: Float): Act? = hits.lastOrNull { it.rect.contains(x, y) }?.act

    private fun scrubAt(x: Float): Long {
        val d = source?.durationMs ?: 0
        val f = ((x - barRect.left) / barRect.width()).coerceIn(0f, 1f)
        return (d * f).toLong()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = source ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.y
                lastY = e.y
                dragging = false
                val act = hitAt(e.x, e.y)
                if (act == Act.Bar) {
                    scrubbing = true
                    scrubMs = scrubAt(e.x)
                    pressed = null
                } else {
                    pressed = act
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrubbing) {
                    scrubMs = scrubAt(e.x)
                } else if (sheet != null && sheetList.contains(e.x, downY)) {
                    if (!dragging && abs(e.y - downY) > touchSlop) {
                        dragging = true
                        pressed = null
                    }
                    if (dragging) sheetScroll = (sheetScroll - (e.y - lastY)).coerceIn(0f, sheetMaxScroll)
                }
                lastY = e.y
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (scrubbing) {
                    scrubbing = false
                    s.seekTo(scrubMs)
                    pendingSeekMs = scrubMs
                    pendingSeekUntil = SystemClock.uptimeMillis() + PENDING_SEEK_MS
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } else {
                    val act = pressed
                    if (act != null && hitAt(e.x, e.y) == act) perform(s, act)
                }
                pressed = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                scrubbing = false
                pressed = null
                invalidate()
            }
        }
        return true
    }

    private fun perform(s: NowPlayingSource, act: Act) {
        when (act) {
            Act.Previous -> s.previous()
            Act.Rewind -> s.rewind()
            Act.PlayPause -> s.playPause()
            Act.FastForward -> s.fastForward()
            Act.Next -> s.next()
            Act.Stop -> s.stop()
            Act.Skip -> s.skip()
            is Act.Menu -> {
                sheet = act.menu
                sheetScroll = 0f
            }
            is Act.Row -> {
                sheet?.let { s.choose(it, act.id) }
                sheet = null
            }
            Act.SheetOutside -> sheet = null
            Act.SheetInside, Act.Bar -> return
        }
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /**
     * A track's name for the small pill: Jellyfin's "AC3, 2.0 - English - AAC - Stereo - Default" becomes
     * "English", while a named track ("Isolated Score - English - …") keeps its name. The menu shows it all.
     */
    private fun shortTrackName(title: String): String {
        val parts = title.split(" - ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return title
        val first = parts[0]
        val technical = ',' in first || first.any { it.isDigit() } || first == first.uppercase()
        return if (technical) parts[1] else first
    }

    private fun formatTime(ms: Long): String {
        val total = max(0L, ms) / 1000
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }

    private companion object {
        const val PENDING_SEEK_MS = 1500L
        const val ART_MAX_WIDTH = 0.48f
    }
}
