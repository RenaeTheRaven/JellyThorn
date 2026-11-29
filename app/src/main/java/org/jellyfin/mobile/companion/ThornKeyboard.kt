/*
 * JellyThorn's on-screen keyboard for the AYN Thor's bottom screen: the key board itself (layout, cursor,
 * shift and symbols) and the view that draws it and takes touches and controller presses.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** The controller buttons, actions and directions the bottom-screen keyboard deals in. */
object CompanionKeys {
    /** controller buttons, by their PlayStation position */
    enum class Btn { UP, DOWN, LEFT, RIGHT, CROSS, CIRCLE, SQUARE, TRIANGLE, L2, R2, OPTIONS }

    enum class Dir { LEFT, RIGHT }

    /** what the text box should do after a key */
    sealed class Act {
        object Redraw : Act()
        data class Type(val c: Char) : Act()
        object Back : Act()
        object Enter : Act()
        object Tab : Act()
        data class Arrow(val dir: Dir) : Act()
        object Close : Act()
    }
}

/** What a key does. */
sealed class KeyKind {
    data class Text(val c: Char) : KeyKind()
    object Shift : KeyKind()
    object Symbols : KeyKind()
    object Space : KeyKind()
    object Delete : KeyKind()
    object Done : KeyKind()
    object Tab : KeyKind()
    data class Cursor(val dir: CompanionKeys.Dir) : KeyKind()
}

/** A key: what it does, and its left edge and width in key units (a letter key is 1 wide). */
class KeyCap(val kind: KeyKind, val x: Float, val w: Float) {
    val centre get() = x + w / 2f
}

/**
 * The key board: two sets of keys (letters, symbols), which key the controller is on, and shift.
 * Every row is [BOARD_WIDTH] key units wide.
 */
class KeyBoardModel {
    enum class ShiftState { OFF, ONE, CAPS }

    private val letters = buildRows(
        "1 2 3 4 5 6 7 8 9 0",
        "q w e r t y u i o p",
        "a s d f g h j k l -",
        "z x c v b n m / :del:2",
        ":shift:1.5 :sym:1.5 : :space:2 . @ :done:2",
    )
    private val symbols = buildRows(
        "1 2 3 4 5 6 7 8 9 0",
        "! # $ % & * ( ) = +",
        "_.5 ? ' \" ; [ ] { } \\",
        "< > ^ ~ ` | , :left :right :del:1",
        ":tab:1.5 :sym:1.5 _ - :space:2 . :done:2",
    )

    var symbolsShown = false
        private set
    var shift = ShiftState.OFF
        private set
    var focusRow = 2
        private set
    var focusIndex = 0
        private set

    val rows: List<List<KeyCap>> get() = if (symbolsShown) symbols else letters
    val focused: KeyCap get() = rows[focusRow][focusIndex]

    private var everOpened = false

    /** Each time the keyboard comes up: shift off; the first time, letters with "a" focused. */
    fun reset() {
        shift = ShiftState.OFF
        if (everOpened) return
        everOpened = true
        symbolsShown = false
        focusRow = 2
        focusIndex = rows[2].indexOfFirst { (it.kind as? KeyKind.Text)?.c == 'a' }.coerceAtLeast(0)
    }

    /** the character a text key types now (letters follow shift) */
    fun typed(kind: KeyKind.Text): Char = if (shift != ShiftState.OFF) kind.c.uppercaseChar() else kind.c

    fun onButton(button: CompanionKeys.Btn): CompanionKeys.Act = when (button) {
        CompanionKeys.Btn.UP -> moveVertically(-1)
        CompanionKeys.Btn.DOWN -> moveVertically(1)
        CompanionKeys.Btn.LEFT -> moveAcross(-1)
        CompanionKeys.Btn.RIGHT -> moveAcross(1)
        CompanionKeys.Btn.CROSS -> activate(focused.kind)
        CompanionKeys.Btn.CIRCLE -> CompanionKeys.Act.Close
        CompanionKeys.Btn.SQUARE -> activate(KeyKind.Delete)
        CompanionKeys.Btn.TRIANGLE -> activate(KeyKind.Space)
        CompanionKeys.Btn.L2 -> activate(KeyKind.Symbols)
        CompanionKeys.Btn.R2 -> activate(KeyKind.Shift)
        CompanionKeys.Btn.OPTIONS -> activate(KeyKind.Done)
    }

    /** A finger lifted on a key: focus follows it, then the key acts. */
    fun onTouch(row: Int, index: Int): CompanionKeys.Act {
        val key = rows.getOrNull(row)?.getOrNull(index) ?: return CompanionKeys.Act.Redraw
        focusRow = row
        focusIndex = index
        return activate(key.kind)
    }

