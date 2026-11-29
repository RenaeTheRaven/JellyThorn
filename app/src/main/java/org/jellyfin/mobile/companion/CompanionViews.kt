/*
 * The bottom screen's Jelly5-style look (near-black page, frosted panes with a lit rim, the controller's
 * key outlined in white) and the keyboard's preview of the text being typed.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/** Shared paints and shapes for the Jelly5 look. */
internal object Glass {
    val BG_TOP = Color.rgb(22, 24, 32)
    val BG_BOTTOM = Color.rgb(7, 7, 10)
    val TEXT = Color.rgb(245, 245, 247)
    val TEXT2 = Color.argb(173, 235, 235, 245)
    val TEXT3 = Color.argb(107, 235, 235, 245)

    private var typefaces: Map<Int, Typeface> = emptyMap()

    fun load(context: Context) {
        if (typefaces.isNotEmpty()) return
        fun font(name: String) = runCatching { Typeface.createFromAsset(context.assets, "native/$name") }
            .getOrDefault(Typeface.DEFAULT_BOLD)
        typefaces = mapOf(
            Typeface.NORMAL to font("Inter-Medium.ttf"),
            Typeface.BOLD to font("Inter-SemiBold.ttf"),
        )
    }

    fun text(size: Float, color: Int, bold: Boolean = true) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = typefaces[if (bold) Typeface.BOLD else Typeface.NORMAL] ?: Typeface.DEFAULT_BOLD
        textSize = size
        this.color = color
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun page(c: Canvas, w: Float, h: Float) {
        // opaque: the paint's alpha (left over from a pane) would fade the shader too
        fill.style = Paint.Style.FILL
        fill.color = Color.BLACK
        fill.shader = LinearGradient(0f, 0f, 0f, h, BG_TOP, BG_BOTTOM, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    /**
     * A glass pane: a translucent fill, a sheen from above, a lit rim.
     * [lift] 0..1 brightens it (focus / pressed).
     */
    fun pane(c: Canvas, r: RectF, radius: Float, base: Int = 0x1FFFFFFF, lift: Float = 0f) {
        fill.style = Paint.Style.FILL
        fill.shader = null
        fill.color = Color.argb(70, 0, 0, 0)
        c.drawRoundRect(r.left, r.top + radius * 0.25f, r.right, r.bottom + radius * 0.25f, radius, radius, fill)
        fill.color = blend(base, 0x4DFFFFFF, lift)
        c.drawRoundRect(r, radius, radius, fill)
        fill.shader = LinearGradient(
            0f, r.top, 0f, r.top + r.height() * 0.7f,
            Color.argb((34 + 30 * lift).toInt(), 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(r, radius, radius, fill)
        fill.shader = null
        stroke.strokeWidth = 2f
        stroke.color = Color.argb((40 + 70 * lift).toInt(), 255, 255, 255)
        c.drawRoundRect(r, radius, radius, stroke)
    }

    /** the controller's key: a white outline a little outside it */
    fun focusRing(c: Canvas, r: RectF, radius: Float) {
        val o = RectF(r.left - 5f, r.top - 5f, r.right + 5f, r.bottom + 5f)
        stroke.strokeWidth = 10f
        stroke.color = Color.argb(60, 255, 255, 255)
        c.drawRoundRect(o, radius + 5f, radius + 5f, stroke)
        stroke.strokeWidth = 3.5f
        stroke.color = Color.argb(235, 255, 255, 255)
        c.drawRoundRect(o, radius + 5f, radius + 5f, stroke)
    }

    /** a controller button glyph beside a key's word: a small dark disc or pill */
    fun badge(c: Canvas, label: String, cx: Float, cy: Float, size: Float) {
        val w = badgeWidth(label, size)
        val r = RectF(cx - w / 2f, cy - size / 2f, cx + w / 2f, cy + size / 2f)
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = Color.argb(150, 0, 0, 0)
        c.drawRoundRect(r, size / 2f, size / 2f, fill)
        stroke.strokeWidth = size * 0.07f
        stroke.color = Color.argb(150, 255, 255, 255)
        c.drawRoundRect(r, size / 2f, size / 2f, stroke)
        val p = text(size * if (label.length > 1) 0.46f else 0.62f, TEXT).apply { textAlign = Paint.Align.CENTER }
        c.drawText(label, cx, cy - (p.ascent() + p.descent()) / 2f, p)
    }

    fun badgeWidth(label: String, size: Float) = if (label.length > 1) size * 1.55f else size

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = (((a ushr shift) and 0xFF) * (1 - u) + ((b ushr shift) and 0xFF) * u).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** The top of the bottom screen: what box is being typed in, and its text. */
class CompanionPreviewView(context: Context) : View(context) {
    var label: String = ""
        set(v) { field = v; invalidate() }
    var value: String = ""
        set(v) { field = v; invalidate() }
    var password: Boolean = false
        set(v) { field = v; invalidate() }
    var hint: String = ""
        set(v) { field = v; invalidate() }

    /** where the text cursor is, or -1 for the end (the web page doesn't say) */
    var caretAt: Int = -1
        set(v) { field = v; invalidate() }

    private val caret = object : Runnable {
        override fun run() {
            caretOn = !caretOn
            invalidate()
            postDelayed(this, CARET_MS)
        }
    }
    private var caretOn = true

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(caret, CARET_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(caret)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = w * 0.06f

        val title = Glass.text(w * 0.034f, Glass.TEXT2)
        c.drawText(label.ifEmpty { "Typing" }, pad, h * 0.30f, title)

        val box = RectF(pad, h * 0.38f, w - pad, h * 0.38f + w * 0.13f)
        Glass.pane(c, box, box.height() / 2f, lift = 0.15f)
        val shown = if (password) "•".repeat(value.length) else value
        val p = Glass.text(box.height() * 0.40f, Glass.TEXT, bold = false)
        val textLeft = box.left + box.height() * 0.45f
        val room = box.width() - box.height() * 0.9f
        // keep the cursor (where typing happens) in view
        val at = if (caretAt in 0..shown.length) caretAt else shown.length
        var from = 0
        var to = shown.length
        while (to - from > 0 && p.measureText(shown, from, to) > room) {
            if (to > at) to-- else from++
        }
        val visible = shown.substring(from, to)
        val base = box.centerY() - (p.ascent() + p.descent()) / 2f
        if (visible.isEmpty()) {
            c.drawText(hint, textLeft, base, Glass.text(box.height() * 0.40f, Glass.TEXT3, bold = false))
        } else {
            c.drawText(visible, textLeft, base, p)
        }
        if (caretOn) {
            val x = textLeft + p.measureText(shown, from, at.coerceIn(from, to)) + 3f
            val caretPaint = Paint().apply { color = Glass.TEXT; strokeWidth = 4f }
            c.drawLine(x, box.centerY() - box.height() * 0.26f, x, box.centerY() + box.height() * 0.26f, caretPaint)
        }

        val help = Glass.text(w * 0.026f, Glass.TEXT3, bold = false)
        c.drawText("○ close   □ delete   △ space   R2 shift   L2 #+=   L1/R1 move", pad, h * 0.93f, help)
    }

    private companion object {
        const val CARET_MS = 530L
    }
}
