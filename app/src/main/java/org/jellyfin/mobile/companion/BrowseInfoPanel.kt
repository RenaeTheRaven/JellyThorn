/*
 * The bottom screen while browsing: details of the title highlighted on the top screen
 * (backdrop, logo, ratings, genres, synopsis, cast), or a Jelly5 clock when nothing is.
 * It sits under the keyboard and Now Playing panels, and keeps the launcher off the
 * bottom screen while JellyThorn is open.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Display
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.PersonKind
import org.jellyfin.sdk.model.extensions.ticks
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.Date
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** The item the web UI has highlighted (a card, or the details page being shown). */
object BrowseFocus {
    private val _itemId = MutableStateFlow<UUID?>(null)
    val itemId: StateFlow<UUID?> = _itemId

    fun set(id: UUID?) {
        _itemId.value = id
    }
}

/** One cast member, with their picture once loaded. */
class CastMember(val name: String, val role: String, val imageUrl: String?) {
    var photo: Bitmap? = null
}

/** What the panel shows for one item. */
class BrowseInfo(
    val id: UUID,
    val title: String,
    val heading: String,
    val meta: List<String>,
    val ratings: List<String>,
    val genres: String,
    val tagline: String,
    val overview: String,
    val cast: List<CastMember>,
    val backdropUrl: String?,
    val logoUrl: String?,
) {
    var backdrop: Bitmap? = null
    var logo: Bitmap? = null
}

