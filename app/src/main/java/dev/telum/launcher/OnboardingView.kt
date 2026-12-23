package dev.telum.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * First-run setup, and setup again from Control centre. Each page is a list on the left. On the
 * right, the small Home of [SetupStage] stays from page to page and shows every choice at once.
 */
@SuppressLint("ViewConstructor") // Created by MainActivity with its settings and callbacks, never from XML.
class OnboardingView(
    context: Context,
    private val prefs: Prefs,
    private val host: Host,
    showIntro: Boolean = true,
) : FrameLayout(context) {
    interface Host {
        fun musicReady(): Boolean
        fun watchingReady(): Boolean
        fun plexLinked(): Boolean
        fun connectMusic()
        fun connectWatching()
        fun linkPlex()
        fun chooseCity()
        fun retryApps()
        fun previewActivities(result: (Map<String, List<Shelf>>) -> Unit)
        fun finish(choices: SetupChoices, selection: SetupApps)
        fun exit()
    }

    private companion object {
        /** When the title's button appears. The title's own sequence runs a second longer. */
        const val TITLE_ACTION_MS = 4000L
        const val APPS = 0
        const val STYLE = 1
        const val FEATURES = 2
        const val CONNECT = 3
        val BACKGROUNDS = listOf("dynamic", "aurora", "ocean", "sunset", "forest", "graphite")
        val AURORA = intArrayOf(0xFF2BB39A.toInt(), 0xFF4A56C8.toInt(), 0xFFB04AA8.toInt())
        val ARROWS = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
        val OK = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A)
    }

    private val muted = Color.rgb(168, 181, 201)
    private var choices = prefs.setupDraft()
    private var step = prefs.setupStep
    private val replay = prefs.onboardingComplete

    private val stage = SetupStage(context)
    /** The page's own part: the list on the left and a caption under the small Home. */
    private val page = FrameLayout(context)
    private val panel = column()
    private val caption = TextView(context)
    private var noted = ""
    /** The opening and closing titles. */
    private val cover = column()
    private var list: SetupList? = null
    private val buttons = mutableListOf<TextView>()

    private var entries = emptyList<AppEntry>()
    private var inventoryLoaded = false
    private var inventoryChanged = false
    /** Final touches changed during a fade; it refreshes when the fade ends. */
    private var connectionsChanged = false
    private var selection = prefs.setupApps()
    private var transitioning = false
    private var titling = false
    private var opening = false
    private var titleAction: View? = null
    private var connectionsFrom = STYLE
    private var shelves: Map<String, List<Shelf>>? = null
    private var previewing = false

    /** The app picked up with a long OK, and the order to go back to. */
    private var moving: String? = null
    private var beforeMove: SetupApps? = null
    /** The OK that picked the app up is still down; only the next one places it. */
    private var canPlace = false

    // Declared before init, which posts it for the opening title.
    private val revealAction = Runnable {
        val action = titleAction ?: return@Runnable
        action.isFocusable = true
        action.requestFocus()
        action.animate().alpha(1f).translationY(0f).setDuration(if (choices.motion) 600L else 150L).start()
    }

    init {
        addView(stage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panel.gravity = Gravity.CENTER_VERTICAL
        panel.clipChildren = false
        panel.clipToPadding = false
        page.clipChildren = false
        panel.setPadding(0, dp(40), 0, dp(40))
        page.addView(panel, LayoutParams(dp(318), LayoutParams.MATCH_PARENT).apply { marginStart = dp(34) })
        page.addView(caption, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        cover.gravity = Gravity.CENTER
        // The title's glow is taller than the title.
        cover.clipChildren = false
        addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        stage.show(SetupScene(choices))
        if (showIntro) {
            alpha = 0f
            title(opening = true)
            post { animate().alpha(1f).setDuration(if (choices.motion) 900L else 300L).start() }
        } else render()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Centred under the small Home, whose place follows the screen's shape.
        val x = stage.captionCentre - caption.measuredWidth / 2
        caption.layout(x, stage.captionTop, x + caption.measuredWidth, stage.captionTop + caption.measuredHeight)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun label(view: TextView, value: String, size: Float, color: Int, weight: Int) = view.apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Fonts.face(context.assets, choices.typeface, weight)
        includeFontPadding = false
    }

    /** Home's round controls as a button: a light wash, and white with dark words when highlighted. */
    private fun button(title: String, action: () -> Unit): TextView = label(TextView(context), title, 15f, Color.WHITE, 700).apply {
        val shape = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0x24FFFFFF) }
        id = generateViewId()
        gravity = Gravity.CENTER
        isSingleLine = true
        minWidth = dp(120)
        setPadding(dp(20), 0, dp(20), 0)
        background = shape
        isFocusable = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        setOnClickListener { if (!transitioning) action() }
        setOnFocusChangeListener { view, focused ->
            shape.setColor(if (focused) Color.WHITE else 0x24FFFFFF)
            setTextColor(if (focused) SetupList.DARK else Color.WHITE)
            view.animate().scaleX(if (focused) 1.04f else 1f).scaleY(if (focused) 1.04f else 1f).setDuration(120L).start()
            if (focused && !titling) showScene(null)
        }
    }

    /** Fades one page or title out and the next one in. The small Home stays where it is. */
    private fun fadeTo(out: Long = 170L, back: Long = 260L, forward: Boolean = true, after: () -> Unit) {
        if (transitioning) return
        transitioning = true
        val shift = if (choices.motion) dp(if (forward) 20 else -20).toFloat() else 0f
        val leaving = if (titling) cover else page
        leaving.animate().cancel()
        leaving.animate().alpha(0f).translationX(if (titling) 0f else -shift).setDuration(if (choices.motion) out else 70L).withEndAction {
            after()
            if (!isAttachedToWindow) return@withEndAction
            val arriving = if (titling) cover else page
            arriving.alpha = 0f
            arriving.translationX = if (titling) 0f else shift
            arriving.animate().alpha(1f).translationX(0f).setDuration(if (choices.motion) back else 80L).withEndAction {
                transitioning = false
                if (titling) return@withEndAction
                if (step == APPS && inventoryChanged) render()
                else if (step == CONNECT && connectionsChanged) refresh()
            }.start()
        }.start()
    }

    // ------------------------------------------------------------------ titles

    /** The opening and closing screens. Their button appears after [TITLE_ACTION_MS]. */
    private fun title(opening: Boolean) {
        titling = true
        this.opening = opening
        removeCallbacks(revealAction)
        clearPage()
        stage.framed = false
        val headline = when {
            opening && replay -> "Welcome back."
            opening -> "Welcome to your new Home."
            replay -> "All set."
            else -> "Make yourself at home."
        }
        val view = SetupTitleView(context, headline, choices.typeface, choices.motion)
        cover.addView(view, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(240)))
        val action = button(if (opening) "Next" else "Enter Telum") { if (opening) leaveTitle() else enter() }
        action.alpha = 0f
        action.translationY = dp(14).toFloat()
        action.isFocusable = false
        cover.addView(action, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(12) })
        titleAction = action
        view.play()
        postDelayed(revealAction, TITLE_ACTION_MS)
    }

    /** Starts the opening title again as the intro that covered it dissolves. */
    fun replayTitle() {
        if (!titling || !opening) return
        animate().cancel()
        alpha = 0f
        title(opening = true)
        animate().alpha(1f).setDuration(if (choices.motion) 900L else 300L).start()
    }

    /** To the page [step] names: the first one, or the one that led to the closing title. */
    private fun leaveTitle() = fadeTo(out = 700L, back = 450L) {
        titling = false
        titleAction = null
        render()
    }

    private fun enter() {
        val draft = selection ?: return
        if (transitioning) return
        transitioning = true
        animate().cancel()
        animate().alpha(0f).setDuration(if (choices.motion) 900L else 250L)
            .withEndAction { host.finish(choices, draft) }.start()
    }

    // ------------------------------------------------------------------ navigation

    private fun go(next: Int) {
        if (next == CONNECT) connectionsFrom = step
        fadeTo(forward = next > step) {
            step = next
            prefs.setupStep = next
            render()
        }
    }

    /** Final touches has nothing to connect with every feature off. Setup then ends, and resumes, on this page. */
    private fun goOn() = if (choices.music || choices.watching || choices.weather) go(CONNECT) else finish()

    private fun finish() {
        val draft = selection ?: return
        if (draft.selected.isEmpty()) { go(APPS); return }
        fadeTo(out = 600L, back = 400L) { title(opening = false) }
    }

    private fun exit() {
        if (transitioning) return
        transitioning = true
        animate().cancel()
        animate().alpha(0f).setDuration(if (choices.motion) 400L else 70L).withEndAction { host.exit() }.start()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(revealAction)
        animate().cancel()
        page.animate().cancel()
        cover.animate().cancel()
        super.onDetachedFromWindow()
    }

    fun appsChanged(available: List<AppEntry>) {
        if (moving != null) drop(keep = true)
        entries = available
        inventoryLoaded = true
        inventoryChanged = true
        val keys = entries.map { it.key }
        val visible = keys.filter { it !in prefs.hidden }.toSet()
        selection = (selection ?: SetupApps(keys, visible)).reconcile(keys, visible)
        prefs.saveSetupApps(selection!!)
        if (step == CONNECT) refreshConnections()
        else if (!titling && !transitioning) if (step == APPS) render() else refresh()
    }

    fun artChanged(available: List<AppEntry>) {
        entries = available
        stage.artChanged()
    }

    fun back(): Boolean {
        if (transitioning) return true
        if (titling) {
            // With no button to focus yet, Back arrives from the activity, past dispatchKeyEvent.
            if (opening) { if (replay) exit() } else if (titleAction?.isFocusable == true) leaveTitle()
            return true
        }
        if (moving != null) drop(keep = false)
        else if (step > APPS) go(if (step == CONNECT) connectionsFrom else step - 1)
        else if (replay) exit()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (transitioning) return true
        if (titling && titleAction?.isFocusable != true) return true
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (!down) back()
            return true
        }
        val list = list
        if (moving != null) {
            if (event.keyCode in ARROWS) {
                if (down && event.keyCode == KeyEvent.KEYCODE_DPAD_UP) shift(-1)
                if (down && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) shift(1)
                return true
            }
            if (event.keyCode in OK) {
                if (down && event.repeatCount == 0) canPlace = true
                if (down || canPlace) {
                    if (!down) drop(keep = true)
                    return true
                }
            }
        }
        if (list != null && event.keyCode in ARROWS) {
            if (down) arrow(list, event.keyCode)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * The list and its buttons are one loop: Up from the first row reaches the button below the last.
     * The apps have nothing for Right to change, so there it skips to the button, and Left comes back.
     */
    private fun arrow(list: SetupList, key: Int) {
        val button = buttons.indexOfFirst { it.isFocused }
        val first = buttons.firstOrNull { it.isEnabled }
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> if (button >= 0) list.focusEdge(last = true) else if (!list.advance(-1)) first?.requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (button < 0 && !list.advance(1)) first?.requestFocus()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (button < 0) list.change(-1)
                else if (buttons.getOrNull(button - 1)?.takeIf { it.isEnabled }?.requestFocus() != true && step == APPS) list.focusRow(list.current)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (button >= 0) buttons.getOrNull(button + 1)?.requestFocus() else if (step == APPS) first?.requestFocus() else list.change(1)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (transitioning || (titling && titleAction?.isFocusable != true)) true else super.dispatchTouchEvent(event)

    /**
     * After a permission screen, the city dialog or a background read. With TV listings access
     * already granted (a rerun), the read for Live Activities can take only tens of milliseconds,
     * so it can finish before this page is attached or while it is still fading in. Neither may
     * drop the result: a page not yet attached refreshes anyway, and a fading one refreshes when
     * the fade ends.
     */
    fun refreshConnections() {
        if (step != CONNECT || titling) return
        if (transitioning) connectionsChanged = true else refresh()
    }

    private fun update(next: SetupChoices) {
        val font = next.typeface != choices.typeface
        choices = next
        prefs.saveSetupDraft(choices)
        if (font) render(list?.current) else refresh()
    }

    // ------------------------------------------------------------------ pages

    private fun clearPage() {
        panel.removeAllViews()
        cover.removeAllViews()
        buttons.clear()
        list = null
        caption.animate().cancel()
        caption.text = ""
        noted = ""
    }

    /** Builds the page of [step]. With [focus], it replaces the same page in place. */
    private fun render(focus: String? = null) {
        val before = list
        inventoryChanged = false
        clearPage()
        stage.framed = true
        val inset = dp(14)
        panel.addView(dots(if (step < FEATURES) step + 1 else step), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(6)).apply { marginStart = inset })
        panel.addView(label(TextView(context), listOf("Bring over your favourites", "Choose a style", "Features", "Final touches")[step], 30f, Color.WHITE, 700),
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = inset; topMargin = dp(16); bottomMargin = dp(18) })
        if (step == APPS && entries.isEmpty()) {
            panel.addView(label(TextView(context), if (inventoryLoaded) "No apps found." else "Loading apps…", 18f, muted, 500),
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = inset; bottomMargin = dp(20) })
            showButtons("Try again" to { host.retryApps() })
            stage.show(SetupScene(choices))
            buttons.first().requestFocus()
            return
        }
        val next = when (step) {
            APPS -> "Continue" to { if (selection!!.selected.isNotEmpty()) go(STYLE) }
            STYLE -> null
            FEATURES -> "Continue" to { goOn() }
            else -> (if (replay) "Save and Enter" else "Finish") to { finish() }
        }
        val leave = if (replay) "Exit setup" to { exit() } else null
        val shown = SetupList(context, choices.typeface, choices.motion, if (next == null && leave == null) 0 else dp(62)) { showScene(it) }
        list = shown
        panel.addView(shown, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        showButtons(next, leave)
        if (focus != null && before != null) shown.restore(before)
        refresh()
        if (shown.focusRow(focus)) return
        when (step) {
            APPS -> shown.focusRow(entriesInOrder().firstOrNull()?.key)
            STYLE -> shown.focusRow(if (choices.presetName == "Custom") "keep" else if (choices == SetupChoices.MINIMAL) "minimal" else "recommended")
            else -> if (!shown.focusEdge(last = false)) buttons.first().requestFocus()
        }
    }

    /** Brings the page up to date in place: its rows, its buttons, and the small Home. */
    private fun refresh() {
        connectionsChanged = false
        val list = list ?: return
        list.show(when (step) {
            APPS -> appRows()
            STYLE -> styleRows()
            FEATURES -> featureRows()
            else -> connectionRows()
        })
        if (step == APPS) buttons.first().let { next ->
            next.isEnabled = selection!!.selected.isNotEmpty()
            next.isFocusable = next.isEnabled
            next.alpha = if (next.isEnabled) 1f else .35f
        }
        showScene(if (list.hasRowFocus) list.current else null)
    }

    private fun showButtons(vararg shown: Pair<String, () -> Unit>?) {
        val row = LinearLayout(context)
        for ((title, action) in shown.filterNotNull()) {
            val view = button(title, action)
            buttons += view
            row.addView(view, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(10) })
        }
        if (buttons.isNotEmpty()) panel.addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(14); topMargin = dp(18) })
        row.clipChildren = false
    }

    /** The place in setup. Features belong to the style, so the two pages share a dot. */
    private fun dots(place: Int) = LinearLayout(context).apply {
        contentDescription = "Step $place of 3"
        for (i in 1..3) {
            val dot = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(if (i == place) SetupList.MINT else 0x40FFFFFF) }
            addView(View(context).apply { background = dot }, LinearLayout.LayoutParams(dp(if (i == place) 20 else 6), dp(6)).apply { marginEnd = dp(6) })
        }
    }

    /** One line under the small Home, about the highlighted row. */
    private fun note(text: String) {
        if (text == noted) return
        noted = text
        caption.animate().cancel()
        caption.animate().alpha(0f).setDuration(if (caption.text.isEmpty()) 0L else 90L).withEndAction {
            label(caption, text, 15f, 0xD9FFFFFF.toInt(), 600)
            caption.animate().alpha(1f).setDuration(180L).start()
        }.start()
    }

    /** What the small Home shows for the highlighted row, or for a button without one. */
    private fun showScene(key: String?) {
        note(when {
            step == APPS && moving == null && canMove(key) -> "Hold OK to move"
            choices.artistPhotos && (key == "photos" || key == "connectMusic") -> "Artist photos send names to TheAudioDB."
            else -> ""
        })
        val apps = chosenApps()
        val video = SetupStage.videoApp(apps)?.key ?: apps.firstOrNull()?.key
        val home = SetupScene(choices, apps, video)
        val track = home.copy(playing = true, focus = apps.take(HOME_COLUMNS).firstOrNull { AppSupport.isMusic(it.pkg) }?.key)
        stage.show(when (step) {
            APPS -> home.copy(focus = if (key == null || key == "all") apps.firstOrNull()?.key else key, place = placeOf(key), moving = moving != null, music = 0f, watching = 0f)
            STYLE -> when (key) {
                "recommended" -> SetupScene(SetupChoices.RECOMMENDED, apps, video, tourMs = 2600L)
                "minimal" -> SetupScene(SetupChoices.MINIMAL, apps, video)
                else -> home
            }
            FEATURES -> when (key) {
                "wallpaper" -> if (choices.wallpaper == "dynamic") home.copy(tourMs = 1500L) else home
                "motion" -> home.copy(tourMs = 1100L)
                "music" -> track.copy(controls = choices.music, playing = choices.music)
                "weather", "units" -> home.copy(shot = SetupShot.FORECAST, watching = 0f)
                "clock" -> home.copy(shot = SetupShot.BAR)
                "idle" -> track.copy(idle = choices.musicIdle)
                "photos" -> track
                "names" -> home.copy(shot = SetupShot.TILES)
                "font" -> home.copy(shot = SetupShot.TITLE)
                else -> home
            }
            else -> connectionScene(if (key == "connectMusic") track.copy(controls = true) else home, key)
        })
    }

    // ------------------------------------------------------------------ 1. apps

    private fun entriesInOrder(): List<AppEntry> {
        val byKey = entries.associateBy { it.key }
        return selection?.order.orEmpty().mapNotNull { byKey[it] }
    }

    private fun chosenApps(): List<AppEntry> = selection?.selected.orEmpty().let { chosen -> entriesInOrder().filter { it.key in chosen } }

    /** Moving shows on Home only for a chosen app with another to pass. */
    private fun canMove(key: String?) = selection?.selected.orEmpty().let { key in it && it.size > 1 }

    /** How many tiles come before the app: an app that isn't chosen has no tile of its own. */
    private fun placeOf(key: String?) = selection?.let { draft -> draft.order.takeWhile { it != key }.count { it in draft.selected } } ?: 0

    private fun appRows(): List<SetupRow> {
        val draft = selection!!
        val all = entriesInOrder()
        val chosen = draft.selected.size
        val whole = chosen == all.size
        return listOf(SetupRow("all", "All apps", "All apps. " + resources.getQuantityString(R.plurals.setup_apps_selected, all.size, chosen, all.size) +
            if (whole) ". Press OK to clear all." else ". Press OK to select all.", "$chosen of ${all.size}", ticked = whole) {
            choose(if (whole) draft.clear() else draft.selectAll())
        }) + all.mapIndexed { i, app ->
            val on = app.key in draft.selected
            val held = app.key == moving
            val movable = canMove(app.key)
            SetupRow(app.key, app.label, if (held) "${app.label}. Position ${i + 1} of ${all.size}. Moving. Press OK to place, or Back to cancel."
                else "${app.label}. ${if (on) "Selected. Press OK to remove." else "Not selected. Press OK to add."}${if (movable) " Hold OK to move." else ""}",
                if (held) "OK to place" else "", ticked = on, done = if (held) false else null,
                hold = if (movable) { { pickUp(app.key) } } else null) { choose(selection!!.toggle(app.key)) }
        }
    }

    private fun choose(next: SetupApps) {
        selection = next
        prefs.saveSetupApps(next)
        refresh()
    }

    private fun pickUp(key: String) {
        if (transitioning || moving != null) return
        moving = key
        beforeMove = selection
        canPlace = false
        list?.lifted = key
        refresh()
    }

    private fun shift(delta: Int) {
        selection = selection?.move(moving ?: return, delta)
        refresh()
    }

    private fun drop(keep: Boolean) {
        moving = null
        list?.lifted = null
        choose((if (keep) selection else beforeMove) ?: return)
        beforeMove = null
    }

    // ------------------------------------------------------------------ 2. style and features

    private fun styleRows(): List<SetupRow> {
        fun card(key: String, name: String, preset: SetupChoices, colors: IntArray, detail: String) =
            SetupRow(key, name, "$name. $detail ${if (choices == preset) "Selected. " else ""}Press OK to select.", swatch = colors,
                chosen = choices == preset, large = true) { choices = preset; prefs.saveSetupDraft(preset); goOn() }
        return listOfNotNull(
            if (choices.presetName == "Custom") SetupRow("keep", "Keep my settings", "Keep my settings. Press OK to go on without a change.",
                swatch = Palette.theme(choices.wallpaper).let { intArrayOf(it.a, it.b, it.c) }, chosen = true, large = true) { goOn() } else null,
            card("recommended", "Recommended", SetupChoices.RECOMMENDED, AURORA, "Colours from your apps and smooth animations. " +
                "Music controls, idle artwork and artist photos. Live Activities and weather for your city."),
            card("minimal", "Minimal", SetupChoices.MINIMAL, intArrayOf(0xFF6B7183.toInt(), 0xFF2A2E39.toInt()), "Just your apps. A plain background and reduced motion."),
            SetupRow("customize", "Customise", "Customise. Press OK to choose each feature.", glyph = "sliders", large = true) { go(FEATURES) },
        )
    }

    private fun featureRows(): List<SetupRow> {
        fun value(key: String, glyph: String?, name: String, value: String, detail: String, next: (Int) -> SetupChoices) =
            SetupRow(key, name, "$name. $value. $detail Press OK to change.", value, glyph, steps = true, child = glyph == null) { update(next(it)) }
        fun switch(key: String, glyph: String?, name: String, on: Boolean, detail: String, set: (Boolean) -> SetupChoices) =
            SetupRow(key, name, "$name. ${if (on) "On" else "Off"}. $detail Press OK to change.", glyph = glyph, on = on, steps = true, child = glyph == null) {
                val next = if (it == 0) !on else it > 0
                if (next != on) update(set(next))
            }
        val c = choices
        return listOfNotNull(
            value("wallpaper", "image", "Background", if (c.wallpaper == "dynamic") "App colours" else c.wallpaper.replaceFirstChar { it.uppercase() },
                "Follow the colours of the app you're on, or pick a fixed background.") {
                c.copy(wallpaper = BACKGROUNDS[Math.floorMod(BACKGROUNDS.indexOf(c.wallpaper) + if (it < 0) -1 else 1, BACKGROUNDS.size)])
            },
            value("motion", "motion", "Motion", if (c.motion) "Full" else "Reduced", "Full animations, or shorter and simpler ones.") { c.copy(motion = !c.motion) },
            switch("watching", "play", "Live Activities", c.watching, "What you're watching, from apps that share it. Needs TV listings access.") { c.copy(watching = it) },
            switch("music", "music", "Music controls", c.music, "Play, pause and skip from Home. Needs notification access.") { c.copy(music = it) },
            if (c.music) switch("idle", null, "Music idle display", c.musicIdle, "Shows dimmed album art after a minute without input while music plays.") { c.copy(musicIdle = it) } else null,
            if (c.music) switch("photos", null, "Artist photos", c.artistPhotos, "Shows artist photos while music plays. Artist names are sent to TheAudioDB.") { c.copy(artistPhotos = it) } else null,
            switch("weather", "partly", "Weather", c.weather, "Shows the forecast for a city you choose. The city is sent to Open-Meteo.") { c.copy(weather = it) },
            if (c.weather) value("units", null, "Temperature", if (c.fahrenheit) "Fahrenheit" else "Celsius", "Celsius or Fahrenheit.") { c.copy(fahrenheit = !c.fahrenheit) } else null,
            value("names", "label", "App names", if (c.names) "Always" else "When highlighted", "When names appear under your apps.") { c.copy(names = !c.names) },
            value("clock", "clock", "Clock", if (c.clock24) "24-hour" else "12-hour", "12-hour or 24-hour time.") { c.copy(clock24 = !c.clock24) },
            value("font", "type", "Font", Fonts.name(c.typeface), "The typeface used throughout Telum.") { c.copy(typeface = if (c.typeface == "manrope") "inter" else "manrope") },
        )
    }

    // ------------------------------------------------------------------ 3. final touches

    private fun connectionRows(): List<SetupRow> {
        val rows = mutableListOf<SetupRow>()
        if (choices.music) {
            val ready = host.musicReady()
            val value = if (ready) "Connected" else "Open Settings"
            rows += SetupRow("connectMusic", "Music controls", "Music controls. $value. ${if (ready) "" else "Turn on notification access in Settings. "}" +
                "Telum doesn't read or keep your notifications. Press OK to change.", value, "music", done = ready) { host.connectMusic() }
        }
        if (choices.watching) {
            val ready = host.watchingReady()
            val found = foundShelves()
            val value = if (!ready) "Allow access" else if (found == null) "Checking…" else "Connected"
            rows += SetupRow("connectWatching", "Live Activities", "Live Activities. $value. Allow TV listings access to see what you're watching on Home. " +
                "What appears depends on each app. Press OK to change.", value, "play", done = ready) { host.connectWatching() }
            if (found != null) {
                for (app in topRow()) {
                    found[app.pkg]?.takeIf { it.isNotEmpty() }?.let { rows += activityRow(app, it) }
                    if (app.pkg == PLEX_APP) rows += plexRow()
                }
            }
        }
        if (choices.weather) {
            val value = city().ifBlank { "Choose city" }
            rows += SetupRow("city", "Weather city", "Weather city. $value. Your search is sent to Open-Meteo. Telum doesn't use your device's location. Press OK to change.",
                value, "partly", done = city().isNotBlank()) { host.chooseCity() }
        }
        return rows
    }

    private fun city() = prefs.setupLocation.place.substringBefore(',')

    /** The rows each app shares, or null while they are first read; then the page refreshes. */
    private fun foundShelves(): Map<String, List<Shelf>>? {
        if (!host.watchingReady()) return null
        if (shelves == null && !previewing) {
            previewing = true
            host.previewActivities { result ->
                previewing = false
                shelves = result
                refreshConnections()
            }
        }
        // Setup resumed after a restart reads the rows and the app list at the same time.
        return shelves.takeIf { inventoryLoaded }
    }

    /** Home shows Live Activities for the apps in its top row, so only these have a choice. */
    private fun sharingApps(found: Map<String, List<Shelf>>) = topRow().filter { !found[it.pkg].isNullOrEmpty() }

    private fun topRow() = chosenApps().take(HOME_COLUMNS).distinctBy { it.pkg }

    /** The Plex app shares only recommendations. What you're watching comes from the account. */
    private fun plexRow(): SetupRow {
        val linked = host.plexLinked()
        return SetupRow("plex", "Plex account", if (linked) "Plex account. Linked. Home shows what you're watching on Plex."
            else "Plex account. Link. Press OK to link your Plex account and see what you're watching.",
            if (linked) "Linked" else "Link", child = true, done = linked) { host.linkPlex() }
    }

    private fun rowChoice(pkg: String, shared: List<Shelf>) = prefs.setupRowChoice(pkg) ?: if (shared.any { it.progress }) "auto" else "off"

    /** What one app shows in Live Activities, chosen here so Home isn't empty at first. */
    private fun activityRow(app: AppEntry, shared: List<Shelf>): SetupRow {
        val auto = shared.any { it.progress }
        val options = (if (auto) listOf("auto") else emptyList()) + "off" + shared.map { it.name }.distinct()
        val now = rowChoice(app.pkg, shared)
        val value = when (now) { "auto" -> "Automatic"; "off" -> "Off"; else -> now }
        return SetupRow("row:${app.pkg}", app.label, "${app.label}. $value. Choose what ${app.label} shows on Home." +
            (if (auto) " Automatic shows what you're watching." else "") + " Press OK to change.", value, child = true, steps = true) { delta ->
            val next = options[Math.floorMod(options.indexOf(now).coerceAtLeast(0) + if (delta < 0) -1 else 1, options.size)]
            prefs.setSetupRowChoice(app.pkg, if (next == "auto" || (next == "off" && !auto)) null else next)
            refresh()
        }
    }

    private fun connectionScene(home: SetupScene, key: String?): SetupScene {
        fun level(on: Boolean, ready: Boolean) = if (!on) 0f else if (ready) 1f else SetupScene.WAITING
        val found = if (choices.watching) foundShelves() else null
        val scene = home.copy(music = level(choices.music, host.musicReady()), watching = level(choices.watching, found != null),
            weather = level(choices.weather, city().isNotBlank()))
        return when (key) {
            "connectMusic" -> scene
            "city" -> scene.copy(shot = SetupShot.FORECAST, watching = 0f)
            else -> {
                val sharing = sharingApps(found ?: return scene)
                // What is really there to continue, once it is known; the sample without any.
                val app = sharing.firstOrNull { key == "row:${it.pkg}" || key == "plex" && it.pkg == PLEX_APP } ?: sharing.firstOrNull { shelfOf(it, found) != null } ?: return scene
                val shelf = shelfOf(app, found)
                scene.copy(focus = app.key, shelf = shelf, watching = if (shelf == null) 0f else 1f)
            }
        }
    }

    /** Reads each app's rows again, once a Plex account is linked. */
    fun activitiesChanged() = host.previewActivities { result ->
        shelves = result
        refreshConnections()
    }

    /** The row of [app] that Home would show, as Content.shelfFor picks it. */
    private fun shelfOf(app: AppEntry, found: Map<String, List<Shelf>>): Shelf? {
        val shared = found[app.pkg].orEmpty()
        val shelf = when (val now = rowChoice(app.pkg, shared)) {
            "auto" -> shared.firstOrNull { it.progress }
            "off" -> null
            else -> shared.firstOrNull { it.name == now }
        }
        return shelf?.takeIf { it.items.isNotEmpty() }
    }
}