    fun activate(kind: KeyKind): CompanionKeys.Act = when (kind) {
        is KeyKind.Text -> {
            val c = typed(kind)
            if (shift == ShiftState.ONE) shift = ShiftState.OFF
            CompanionKeys.Act.Type(c)
        }
        KeyKind.Space -> CompanionKeys.Act.Type(' ')
        KeyKind.Delete -> CompanionKeys.Act.Back
        KeyKind.Done -> CompanionKeys.Act.Enter
        KeyKind.Tab -> CompanionKeys.Act.Tab
        is KeyKind.Cursor -> CompanionKeys.Act.Arrow(kind.dir)
        KeyKind.Shift -> {
            shift = ShiftState.entries[(shift.ordinal + 1) % ShiftState.entries.size]
            CompanionKeys.Act.Redraw
        }
        KeyKind.Symbols -> {
            val x = focused.centre
            symbolsShown = !symbolsShown
            focusIndex = closestIn(focusRow, x)
            CompanionKeys.Act.Redraw
        }
    }

    private fun moveAcross(step: Int): CompanionKeys.Act {
        val n = rows[focusRow].size
        focusIndex = Math.floorMod(focusIndex + step, n)
        return CompanionKeys.Act.Redraw
    }

    private fun moveVertically(step: Int): CompanionKeys.Act {
        val target = focusRow + step
        if (target in rows.indices) {
            val x = focused.centre
            focusRow = target
            focusIndex = closestIn(target, x)
        }
        return CompanionKeys.Act.Redraw
    }

    private fun closestIn(row: Int, x: Float): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        rows[row].forEachIndexed { i, key ->
            val d = abs(key.centre - x)
            if (d < bestDistance - TIE) {
                best = i
                bestDistance = d
            }
        }
        return best
    }

    companion object {
        const val BOARD_WIDTH = 10f
        private const val TIE = 0.01f

        /**
         * Rows from a spec: tokens split by spaces. A single character is a 1-wide text key;
         * ":name" or ":name:width" is a special key; "_.5" is an empty gap of that width.
         * Each row is centred in [BOARD_WIDTH].
         */
        private fun buildRows(vararg specs: String): List<List<KeyCap>> = specs.map { spec ->
            val parts = spec.split(' ').filter { it.isNotEmpty() }
            val pieces = parts.map { token ->
                when {
                    token.startsWith("_") && token.length > 1 -> null to token.drop(1).toFloat()
                    token.startsWith(":") && token.length > 1 -> {
                        val bits = token.drop(1).split(':')
                        val width = bits.getOrNull(1)?.toFloatOrNull() ?: 1f
                        special(bits[0]) to width
                    }
                    else -> KeyKind.Text(token.single()) to 1f
                }
            }
            val total = pieces.sumOf { it.second.toDouble() }.toFloat()
            var x = (BOARD_WIDTH - total) / 2f
            buildList {
                for ((kind, width) in pieces) {
                    if (kind != null) add(KeyCap(kind, x, width))
                    x += width
                }
            }
        }

        private fun special(name: String): KeyKind = when (name) {
            "shift" -> KeyKind.Shift
            "sym" -> KeyKind.Symbols
            "space" -> KeyKind.Space
            "del" -> KeyKind.Delete
            "done" -> KeyKind.Done
            "tab" -> KeyKind.Tab
            "left" -> KeyKind.Cursor(CompanionKeys.Dir.LEFT)
            "right" -> KeyKind.Cursor(CompanionKeys.Dir.RIGHT)
            else -> error("unknown key :$name")
        }
    }
}

/** Draws the key board to fill the view; typed on by finger or by controller. */
@SuppressLint("ViewConstructor")
class ThornKeyboardView(context: Context) : View(context) {
    private val board = KeyBoardModel()

    /** the word on the Done key (Search, Go, Connect…) */
    var enterWord = "Enter"
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    var onAct: (CompanionKeys.Act) -> Unit = {}

    /** key rectangles, laid out for the current size and key set */
    private var rects: List<List<RectF>> = emptyList()
    private var laidOutFor: List<List<KeyCap>>? = null
    private var laidOutW = 0
    private var laidOutH = 0
    private var keyHeight = 0f

    // a finger on the board
    private var touchRow = -1
    private var touchIndex = -1
    private var repeating = false

    // the character bubble: while a finger is down, or briefly after a controller ✕
    private var bubbleRow = -1
    private var bubbleIndex = -1
    private var bubbleUntil = 0L

    private val repeater = object : Runnable {
        override fun run() {
            val key = board.rows.getOrNull(touchRow)?.getOrNull(touchIndex) ?: return
            repeating = true
            onAct(board.activate(key.kind))
            postDelayed(this, REPEAT_EVERY_MS)
        }
    }

