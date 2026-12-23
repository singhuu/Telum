package dev.telum.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.sin

/**
 * The part of the small Home that fills its frame, in Home's 960 x 540 units. Every close-up is
 * a whole number of tiles wide with Home's margins, so it looks composed and not cut.
 */
enum class SetupShot(val x: Float, val y: Float, val w: Float = 606f) {
    HOME(0f, 0f, 960f),
    BAR(354f, 0f),
    TITLE(0f, 76f),
    TILES(0f, 238f),
    FORECAST(0f, 112f, 429f),
}

/**
 * What the small Home shows. For [music], [watching] and [weather], 0 is off, 1 is on, and
 * [WAITING] is on but not connected yet.
 */
data class SetupScene(
    val choices: SetupChoices,
    val apps: List<AppEntry> = emptyList(),
    /** Key of the highlighted app. */
    val focus: String? = null,
    /** How many tiles come before the highlighted app, for one without a tile. */
    val place: Int = 0,
    val moving: Boolean = false,
    val shot: SetupShot = SetupShot.HOME,
    /** Shows the sample track in place of the highlighted app. */
    val playing: Boolean = false,
    /** The track's round buttons, as after Up on Home. */
    val controls: Boolean = false,
    val idle: Boolean = false,
    val music: Float = if (choices.music) 1f else 0f,
    val watching: Float = if (choices.watching) 1f else 0f,
    val weather: Float = if (choices.weather) 1f else 0f,
    /** The row the highlighted app really shares, in place of the sample. */
    val shelf: Shelf? = null,
    /** Moves the highlight along the top row once, resting this long on each app. 0 is off. */
    val tourMs: Long = 0L,
) {
    companion object { const val WAITING = 0.3f }
}

/**
 * The backdrop of setup, with a small Home on it that follows every choice as it is made. It draws
 * the chosen apps with their own artwork. The programme, the track and the weather are samples:
 * nothing is fetched. Like Home, it moves with [Spring]s and stops drawing when they rest.
 */
@SuppressLint("ViewConstructor") // Created by OnboardingView, never from XML.
class SetupStage(context: Context) : View(context) {

    companion object {
        /** The app that can show something to continue: the first in the top row that plays video. */
        fun videoApp(apps: List<AppEntry>): AppEntry? = apps.take(HOME_COLUMNS).firstOrNull {
            !AppSupport.isMusic(it.pkg) && AppSupport.profile(it.pkg)?.category !in UTILITIES
        }

        private const val W = 960f
        private const val H = 540f
        /** Below Home's edge, for a close-up that reaches past it. */
        private const val FLOOR = 600f
        private const val MARGIN = 48f
        private const val TILE_W = 156f
        private const val TILE_H = 87.75f
        private const val GAP = 21f
        private const val ROW0 = 290f
        private const val PITCH = 128f
        private const val BROWSE_ROW_Y = 200f
        private const val RADIUS = 11f
        private const val SHADOW_PAD = 26f
        private const val CARD_W = 236f
        private const val CARD_H = 133f
        private const val WIGGLE_S = 1.2f
        /** Setup's own column, left of the frame. */
        private const val COLUMN_DP = 384
        private const val MARGIN_DP = 48
        /** The sample cover's moonlit blue. */
        private val COVER = Mood(0xFF050914.toInt(), 0xFF2B4C8C.toInt(), 0xFF3E3A86.toInt(), 0xFF16455F.toInt())
        private val UTILITIES = setOf("Store", "System", "Utility", "Server")
    }

    private data class Hero(
        val context: String,
        val title: String,
        val line: String,
        val meta: String = "",
        val progress: Float = 0f,
        /** What Up opens, or empty. */
        val more: String = "",
        val card: Boolean = false,
        val sample: Boolean = false,
        val track: Boolean = false,
        val greeting: Boolean = false,
    )

    private class Tile(val app: AppEntry) {
        val x = Spring(0f, 300f, 0.86f)
        val y = Spring(0f, 300f, 0.86f)
        val focus = Spring(0f, 300f, 0.9f)
        val appear = Spring(0f, 170f, 0.9f)
        var shader: BitmapShader? = null
        var shaderFor: Bitmap? = null
    }