class BottomScreenBrowse(private val activity: ComponentActivity) : DefaultLifecycleObserver, KoinComponent {
    private val apiClient: ApiClient by inject()
    private val imageLoader: ImageLoader by inject()
    private val handler = Handler(Looper.getMainLooper())
    private var presentation: BrowsePresentation? = null
    private var collectJob: Job? = null
    private var loadJob: Job? = null
    private val cache = object : LinkedHashMap<UUID, BrowseInfo>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<UUID, BrowseInfo>?) = size > CACHE_SIZE
    }

    private val clockTick = object : Runnable {
        override fun run() {
            ensureShown()
            presentation?.view?.invalidate()
            handler.postDelayed(this, CLOCK_MS)
        }
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        ensureShown()
        handler.postDelayed(clockTick, CLOCK_MS)
        collectJob = activity.lifecycleScope.launch {
            BrowseFocus.itemId.collect { id -> show(id) }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        collectJob?.cancel()
        loadJob?.cancel()
        handler.removeCallbacks(clockTick)
        presentation?.let { if (it.isShowing) it.dismiss() }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        presentation = null
    }

    /**
     * Shown underneath everything else on the bottom screen: only (re)shown while no keyboard
     * or Now Playing panel is up, since a window shown later lands on top.
     */
    private fun ensureShown() {
        var p = presentation
        if (p != null && p.isShowing) return
        if (BottomScreen.keyboardsOpen > 0 || BottomScreen.panelShowing()) return
        val display = BottomScreen.display(activity) ?: return
        if (p == null || p.display.displayId != display.displayId) {
            p?.dismiss()
            p = BrowsePresentation(activity, display)
            presentation = p
        }
        try {
            p.show()
        } catch (e: WindowManager.InvalidDisplayException) {
            Timber.w(e, "Bottom screen went away")
            presentation = null
        }
    }

    private fun show(id: UUID?) {
        loadJob?.cancel()
        if (id == null) return // keep the last title up; the clock shows until there's one
        cache[id]?.let { info ->
            presentation?.view?.info = info
            return
        }
        loadJob = activity.lifecycleScope.launch {
            delay(FOCUS_SETTLE_MS) // the highlight moves fast while scrolling a row
            val item = try {
                apiClient.userLibraryApi.getItem(itemId = id).content
            } catch (e: Exception) {
                Timber.w(e, "Couldn't load item %s for the bottom screen", id)
                return@launch
            }
            val info = toInfo(item)
            cache[id] = info
            presentation?.view?.info = info
            loadImages(info)
        }
    }

    private fun loadImages(info: BrowseInfo) {
        fun load(url: String?, set: (Bitmap) -> Unit) {
            url ?: return
            imageLoader.enqueue(
                ImageRequest.Builder(activity)
                    .data(url)
                    .allowHardware(false)
                    .target(onSuccess = { image ->
                        set(image.toBitmap())
                        presentation?.view?.invalidate()
                    })
                    .build(),
            )
        }
        load(info.backdropUrl) { info.backdrop = it }
        load(info.logoUrl) { info.logo = it }
        info.cast.forEach { member -> load(member.imageUrl) { member.photo = it } }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun toInfo(item: BaseItemDto): BrowseInfo {
        val images = apiClient.imageApi
        val isEpisode = item.type == BaseItemKind.EPISODE
        val title = item.name.orEmpty()
        val heading = when {
            isEpisode -> listOfNotNull(
                item.seriesName,
                if (item.parentIndexNumber != null && item.indexNumber != null) {
                    "S${item.parentIndexNumber}:E${item.indexNumber}"
                } else {
                    null
                },
            ).joinToString("  ·  ")
            item.type == BaseItemKind.SEASON -> item.seriesName.orEmpty()
            else -> ""
        }

        val meta = buildList {
            val year = item.productionYear
            val end = item.endDate?.year
            when {
                item.type == BaseItemKind.SERIES && year != null ->
                    add(if (item.status == "Continuing") "$year–" else if (end != null && end != year) "$year–$end" else "$year")
                year != null -> add(year.toString())
            }
            item.officialRating?.let(::add)
            item.runTimeTicks?.ticks?.inWholeMinutes?.takeIf { it > 0 && item.type != BaseItemKind.SERIES }?.let { minutes ->
                add(if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m")
            }
            item.childCount?.takeIf { it > 0 }?.let { count ->
                add(
                    when (item.type) {
                        BaseItemKind.SERIES -> if (count == 1) "1 season" else "$count seasons"
                        BaseItemKind.SEASON -> if (count == 1) "1 episode" else "$count episodes"
                        else -> if (count == 1) "1 item" else "$count items"
                    },
                )
            }
        }
        val ratings = buildList {
            item.communityRating?.let { add("★ %.1f".format(it)) }
            item.criticRating?.let { add("Critics %d%%".format(it.toInt())) }
        }

        val cast = item.people.orEmpty()
            .filter { it.type == PersonKind.ACTOR || it.type == PersonKind.GUEST_STAR }
            .take(MAX_CAST)
            .map { person ->
                CastMember(
                    name = person.name.orEmpty(),
                    role = person.role.orEmpty(),
                    imageUrl = person.primaryImageTag?.let { tag ->
                        images.getItemImageUrl(person.id, ImageType.PRIMARY, tag = tag, maxHeight = CAST_IMAGE_PX)
                    },
                )
            }

        // Backdrop: the item's own, else its show's / parent's, else its primary picture
        val backdropUrl = when {
            !item.backdropImageTags.isNullOrEmpty() ->
                images.getItemImageUrl(item.id, ImageType.BACKDROP, tag = item.backdropImageTags!!.first(), maxWidth = BACKDROP_PX)
            item.parentBackdropItemId != null && !item.parentBackdropImageTags.isNullOrEmpty() ->
                images.getItemImageUrl(
                    item.parentBackdropItemId!!,
                    ImageType.BACKDROP,
                    tag = item.parentBackdropImageTags!!.first(),
                    maxWidth = BACKDROP_PX,
                )
            else -> item.imageTags?.get(ImageType.PRIMARY)?.let { tag ->
                images.getItemImageUrl(item.id, ImageType.PRIMARY, tag = tag, maxWidth = BACKDROP_PX)
            }
        }
        val logoUrl = when {
            item.imageTags?.get(ImageType.LOGO) != null ->
                images.getItemImageUrl(item.id, ImageType.LOGO, tag = item.imageTags!![ImageType.LOGO], maxWidth = LOGO_PX)
            item.parentLogoItemId != null && item.parentLogoImageTag != null && !isEpisode ->
                images.getItemImageUrl(item.parentLogoItemId!!, ImageType.LOGO, tag = item.parentLogoImageTag, maxWidth = LOGO_PX)
            else -> null
        }

        return BrowseInfo(
            id = item.id,
            title = title,
            heading = heading,
            meta = meta,
            ratings = ratings,
            genres = item.genres.orEmpty().take(MAX_GENRES).joinToString("  ·  "),
            tagline = item.taglines?.firstOrNull().orEmpty(),
            overview = item.overview.orEmpty().replace(Regex("<[^>]+>"), "").trim(),
            cast = cast,
            backdropUrl = backdropUrl,
            logoUrl = logoUrl,
        )
    }

    private class BrowsePresentation(context: Context, display: Display) : Presentation(context, display) {
        lateinit var view: BrowseInfoView

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Never take focus from the app on the top screen
            window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            Glass.load(context)
            view = BrowseInfoView(context).apply { setBackgroundColor(Glass.BG_BOTTOM) }
            setContentView(view)
        }
    }

    private companion object {
        const val CLOCK_MS = 15_000L
        const val FOCUS_SETTLE_MS = 220L
        const val CACHE_SIZE = 60
        const val MAX_CAST = 10
        const val MAX_GENRES = 4
        const val CAST_IMAGE_PX = 240
        const val BACKDROP_PX = 1280
        const val LOGO_PX = 700
    }
}

/** Draws the details card (or the idle clock) to fill the bottom screen. */
@SuppressLint("ViewConstructor")
class BrowseInfoView(context: Context) : View(context) {
    var info: BrowseInfo? = null
        set(v) {
            field = v
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val u = min(w, h) / 100f
        Glass.page(c, w, h)
        val i = info
        if (i == null) drawIdle(c, w, h, u) else drawInfo(c, i, w, h, u)
    }

    private fun drawIdle(c: Canvas, w: Float, h: Float, u: Float) {
        val now = Date()
        val time = Glass.text(17f * u, Glass.TEXT).apply { textAlign = Paint.Align.CENTER }
        c.drawText(android.text.format.DateFormat.getTimeFormat(context).format(now), w / 2f, h * 0.47f, time)
        val date = Glass.text(4.2f * u, Glass.TEXT2, bold = false).apply { textAlign = Paint.Align.CENTER }
        c.drawText(android.text.format.DateFormat.format("EEEE, MMMM d", now).toString(), w / 2f, h * 0.47f + 8f * u, date)
        val hint = Glass.text(3f * u, Glass.TEXT3, bold = false).apply { textAlign = Paint.Align.CENTER }
        c.drawText("Highlight a title to see its details here", w / 2f, h - 7f * u, hint)
    }

    @Suppress("LongMethod")
    private fun drawInfo(c: Canvas, i: BrowseInfo, w: Float, h: Float, u: Float) {
        val pad = 6f * u

        // Backdrop across the top, fading into the page
        val heroH = h * if (i.cast.isEmpty()) HERO_FRACTION else HERO_FRACTION_WITH_CAST
        i.backdrop?.let { bmp ->
            c.save()
            c.clipRect(0f, 0f, w, heroH)
            val scale = max(w / bmp.width, heroH / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            c.drawBitmap(bmp, null, RectF((w - dw) / 2f, 0f, (w + dw) / 2f, dh), bitmapPaint)
            c.restore()
            fill.shader = LinearGradient(
                0f, heroH * 0.25f, 0f, heroH,
                Color.argb(40, 7, 7, 10), Glass.BG_BOTTOM, Shader.TileMode.CLAMP,
            )
            c.drawRect(0f, 0f, w, heroH + 1f, fill)
            fill.shader = LinearGradient(0f, 0f, w * 0.75f, 0f, Color.argb(170, 7, 7, 10), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, heroH, fill)
            fill.shader = null
        }

        // Title block, anchored to the bottom of the backdrop
        var y = heroH - 3f * u
        val textW = (w - 2 * pad).toInt()

        // From the bottom of the hero up: ratings / meta line, then the title or logo, then the show
        val metaPaint = Glass.text(3.4f * u, Glass.TEXT2, bold = false)
        val ratePaint = Glass.text(3.4f * u, Glass.TEXT)
        var x = pad
        val dot = "   ·   "
        for ((index, part) in i.meta.withIndex()) {
            if (index > 0) x += drawRun(c, dot, x, y, metaPaint)
            x += drawRun(c, part, x, y, metaPaint)
        }
        for (r in i.ratings) {
            if (x > pad) x += drawRun(c, dot, x, y, metaPaint)
            x += drawRun(c, r, x, y, ratePaint)
        }
        y -= 4.6f * u + (if (i.meta.isEmpty() && i.ratings.isEmpty()) 0f else 4f * u)

        val logo = i.logo
        if (logo != null) {
            val maxW = w * 0.5f
            val maxH = 13f * u
            val s = min(maxW / logo.width, maxH / logo.height)
            val lw = logo.width * s
            val lh = logo.height * s
            c.drawBitmap(logo, null, RectF(pad, y - lh, pad + lw, y), bitmapPaint)
            y -= lh + 2.5f * u
        } else {
            val titlePaint = TextPaint(Glass.text(6.4f * u, Glass.TEXT))
            val title = StaticLayout.Builder.obtain(i.title, 0, i.title.length, titlePaint, textW)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0f, 0.9f)
                .build()
            c.save()
            c.translate(pad, y - title.height)
            title.draw(c)
            c.restore()
            y -= title.height + 2f * u
        }
        if (i.heading.isNotEmpty()) {
            val head = Glass.text(3.2f * u, Glass.TEXT2).apply { letterSpacing = 0.06f }
            c.drawText(i.heading, pad, y, head)
        }

        // Below the backdrop: genres, tagline, synopsis, then the cast along the bottom
        val castH = if (i.cast.isEmpty()) 0f else 25f * u
        var top = heroH + 4f * u
        if (i.genres.isNotEmpty()) {
            val g = Glass.text(3.1f * u, Glass.TEXT3).apply { letterSpacing = 0.04f }
            c.drawText(TextUtils.ellipsize(i.genres, TextPaint(g), w - 2 * pad, TextUtils.TruncateAt.END).toString(), pad, top, g)
            top += 4f * u
        }
        val bottomOfText = h - pad - castH - (if (castH > 0) 3f * u else 0f)
        val body = TextPaint(Glass.text(3.5f * u, Glass.TEXT2, bold = false))
        val lineH = body.fontSpacing
        val lines = max(1, ((bottomOfText - top) / lineH).toInt())
        // the tagline only when it leaves room for the synopsis
        val tagline = i.tagline.takeIf { lines >= MIN_LINES_FOR_TAGLINE || i.overview.isEmpty() }.orEmpty()
        val text = listOf(tagline, i.overview).filter { it.isNotEmpty() }.joinToString("\n")
        if (text.isNotEmpty() && bottomOfText - top > 4f * u) {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, body, textW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(lines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            c.save()
            c.translate(pad, top)
            layout.draw(c)
            c.restore()
        }

        if (i.cast.isNotEmpty()) drawCast(c, i.cast, pad, w - pad, h - pad - castH, castH, u)
    }

    private fun drawRun(c: Canvas, s: String, x: Float, y: Float, p: Paint): Float {
        c.drawText(s, x, y, p)
        return p.measureText(s)
    }

    private fun drawCast(c: Canvas, cast: List<CastMember>, left: Float, right: Float, top: Float, height: Float, u: Float) {
        val head = Glass.text(2.8f * u, Glass.TEXT3).apply { letterSpacing = 0.14f }
        c.drawText("CAST", left, top + 2f * u, head)
        val d = 13f * u
        val slot = 19f * u
        val count = min(cast.size, ((right - left + (slot - d)) / slot).toInt())
        val namePaint = TextPaint(Glass.text(2.6f * u, Glass.TEXT)).apply { textAlign = Paint.Align.CENTER }
        val rolePaint = TextPaint(Glass.text(2.3f * u, Glass.TEXT3, bold = false)).apply { textAlign = Paint.Align.CENTER }
        val gap = if (count > 1) (right - left - count * slot) / (count - 1) else 0f
        for (k in 0 until count) {
            val m = cast[k]
            val cx = left + slot / 2f + k * (slot + gap)
            val cy = top + 5f * u + d / 2f
            val photo = m.photo
            if (photo != null) {
                val shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val s = max(d / photo.width, d / photo.height)
                shader.setLocalMatrix(
                    Matrix().apply {
                        setScale(s, s)
                        postTranslate(cx - photo.width * s / 2f, cy - d / 2f)
                    },
                )
                fill.shader = shader
                c.drawCircle(cx, cy, d / 2f, fill)
                fill.shader = null
            } else {
                Glass.pane(c, RectF(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f), d / 2f)
                val initials = Glass.text(d * 0.34f, Glass.TEXT2).apply { textAlign = Paint.Align.CENTER }
                val letters = m.name.split(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }
                c.drawText(letters, cx, cy - (initials.ascent() + initials.descent()) / 2f, initials)
            }
            val name = TextUtils.ellipsize(m.name, namePaint, slot, TextUtils.TruncateAt.END).toString()
            c.drawText(name, cx, cy + d / 2f + 4f * u, namePaint)
            if (m.role.isNotEmpty()) {
                val role = TextUtils.ellipsize(m.role, rolePaint, slot, TextUtils.TruncateAt.END).toString()
                c.drawText(role, cx, cy + d / 2f + 7.5f * u, rolePaint)
            }
        }
        path.reset()
    }

    private companion object {
        const val HERO_FRACTION = 0.52f
        const val HERO_FRACTION_WITH_CAST = 0.44f
        const val MIN_LINES_FOR_TAGLINE = 4
    }
}