    fun open() {
        board.reset()
        invalidate()
    }

    fun press(button: CompanionKeys.Btn) {
        if (button == CompanionKeys.Btn.CROSS && board.focused.kind is KeyKind.Text) {
            bubbleRow = board.focusRow
            bubbleIndex = board.focusIndex
            bubbleUntil = SystemClock.uptimeMillis() + BUBBLE_FLASH_MS
            postInvalidateDelayed(BUBBLE_FLASH_MS + 10)
        }
        send(board.onButton(button))
    }

    private fun send(act: CompanionKeys.Act) {
        if (act != CompanionKeys.Act.Redraw) onAct(act)
        invalidate()
    }

    private fun layoutIfNeeded() {
        val rows = board.rows
        if (rows === laidOutFor && width == laidOutW && height == laidOutH) return
        laidOutFor = rows
        laidOutW = width
        laidOutH = height
        val margin = width * MARGIN
        val gap = width * GAP
        val boardW = width - 2 * margin
        val unit = (boardW + gap) / KeyBoardModel.BOARD_WIDTH
        keyHeight = (height - margin - (rows.size - 1) * gap) / rows.size
        rects = rows.mapIndexed { r, row ->
            val top = r * (keyHeight + gap)
            row.map { key ->
                val left = margin + key.x * unit
                RectF(left, top, left + key.w * unit - gap, top + keyHeight)
            }
        }
    }

    override fun onDraw(c: Canvas) {
        layoutIfNeeded()
        val radius = keyHeight * CORNER
        val now = SystemClock.uptimeMillis()
        val rows = board.rows
        for (r in rows.indices) {
            for (i in rows[r].indices) {
                val key = rows[r][i]
                val rect = rects[r][i]
                val pressed = r == touchRow && i == touchIndex
                val focused = r == board.focusRow && i == board.focusIndex
                drawCap(c, key, rect, radius, focused, pressed)
            }
        }
        rects.getOrNull(board.focusRow)?.getOrNull(board.focusIndex)?.let { Glass.focusRing(c, it, radius) }

        val showBubble = (touchRow >= 0 && rows.getOrNull(touchRow)?.getOrNull(touchIndex)?.kind is KeyKind.Text) ||
            (bubbleRow >= 0 && now < bubbleUntil)
        if (showBubble) {
            val r = if (touchRow >= 0) touchRow else bubbleRow
            val i = if (touchRow >= 0) touchIndex else bubbleIndex
            val kind = rows.getOrNull(r)?.getOrNull(i)?.kind
            val rect = rects.getOrNull(r)?.getOrNull(i)
            if (kind is KeyKind.Text && rect != null) drawBubble(c, rect, board.typed(kind).toString())
        }
    }

    private fun drawCap(c: Canvas, key: KeyCap, rect: RectF, radius: Float, focused: Boolean, pressed: Boolean) {
        val kind = key.kind
        val isText = kind is KeyKind.Text || kind == KeyKind.Space
        val active = (kind == KeyKind.Shift && board.shift != KeyBoardModel.ShiftState.OFF) ||
            (kind == KeyKind.Symbols && board.symbolsShown)
        val brightness = when {
            pressed -> 1f
            focused -> 0.7f
            active -> 0.45f
            else -> 0f
        }
        val face = if (pressed) RectF(rect.left, rect.top + PRESS_DROP, rect.right, rect.bottom + PRESS_DROP) else rect
        Glass.pane(c, face, radius, if (isText) TEXT_KEY_TINT else FUNCTION_KEY_TINT, brightness)
        when (kind) {
            is KeyKind.Text -> caption(c, face, board.typed(kind).toString(), null)
            KeyKind.Space -> caption(c, face, "space", "△")
            KeyKind.Shift -> caption(c, face, if (board.shift == KeyBoardModel.ShiftState.CAPS) "CAPS" else "Shift", "R2")
            KeyKind.Symbols -> caption(c, face, if (board.symbolsShown) "abc" else "#+=", "L2")
            KeyKind.Done -> caption(c, face, enterWord, "OPT")
            KeyKind.Tab -> caption(c, face, "Tab", null)
            is KeyKind.Cursor -> caption(c, face, if (kind.dir == CompanionKeys.Dir.LEFT) "◀" else "▶", null)
            KeyKind.Delete -> deleteCap(c, face)
        }
    }