    private var scene = SetupScene(SetupChoices.RECOMMENDED)
    private val tiles = LinkedHashMap<String, Tile>()
    private var tourIndex = -1
    private val today = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())

    private val frame = Spring(0f, 90f, 1f)
    private val camX = Spring(0f, 70f, 1f)
    private val camY = Spring(0f, 70f, 1f)
    private val camW = Spring(W, 70f, 1f)
    private val scroll = Spring(0f, 200f, 1f)
    private val top = Spring(1f, 140f, 1f)
    private val moodT = Spring(1f, 40f, 1f)
    private val glowT = Spring(1f, 40f, 1f)
    private val heroT = Spring(1f, 120f, 1f)
    private val photo = Spring(0f, 60f, 1f)
    private val controls = Spring(0f, 200f, 0.9f)
    private val idle = Spring(0f, 60f, 1f)
    private val names = Spring(0f, 200f, 1f)
    private val lift = Spring(0f, 300f, 0.7f)
    private val music = Spring(0f, 140f, 0.9f)
    private val watching = Spring(0f, 140f, 0.9f)
    private val weather = Spring(0f, 140f, 0.9f)
    private val springs = listOf(frame, camX, camY, camW, scroll, top, moodT, glowT, heroT, photo, controls, idle, names, lift, music, watching, weather)

    private var moodFrom = Mood.DEFAULT
    private var moodTo = Mood.DEFAULT
    private var glowFrom: Bitmap? = null
    private var glowTo: Bitmap? = null
    private var heroFrom: Hero? = null
    private var heroTo: Hero? = null

    /** The small Home shows on the pages, and leaves for the titles. */
    var framed = false
        set(value) { field = value; frame.target = if (value) 1f else 0f; ticker.kick() }

    private val frameRect = RectF()
    private val clip = Path()
    /** Where a caption under the small Home goes. */
    val captionCentre: Int get() = frameRect.centerX().toInt()
    val captionTop: Int get() = (frameRect.bottom + 18f * density).toInt()
    private val density = resources.displayMetrics.density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val blobPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private fun text(size: Float, align: Paint.Align = Paint.Align.LEFT) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = size; textAlign = align
    }
    private val titleP = text(40f).apply { letterSpacing = -0.02f }
    private val lineP = text(16f)
    private val metaP = text(13f)
    private val nameP = text(13.5f, Paint.Align.CENTER)
    private val barP = text(19f, Paint.Align.RIGHT)
    private val chipP = text(13f)
    private var face = ""

    private val m = Matrix()
    private val rf = RectF()
    private val blob = softDisc()
    private val blobShader = BitmapShader(blob, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val grain = BitmapShader(noise(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    private var frameShadow: Bitmap? = null
    private val tileShadow = shadow(TILE_W, TILE_H, RADIUS, 13f, SHADOW_PAD)
    private val leftScrim = RadialGradient(120f, 195f, 520f, 0x52000000, 0, Shader.TileMode.CLAMP)
    private val bottomScrim = LinearGradient(0f, H * .42f, 0f, H, intArrayOf(0, 0x66000000, 0xB3000000.toInt()), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    private val topScrim = LinearGradient(0f, 0f, 0f, 110f, 0x59000000, 0, Shader.TileMode.CLAMP)
    private val tileEdge = LinearGradient(0f, -TILE_H / 2f, 0f, TILE_H / 2f, 0x59FFFFFF, 0x0FFFFFFF, Shader.TileMode.CLAMP)
    private val glare = LinearGradient(-TILE_W * .6f, -TILE_H / 2f, TILE_W * .6f, TILE_H / 2f,
        intArrayOf(0x3DFFFFFF, 0x0DFFFFFF, 0), floatArrayOf(0f, .38f, .7f), Shader.TileMode.CLAMP)
    private val artist: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.setup_artist,
        BitmapFactory.Options().apply { inScaled = false })
    private val cover = moonlight()
    private val coverShader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val coverFaded: Bitmap = Art.faded(cover)
    private val coverGlow: Bitmap = Art.glow(cover)
    private val card = house()

    /** From 1 to 0 after an app is picked up. */
    private var wiggle = 0f
    private var words = 1f
    private val ticker = Ticker(this) { dt -> step(dt).also { invalidate() } }
    private val tour = object : Runnable {
        override fun run() {
            val count = minOf(scene.apps.size, HOME_COLUMNS)
            if (scene.tourMs <= 0L || count < 2) return
            tourIndex = (maxOf(tourIndex, indexOf(scene.focus)) + 1) % count
            retarget()
            // One pass, ending where it started: a TV left on this page comes to rest.
            if (tourIndex != maxOf(0, indexOf(scene.focus))) postDelayed(this, scene.tourMs)
        }
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun indexOf(key: String?) = scene.apps.indexOfFirst { it.key == key }

    fun show(next: SetupScene) {
        if (next == scene) return
        if (next.moving && !scene.moving && next.choices.motion) wiggle = 1f
        scene = next
        removeCallbacks(tour)
        tourIndex = -1
        if (next.tourMs > 0) postDelayed(tour, next.tourMs)
        retarget()
    }

    /** Artwork arrived for apps already shown. */
    fun artChanged() = retarget()

    override fun onDetachedFromWindow() {
        removeCallbacks(tour)
        ticker.stop()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ticker.kick()
    }

    // ------------------------------------------------------------------ state

    private fun retarget() {
        val c = scene.choices
        if (face != c.typeface) {
            face = c.typeface
            titleP.typeface = Fonts.face(context.assets, face, 600, display = true)
            val label = Fonts.face(context.assets, face, 500)
            for (p in arrayOf(lineP, metaP, nameP, barP, chipP)) p.typeface = label
            heroFrom = null
        }
        val full = c.motion
        moodT.tune(if (full) 40f else 400f, 1f)
        glowT.tune(if (full) 40f else 400f, 1f)
        scroll.tune(if (full) 200f else 700f, 1f)
        top.tune(if (full) 140f else 600f, 1f)
        for (s in arrayOf(camX, camY, camW)) s.tune(if (full) 70f else 700f, 1f)

        val shown = if (tourIndex >= 0) scene.apps.getOrNull(tourIndex) else scene.apps.firstOrNull { it.key == scene.focus }
        layOut(shown, full)

        val row = (if (shown == null) minOf(scene.place, scene.apps.lastIndex) else scene.apps.indexOf(shown)).coerceAtLeast(0) / HOME_COLUMNS
        scroll.target = if (row == 0) 0f else ROW0 + row * PITCH - BROWSE_ROW_Y
        top.target = if (row == 0) 1f else 0f

        val hero = heroFor(shown)
        if (hero != heroTo) {
            heroFrom = heroTo
            heroTo = hero
            heroT.snap(0f)
            heroT.target = 1f
        }
        val dynamic = c.wallpaper == "dynamic"
        val mood = when {
            !dynamic -> Palette.theme(c.wallpaper)
            hero.track -> COVER
            else -> shown?.mood ?: moodTo
        }
        if (mood != moodTo) {
            moodFrom = Mood.lerp(moodFrom, moodTo, moodT.value)
            moodTo = mood
            moodT.snap(0f)
            moodT.target = 1f
        }
        val glow = if (!dynamic) null else if (hero.track) coverGlow else shown?.glow
        if (glow !== glowTo) {
            glowFrom = glowTo
            glowTo = glow
            glowT.snap(0f)
            glowT.target = 1f
        }
        photo.target = if (hero.track && c.artistPhotos) 1f else 0f
        idle.target = if (scene.idle) 1f else 0f
        controls.target = if (scene.controls) 1f else 0f
        names.target = if (c.names) 1f else 0f
        lift.target = if (scene.moving) 1f else 0f
        music.target = scene.music
        watching.target = scene.watching
        weather.target = scene.weather
        camX.target = scene.shot.x
        camY.target = scene.shot.y
        camW.target = scene.shot.w
        ticker.kick()
    }

    /** A new app grows in at its place, a removed one shrinks away, and the others slide over. */
    private fun layOut(shown: AppEntry?, full: Boolean) {
        val first = tiles.isEmpty()
        scene.apps.forEachIndexed { i, app ->
            val x = MARGIN + i % HOME_COLUMNS * (TILE_W + GAP)
            val y = ROW0 + i / HOME_COLUMNS * PITCH
            val tile = tiles[app.key]?.takeIf { it.app === app } ?: Tile(app).also {
                tiles[app.key]?.let { old -> it.appear.snap(old.appear.value) }
                it.x.snap(x)
                it.y.snap(y)
                if (first && !full) it.appear.snap(1f)
                tiles[app.key] = it
            }
            tile.x.target = x
            tile.y.target = y
            tile.appear.target = 1f
        }
        for ((key, tile) in tiles) {
            tile.focus.tune(if (full) 300f else 900f, if (full) 0.9f else 1f)
            tile.focus.target = if (key == shown?.key && !scene.controls) 1f else 0f
            if (scene.apps.none { it.key == key }) tile.appear.target = 0f
        }
    }

    /** As on Home: the track, something to continue, or else the date, a greeting and the forecast. */
    private fun heroFor(app: AppEntry?): Hero {
        if (scene.playing || app != null && scene.music > 0f && AppSupport.isMusic(app.pkg)) {
            val name = (app?.takeIf { AppSupport.isMusic(it.pkg) } ?: scene.apps.firstOrNull { AppSupport.isMusic(it.pkg) })?.label
            return Hero(if (name == null) "Now playing" else "$name · Now playing", "Clair de Lune", "Claude Debussy", "1:24 / 5:02", .28f, "Controls", track = true)
        }
        val shelf = scene.shelf
        shelf?.items?.firstOrNull()?.let {
            return Hero("${app?.label} · ${shelf.name}", it.title, it.detail, it.remaining, if (it.hasProgress) it.position.toFloat() / it.duration else 0f,
                titles(shelf.items.size), card = true)
        }
        if (scene.watching > 0f && app != null && app === videoApp(scene.apps)) {
            return Hero("${app.label} · Continue watching", "The Long Way Home", "", "24 min left", .62f, titles(3), card = true, sample = true)
        }
        return Hero(today, "Good evening", if (scene.choices.fahrenheit) "Partly cloudy · High 57° · Low 43°" else "Partly cloudy · High 14° · Low 6°", greeting = true)
    }

    private fun titles(count: Int) = if (count == 1) "1 title" else "$count titles"

    private fun step(dt: Float): Boolean {
        wiggle = (wiggle - dt / WIGGLE_S).coerceAtLeast(0f)
        var moving = false
        for (s in springs) moving = s.step(dt) or moving
        val each = tiles.values.iterator()
        while (each.hasNext()) {
            val t = each.next()
            moving = t.x.step(dt) or t.y.step(dt) or t.focus.step(dt) or t.appear.step(dt) or moving
            if (t.appear.target == 0f && t.appear.atRest) each.remove()
        }
        return moving || wiggle > 0f
    }

    // ------------------------------------------------------------------ drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val left = COLUMN_DP * density
        val width = w - left - MARGIN_DP * density
        val height = width * H / W
        frameRect.set(left, (h - height) / 2f, left + width, (h + height) / 2f)
        clip.rewind()
        clip.addRoundRect(frameRect, 16 * density, 16 * density, Path.Direction.CW)
        frameShadow = if (width > 0) shadow(width / 4f, height / 4f, 4 * density, 9 * density, 20 * density) else null
    }

    override fun onDraw(cv: Canvas) {
        val mood = Mood.lerp(moodFrom, moodTo, moodT.value)
        drawRoom(cv, mood)
        val shown = frame.value.coerceIn(0f, 1f)
        if (shown < .01f || frameRect.width() <= 0f) return
        val layer = cv.save()
        val grow = .95f + .05f * shown
        cv.scale(grow, grow, frameRect.centerX(), frameRect.centerY())
        frameShadow?.let {
            val pad = 80 * density
            rf.set(frameRect.left - pad, frameRect.top - pad + 14 * density, frameRect.right + pad, frameRect.bottom + pad + 14 * density)
            pic.alpha = (150 * shown).toInt()
            cv.drawBitmap(it, null, rf, pic)
            pic.alpha = 255
        }
        if (shown < 1f) cv.saveLayerAlpha(frameRect, (shown * 255).toInt())
        cv.save()
        cv.clipPath(clip)
        val k = frameRect.width() / camW.value
        cv.translate(frameRect.left, frameRect.top)
        cv.scale(k, k)
        cv.translate(-camX.value, -camY.value)
        drawHome(cv, mood)
        cv.restore()
        stroke.shader = null
        stroke.color = 0x2EFFFFFF
        stroke.strokeWidth = 1.5f * density
        cv.drawRoundRect(frameRect, 16 * density, 16 * density, stroke)
        cv.restoreToCount(layer)
    }

    private fun drawBlob(cv: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Float) {
        m.setScale(r * 2f / blob.width, r * 2f / blob.width)
        m.postTranslate(cx - r, cy - r)
        blobShader.setLocalMatrix(m)
        blobPaint.shader = blobShader
        blobPaint.color = withAlpha(color, alpha)
        cv.drawCircle(cx, cy, r, blobPaint)
    }

    /** A shader also takes the paint's own alpha, which the last thing drawn has left behind. */
    private fun shade(shader: Shader) { fill.shader = shader; fill.alpha = 255 }

    /** The dark room around the small Home, lit by its colours. */
    private fun drawRoom(cv: Canvas, mood: Mood) {
        val w = width.toFloat()
        val h = height.toFloat()
        cv.drawColor(lerpColor(0xFF07080C.toInt(), mood.base, .55f))
        drawBlob(cv, w * .70f, h * .44f, w * .56f, mood.a, .42f)
        drawBlob(cv, w * .98f, h * .86f, w * .46f, mood.b, .34f)
        drawBlob(cv, w * .02f, h * 1.04f, w * .38f, mood.c, .30f)
        shade(grain)
        cv.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private fun drawHome(cv: Canvas, mood: Mood) {
        cv.drawColor(mood.base)
        drawBlob(cv, W * .18f, H * .24f, W * .6f, mood.a, .9f)
        drawBlob(cv, W * .94f, H * .22f, W * .5f, mood.b, .8f)
        drawBlob(cv, W * .73f, H * .86f, W * .62f, mood.c, .9f)
        drawBlob(cv, W * -.01f, H * .98f, W * .42f, lerpColor(mood.a, mood.b, .5f), .5f)
        val g = glowT.value.coerceIn(0f, 1f)
        glowFrom?.let { drawGlow(cv, it, 1f - g) }
        glowTo?.let { drawGlow(cv, it, g) }
        fill.color = withAlpha(Color.BLACK, .12f + .38f * (1f - top.value.coerceIn(0f, 1f)))
        cv.drawRect(0f, 0f, W, FLOOR, fill)
        val p = photo.value.coerceIn(0f, 1f) * music.value.coerceIn(0f, 1f)
        if (p > .01f) {
            rf.set(0f, 0f, W, H)
            pic.alpha = (p * 255).toInt()
            cv.drawBitmap(artist, null, rf, pic)
            pic.alpha = 255
        }
        // As light as Home's, which also take their strength from the dimming above.
        fill.color = withAlpha(Color.BLACK, .12f + .38f * (1f - top.value.coerceIn(0f, 1f)))
        for (s in arrayOf(leftScrim, bottomScrim)) { fill.shader = s; cv.drawRect(0f, 0f, W, FLOOR, fill) }
        fill.shader = topScrim
        cv.drawRect(0f, 0f, W, 110f, fill)
        fill.shader = null

        val t = heroT.value.coerceIn(0f, 1f)
        // The words leave with a close-up that would cut them.
        words = 1f - maxOf(camX.value / 120f, (camY.value - 112f) / 100f).coerceIn(0f, 1f)
        val level = top.value.coerceIn(0f, 1f)
        heroFrom?.let { drawHero(cv, it, (1f - 2f * t).coerceAtLeast(0f) * level, 0f) }
        heroTo?.let { drawHero(cv, it, (2f * t - 1f).coerceAtLeast(0f) * level, 8f * (1f - t)) }
        var lifted: Tile? = null
        for (tile in tiles.values) if (tile.focus.target == 1f) lifted = tile else drawTile(cv, tile)
        lifted?.let { drawTile(cv, it) }
        drawBar(cv)
        drawIdle(cv)
    }

    private fun drawGlow(cv: Canvas, art: Bitmap, alpha: Float) {
        if (alpha < .01f) return
        rf.set(W * .265f, -H * .145f, W * 1.215f, W * .95f * 9f / 16f - H * .145f)
        pic.alpha = (alpha * .85f * (.4f + .6f * top.value.coerceIn(0f, 1f)) * 255).toInt()
        cv.drawBitmap(art, null, rf, pic)
        pic.alpha = 255
    }

    private fun drawTile(cv: Canvas, t: Tile) {
        val f = t.focus.value.coerceIn(0f, 1.2f)
        val appear = t.appear.value.coerceIn(0f, 1f)
        val cx = t.x.value + TILE_W / 2f
        val cy = t.y.value - scroll.value + TILE_H / 2f
        val alpha = appear * ((cy - TILE_H / 2f) / 120f + .35f).coerceIn(0f, 1f)
        if (alpha < .01f || cy - TILE_H > H) return
        val up = if (f > .5f) lift.value else 0f
        val s = (.8f + .2f * appear) * (1f + .10f * f + .06f * up)
        cv.save()
        cv.translate(cx, cy)
        if (f > .5f && wiggle > 0f) cv.rotate(sin(wiggle * WIGGLE_S * 18f) * 2f * wiggle)
        cv.scale(s, s)
        val drop = 5f + 14f * f + 10f * up
        rf.set(-TILE_W / 2f - SHADOW_PAD, -TILE_H / 2f - SHADOW_PAD + drop, TILE_W / 2f + SHADOW_PAD, TILE_H / 2f + SHADOW_PAD + drop)
        pic.alpha = ((.32f + .4f * f.coerceAtMost(1f)) * alpha * 255).toInt()
        cv.drawBitmap(tileShadow, null, rf, pic)
        rf.set(-TILE_W / 2f, -TILE_H / 2f, TILE_W / 2f, TILE_H / 2f)
        val art = t.app.art
        if (art == null) {
            fill.color = withAlpha(0xFF2A2D36.toInt(), alpha)
            cv.drawRoundRect(rf, RADIUS, RADIUS, fill)
            nameP.alpha = (alpha * 200).toInt()
            cv.drawText(fit(t.app.label, nameP, TILE_W - 16f), 0f, 5f, nameP)
        } else {
            if (t.shaderFor !== art) {
                t.shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                t.shaderFor = art
            }
            m.setScale(TILE_W / art.width, TILE_H / art.height)
            m.postTranslate(-TILE_W / 2f, -TILE_H / 2f)
            t.shader!!.setLocalMatrix(m)
            pic.shader = t.shader
            pic.alpha = (alpha * 255).toInt()
            cv.drawRoundRect(rf, RADIUS, RADIUS, pic)
            pic.shader = null
        }
        pic.alpha = 255
        if (f > .01f) {
            fill.shader = glare
            fill.alpha = (.6f * f.coerceAtMost(1f) * alpha * 255).toInt()
            cv.drawRoundRect(rf, RADIUS, RADIUS, fill)
            fill.shader = null
            fill.alpha = 255
        }
        stroke.shader = tileEdge
        stroke.strokeWidth = 1f
        stroke.alpha = ((.35f + .65f * f.coerceAtMost(1f)) * alpha * 255).toInt()
        cv.drawRoundRect(rf, RADIUS, RADIUS, stroke)
        stroke.shader = null
        stroke.alpha = 255
        if (up > .01f) {
            stroke.color = withAlpha(SetupList.MINT, alpha * up.coerceAtMost(1f))
            stroke.strokeWidth = 4f
            rf.inset(-4f, -4f)
            cv.drawRoundRect(rf, RADIUS + 4f, RADIUS + 4f, stroke)
        }
        cv.restore()
        val name = maxOf(names.value, f).coerceIn(0f, 1f)
        if (name > .02f) {
            nameP.alpha = (alpha * name * 255).toInt()
            cv.drawText(fit(t.app.label, nameP, TILE_W + 16f), cx, cy + TILE_H / 2f * s + 20f + 4f * f, nameP)
        }
    }

    private fun drawHero(cv: Canvas, h: Hero, shown: Float, dy: Float) {
        // A part that waits for access is faint until it is connected.
        val level = if (h.track) music.value else if (h.sample) watching.value else 1f
        val whole = shown * level.coerceIn(0f, 1f)
        if (whole < .01f) return
        if (h.card) drawCard(cv, h, whole, dy)
        val cover = if (h.track) whole * (1f - photo.value.coerceIn(0f, 1f)) else 0f
        if (cover > .01f) {
            rf.set(W - 380f, dy - 8f, W, dy + 372f)
            pic.alpha = (cover * 255).toInt()
            cv.drawBitmap(coverFaded, null, rf, pic)
            pic.alpha = 255
        }
        val alpha = whole * words
        if (alpha < .01f) return
        val open = if (h.track) controls.value.coerceIn(0f, 1f) else 0f
        val base = (if (h.meta.isEmpty()) 202f else 174f) + dy - 38f * open
        val max = if (h.card) 560f else 620f
        metaP.alpha = (alpha * 158).toInt()
        cv.drawText(fit(h.context, metaP, max), MARGIN + 1f, base - 42f, metaP)
        titleP.alpha = (alpha * 255).toInt()
        cv.save()
        cv.scale(1f - .2f * open, 1f - .2f * open, MARGIN, base)
        cv.drawText(fit(h.title, titleP, max), MARGIN, base, titleP)
        cv.restore()
        lineP.alpha = (alpha * 195 * if (h.greeting) weather.value.coerceIn(0f, 1f) else 1f).toInt()
        cv.drawText(fit(h.line, lineP, max), MARGIN + 1f, base + 25f - 3f * open, lineP)
        if (open > .01f) drawControls(cv, alpha * open)
        drawMeta(cv, h, base, alpha * (1f - open))
    }

    /** What is left of it, and what Up opens. */
    private fun drawMeta(cv: Canvas, h: Hero, base: Float, alpha: Float) {
        if (alpha < .01f) return
        if (h.meta.isNotEmpty()) {
            metaP.alpha = (alpha * 204).toInt()
            cv.drawText(h.meta, MARGIN + 1f, base + 52f, metaP)
            if (h.progress > 0f) {
                val x = MARGIN + 13f + metaP.measureText(h.meta)
                bar(cv, x, base + 45f, 180f, 3f, withAlpha(Color.WHITE, .22f * alpha))
                bar(cv, x, base + 45f, 180f * h.progress.coerceIn(.03f, 1f), 3f, withAlpha(Color.WHITE, .92f * alpha))
            }
        }
        if (h.more.isEmpty()) return
        val y = base + if (h.progress > 0f) 80f else 56f
        cv.save()
        cv.rotate(-90f, MARGIN + 6f, y - 4f)
        Glyphs.draw(cv, "chevron", MARGIN + 6f, y - 4f, 12f, withAlpha(Color.WHITE, .56f * alpha))
        cv.restore()
        metaP.alpha = (alpha * 143).toInt()
        cv.drawText(h.more, MARGIN + 18f, y, metaP)
    }

    /** Previous, pause and next, with pause highlighted. */
    private fun drawControls(cv: Canvas, alpha: Float) {
        val y = 214f
        for (i in 0..2) {
            val x = MARGIN + 20f + i * 64f
            val main = i == 1
            fill.color = withAlpha(Color.WHITE, if (main) alpha else .14f * alpha)
            cv.drawCircle(x, y, if (main) 28f else 20f, fill)
            Glyphs.draw(cv, if (i == 0) "media-prev" else if (main) "media-pause" else "media-next", x, y, if (main) 22f else 16f,
                if (main) withAlpha(0xFF16181D.toInt(), alpha) else withAlpha(Color.WHITE, .92f * alpha))
        }
    }

    private fun drawCard(cv: Canvas, h: Hero, alpha: Float, dy: Float) {
        val left = W - MARGIN - CARD_W
        val y = 126f + dy
        rf.set(left - SHADOW_PAD, y - SHADOW_PAD + 10f, left + CARD_W + SHADOW_PAD, y + CARD_H + SHADOW_PAD + 10f)
        pic.alpha = (alpha * 128).toInt()
        cv.drawBitmap(tileShadow, null, rf, pic)
        rf.set(left, y, left + CARD_W, y + CARD_H)
        if (h.sample) {
            pic.alpha = (alpha * 255).toInt()
            cv.drawBitmap(card, null, rf, pic)
        } else {
            // A real title, without its picture: setup downloads nothing.
            shade(LinearGradient(rf.left, rf.top, rf.right, rf.bottom, withAlpha(lerpColor(moodTo.a, Color.WHITE, .34f), alpha),
                withAlpha(lerpColor(moodTo.b, Color.BLACK, .22f), alpha), Shader.TileMode.CLAMP))
            cv.drawRoundRect(rf, 10f, 10f, fill)
            fill.shader = null
            Glyphs.draw(cv, "play", rf.centerX(), rf.centerY(), 44f, withAlpha(Color.WHITE, .92f * alpha))
        }
        pic.alpha = 255
    }

    private fun bar(cv: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        rf.set(x, y, x + w, y + h)
        fill.color = color
        cv.drawRoundRect(rf, h / 2f, h / 2f, fill)
    }

    private fun drawBar(cv: Canvas) {
        val y = 46f
        for (i in 0..1) {
            val x = W - MARGIN - 17f - (1 - i) * 46f
            fill.color = withAlpha(Color.WHITE, .14f)
            cv.drawCircle(x, y, 17f, fill)
            Glyphs.draw(cv, if (i == 0) "search" else "controls", x, y, 17f, withAlpha(Color.WHITE, .9f))
        }
        var right = W - MARGIN - 17f - 46f - 17f - 18f
        val clock = if (scene.choices.clock24) "20:30" else "8:30"
        barP.alpha = 255
        cv.drawText(clock, right, y + 7f, barP)
        right -= barP.measureText(clock) + 16f
        // A faint part takes its whole place; one that is off closes up.
        val w = weather.value.coerceIn(0f, 1f)
        val room = (w / SetupScene.WAITING).coerceAtMost(1f)
        val degrees = if (scene.choices.fahrenheit) "54°" else "12°"
        if (w > .01f) {
            barP.alpha = (w * 230).toInt()
            cv.drawText(degrees, right, y + 7f, barP)
            Glyphs.draw(cv, "partly-night", right - barP.measureText(degrees) - 14f, y, 20f, withAlpha(Color.WHITE, .92f * w))
        }
        right -= (barP.measureText(degrees) + 24f) * room + 20f
        val chip = music.value.coerceIn(0f, 1f) * if (heroTo?.track == true) 1f - heroT.value.coerceIn(0f, 1f) else 1f
        if (chip > .01f) drawChip(cv, right, y, chip)
    }

    private fun drawChip(cv: Canvas, right: Float, y: Float, alpha: Float) {
        val label = "Clair de Lune · Claude Debussy"
        val left = right - (17f + 13f + 10f + chipP.measureText(label) + 10f + 14f + 13f)
        rf.set(left, y - 17f, right, y + 17f)
        fill.color = withAlpha(Color.WHITE, .14f * alpha)
        cv.drawRoundRect(rf, 17f, 17f, fill)
        m.setScale(26f / cover.width, 26f / cover.width)
        m.postTranslate(left + 4f, y - 13f)
        coverShader.setLocalMatrix(m)
        pic.shader = coverShader
        pic.alpha = (alpha * 255).toInt()
        cv.drawCircle(left + 17f, y, 13f, pic)
        pic.shader = null
        pic.alpha = 255
        chipP.alpha = (alpha * 235).toInt()
        cv.drawText(label, left + 40f, y + 4.5f, chipP)
        Glyphs.draw(cv, "media-pause", right - 19f, y, 14f, withAlpha(Color.WHITE, .92f * alpha))
    }

    /** The dim display after a minute without input: the artist, or the cover without artist photos. */
    private fun drawIdle(cv: Canvas) {
        val a = idle.value.coerceIn(0f, 1f)
        if (a < .01f) return
        fill.color = withAlpha(Color.BLACK, a)
        cv.drawRect(0f, 0f, W, H, fill)
        val art = if (scene.choices.artistPhotos) artist else cover
        val s = W / art.width
        rf.set(0f, (H - art.height * s) / 2f, W, (H + art.height * s) / 2f)
        pic.alpha = (a * 96).toInt()
        cv.drawBitmap(art, null, rf, pic)
        pic.alpha = 255
        titleP.textSize = 28f
        titleP.alpha = (a * 170).toInt()
        cv.drawText("Clair de Lune", MARGIN, H - 80f, titleP)
        titleP.textSize = 40f
        lineP.alpha = (a * 130).toInt()
        cv.drawText("Claude Debussy", MARGIN, H - 54f, lineP)
    }

    private fun fit(text: String, paint: TextPaint, max: Float): String =
        if (paint.measureText(text) <= max) text else TextUtils.ellipsize(text, paint, max, TextUtils.TruncateAt.END).toString()

    // ------------------------------------------------------------------ pictures, made once

    private fun softDisc(): Bitmap {
        // Larger than Home's: this one is drawn at full resolution, where a small disc shows its grid.
        val size = 512
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        Canvas(b).drawPaint(Paint().apply {
            shader = RadialGradient(size / 2f, size / 2f, size / 2f,
                intArrayOf(0xFF000000.toInt(), 0xB0000000.toInt(), 0x50000000, 0x18000000, 0), floatArrayOf(0f, .3f, .58f, .8f, 1f), Shader.TileMode.CLAMP)
        })
        return b
    }

    private fun noise(): Bitmap {
        val n = 96
        val random = Random(7)
        return Bitmap.createBitmap(IntArray(n * n) { random.nextInt(256).let { v -> Color.argb(10, v, v, v) } }, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun shadow(w: Float, h: Float, radius: Float, blur: Float, pad: Float): Bitmap {
        val b = Bitmap.createBitmap((w + pad * 2).toInt(), (h + pad * 2).toInt(), Bitmap.Config.ALPHA_8)
        Canvas(b).drawRoundRect(RectF(pad, pad, pad + w, pad + h), radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) })
        return b
    }

    /** Clair de Lune's cover: a moon over still water. */
    private fun moonlight(): Bitmap {
        val n = 320f
        val b = Bitmap.createBitmap(n.toInt(), n.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, n, intArrayOf(0xFF0B1330.toInt(), 0xFF2C4C93.toInt(), 0xFF0C1838.toInt()), floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, n, n, p)
        p.shader = RadialGradient(n / 2f, n * .38f, n * .42f, 0x8CCFDDFF.toInt(), 0, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, n, n, p)
        p.shader = null
        p.color = 0xFFF3F1E2.toInt()
        c.drawCircle(n / 2f, n * .38f, n * .16f, p)
        for (i in 0..6) {
            val w = n * (.30f - .03f * i) * if (i % 2 == 0) 1f else .6f
            p.color = withAlpha(0xFFF3F1E2.toInt(), .62f - .07f * i)
            val y = n * (.68f + .04f * i)
            c.drawRoundRect(n / 2f - w / 2f, y, n / 2f + w / 2f, y + n * .012f, 4f, 4f, p)
        }
        return b
    }

    /** The Long Way Home: dusk, hills, and a road to a lit window. */
    private fun house(): Bitmap {
        val w = CARD_W * 2f
        val h = CARD_H * 2f
        val b = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.clipPath(Path().apply { addRoundRect(0f, 0f, w, h, 20f, 20f, Path.Direction.CW) })
        p.shader = LinearGradient(0f, 0f, 0f, h * .8f, intArrayOf(0xFF2C2E63.toInt(), 0xFF8E4A7D.toInt(), 0xFFF0925E.toInt(), 0xFFFFCF8A.toInt()), floatArrayOf(0f, .42f, .78f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = RadialGradient(w * .30f, h * .60f, h * .55f, 0xB3FFE7B0.toInt(), 0, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        p.color = 0xFFFFEFC9.toInt()
        c.drawCircle(w * .30f, h * .60f, h * .075f, p)
        fun hill(color: Int, vararg y: Float) {
            p.color = color
            c.drawPath(Path().apply {
                moveTo(0f, h)
                lineTo(0f, h * y[0])
                cubicTo(w * .2f, h * y[1], w * .36f, h * y[2], w * .55f, h * y[3])
                cubicTo(w * .72f, h * y[4], w * .88f, h * y[5], w, h * y[6])
                lineTo(w, h)
                close()
            }, p)
        }
        hill(0xFF6C3C6E.toInt(), .66f, .56f, .68f, .62f, .55f, .60f, .52f)
        hill(0xFF452C5A.toInt(), .76f, .74f, .66f, .72f, .78f, .62f, .66f)
        hill(0xFF241D3E.toInt(), .90f, .84f, .88f, .80f, .72f, .78f, .84f)
        p.color = 0xFFB98A6E.toInt()
        c.drawPath(Path().apply {
            moveTo(w * .30f, h)
            cubicTo(w * .50f, h * .93f, w * .46f, h * .88f, w * .60f, h * .85f)
            cubicTo(w * .68f, h * .83f, w * .70f, h * .81f, w * .725f, h * .775f)
            lineTo(w * .735f, h * .775f)
            cubicTo(w * .72f, h * .83f, w * .70f, h * .85f, w * .63f, h * .88f)
            cubicTo(w * .55f, h * .92f, w * .58f, h * .95f, w * .46f, h)
            close()
        }, p)
        val x = w * .73f
        val y = h * .775f
        p.color = 0xFF17132B.toInt()
        c.drawRect(x - 20f, y - 26f, x + 24f, y + 2f, p)
        c.drawPath(Path().apply { moveTo(x - 27f, y - 25f); lineTo(x + 2f, y - 46f); lineTo(x + 31f, y - 25f); close() }, p)
        c.drawRect(x + 11f, y - 46f, x + 18f, y - 30f, p)
        p.color = 0xFFFFD77A.toInt()
        c.drawRect(x - 9f, y - 19f, x + 1f, y - 8f, p)
        c.drawRect(x + 7f, y - 19f, x + 16f, y - 8f, p)
        return b
    }
}