    /** a key's word or character, with the controller button that also does it in front */
    private fun caption(c: Canvas, r: RectF, text: String, button: String?) {
        val paint = Glass.text(r.height() * if (text.length == 1) 0.44f else 0.27f, Glass.TEXT)
            .apply { textAlign = Paint.Align.LEFT }
        val badgeSize = r.height() * BADGE
        val badgeW = if (button != null) Glass.badgeWidth(button, badgeSize) + r.height() * 0.1f else 0f
        while (paint.measureText(text) + badgeW > r.width() * 0.9f && paint.textSize > MIN_TEXT) paint.textSize -= 1f
        val total = paint.measureText(text) + badgeW
        var x = r.centerX() - total / 2f
        if (button != null) {
            Glass.badge(c, button, x + Glass.badgeWidth(button, badgeSize) / 2f, r.centerY(), badgeSize)
            x += badgeW
        }
        c.drawText(text, x, r.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    /** the delete key: □ and a backspace arrow outline */
    private fun deleteCap(c: Canvas, r: RectF) {
        val badgeSize = r.height() * BADGE
        val glyphH = r.height() * 0.34f
        val glyphW = glyphH * 1.55f
        val badgeW = Glass.badgeWidth("□", badgeSize) + r.height() * 0.1f
        val left = r.centerX() - (badgeW + glyphW) / 2f
        Glass.badge(c, "□", left + Glass.badgeWidth("□", badgeSize) / 2f, r.centerY(), badgeSize)
        val gx = left + badgeW
        val cy = r.centerY()
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = r.height() * 0.045f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = Glass.TEXT
        }
        val tip = glyphH * 0.5f
        val outline = Path().apply {
            moveTo(gx, cy)
            lineTo(gx + tip, cy - glyphH / 2f)
            lineTo(gx + glyphW, cy - glyphH / 2f)
            lineTo(gx + glyphW, cy + glyphH / 2f)
            lineTo(gx + tip, cy + glyphH / 2f)
            close()
        }
        c.drawPath(outline, pen)
        val mx = gx + tip + (glyphW - tip) / 2f
        val arm = glyphH * 0.18f
        c.drawLine(mx - arm, cy - arm, mx + arm, cy + arm, pen)
        c.drawLine(mx - arm, cy + arm, mx + arm, cy - arm, pen)
    }

    /** the character, large, above the key being typed */
    private fun drawBubble(c: Canvas, key: RectF, text: String) {
        val bw = key.width() * 1.5f
        val bh = key.height() * 1.3f
        val left = (key.centerX() - bw / 2f).coerceIn(0f, width - bw)
        val top = (key.bottom - key.height() * 0.2f - bh - key.height() * 0.35f).coerceAtLeast(0f)
        val bubble = RectF(left, top, left + bw, top + bh)
        Glass.pane(c, bubble, bh * 0.22f, BUBBLE_TINT, 0.65f)
        val paint = Glass.text(bh * 0.52f, Glass.TEXT).apply { textAlign = Paint.Align.CENTER }
        c.drawText(text, bubble.centerX(), bubble.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    private fun keyAt(x: Float, y: Float): Pair<Int, Int>? {
        for (r in rects.indices) for (i in rects[r].indices) if (rects[r][i].contains(x, y)) return r to i
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        layoutIfNeeded()
        val hit = keyAt(e.x, e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                repeating = false
                fingerOn(hit)
            }
            MotionEvent.ACTION_MOVE -> if (hit?.first != touchRow || hit?.second != touchIndex) fingerOn(hit)
            MotionEvent.ACTION_UP -> {
                removeCallbacks(repeater)
                val wasRepeating = repeating
                fingerOn(null)
                if (!wasRepeating && hit != null) send(board.onTouch(hit.first, hit.second))
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(repeater)
                fingerOn(null)
            }
        }
        return true
    }

    /** the finger is now on [hit] (or off the keys): delete and the cursor keys repeat while held */
    private fun fingerOn(hit: Pair<Int, Int>?) {
        removeCallbacks(repeater)
        touchRow = hit?.first ?: -1
        touchIndex = hit?.second ?: -1
        val kind = hit?.let { board.rows[it.first][it.second].kind }
        if (kind == KeyKind.Delete || kind is KeyKind.Cursor) postDelayed(repeater, REPEAT_AFTER_MS)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(repeater)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val MARGIN = 0.02f
        const val GAP = 0.012f
        const val CORNER = 0.22f
        const val BADGE = 0.3f
        const val MIN_TEXT = 12f
        const val PRESS_DROP = 3f
        const val TEXT_KEY_TINT = 0x26FFFFFF
        const val FUNCTION_KEY_TINT = 0x14FFFFFF
        const val BUBBLE_TINT = 0xE62A2B33.toInt()
        const val BUBBLE_FLASH_MS = 160L
        const val REPEAT_AFTER_MS = 400L
        const val REPEAT_EVERY_MS = 60L
    }
}
