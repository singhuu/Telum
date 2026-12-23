package dev.telum.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Native focusable controls keep setup usable with a remote, touch and accessibility services. */
@SuppressLint("ViewConstructor") // Created by MainActivity with its settings and callbacks, never from XML.
class OnboardingView(
    context: Context,
    private val prefs: Prefs,
    private val host: Host,
    showIntro: Boolean = true,
) : LinearLayout(context) {
    interface Host {
        fun musicReady(): Boolean
        fun watchingReady(): Boolean
        fun connectMusic()
        fun connectWatching()
        fun chooseCity()
        fun retryApps()
        fun previewActivities(result: (Map<String, List<Shelf>>) -> Unit)
        fun finish(choices: SetupChoices, selection: SetupApps)
        fun exit()
    }

    private companion object {
        /** When the title's button appears. The title's own sequence runs a second longer. */
        const val TITLE_ACTION_MS = 4000L
        val BACKGROUNDS = listOf("dynamic", "aurora", "ocean", "sunset", "forest", "graphite")
    }

    private val ink = Color.rgb(244, 246, 252)
    private val muted = Color.rgb(168, 181, 201)
    private val accent = Color.rgb(164, 228, 211)
    private var choices = prefs.setupDraft()
    private var step = prefs.setupStep
    private val replay = prefs.onboardingComplete
    private var scroller: ScrollView? = null
    private val controls = mutableMapOf<String, View>()
    /** Rows of the settings lists, in order. They route Up and Down themselves. */
    private val options = mutableListOf<View>()
    private var entries = emptyList<AppEntry>()
    private var inventoryLoaded = false
    private var inventoryChanged = false
    /** Final touches changed during a fade; it renders again when the fade ends. */
    private var connectionsChanged = false
    private var picker: SetupAppsView? = null
    private var selection = prefs.setupApps()
    private var transitioning = false
    private var titling = false
    private var opening = false
    private var titleAction: View? = null
    private var connectionsFrom = 1
    private var shelves: Map<String, List<Shelf>>? = null
    private var previewing = false
    // Declared before init, which posts it for the opening title.
    private val revealAction = Runnable {
        val action = titleAction ?: return@Runnable
        action.isFocusable = true
        action.requestFocus()
        action.animate().alpha(1f).translationY(0f).setDuration(if (choices.motion) 600L else 150L).start()
    }

    init {
        orientation = VERTICAL
        setPadding(dp(40), dp(32), dp(40), dp(24))
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(19, 36, 48), Color.rgb(12, 17, 28), Color.rgb(33, 25, 44)))
        if (showIntro) {
            alpha = 0f
            title(opening = true)
            post { animate().alpha(1f).setDuration(if (choices.motion) 900L else 300L).start() }
        } else render()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun label(value: String, size: Float, color: Int = ink, weight: Int = 500) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Fonts.face(context.assets, choices.typeface, weight)
        includeFontPadding = false
    }

    private fun panel(color: Int, stroke: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(14).toFloat()
        setStroke(dp(2), stroke)
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun row() = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun space(parent: LinearLayout, height: Int) = parent.addView(View(context), LayoutParams(1, dp(height)))

    private fun interactive(view: View, key: String, selected: Boolean = false, action: () -> Unit) {
        controls[key] = view
        view.id = View.generateViewId()
        view.isFocusable = true
        view.isClickable = true
        view.setOnClickListener { if (!transitioning && (!titling || key == "title")) action() }
        val stroke = dp(2)
        val bg = panel(Color.rgb(25, 33, 46), if (selected) accent else Color.rgb(52, 62, 78))
        view.background = bg
        view.setOnFocusChangeListener { _, focused ->
            bg.setColor(if (focused) Color.rgb(42, 62, 73) else Color.rgb(25, 33, 46))
            bg.setStroke(stroke, if (focused) ink else if (selected) accent else Color.rgb(52, 62, 78))
        }
    }

    /** One line, as wide as its words. */
    private fun button(title: String, key: String, action: () -> Unit) = label(title, 14f, ink, 700).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        minWidth = dp(120)
        setPadding(dp(24), 0, dp(24), 0)
        interactive(this, key, action = action)
    }

    private fun fadeTo(out: Long = 220L, back: Long = 320L, after: () -> Unit) {
        if (transitioning) return
        transitioning = true
        animate().cancel()
        animate().alpha(0f).setDuration(if (choices.motion) out else 70L).withEndAction {
            after()
            if (!isAttachedToWindow) return@withEndAction
            animate().alpha(1f).setDuration(if (choices.motion) back else 80L)
                .withEndAction {
                    transitioning = false
                    if (titling) return@withEndAction
                    if (step == 0 && inventoryChanged) render()
                    else if (step == 3 && connectionsChanged) render(focusedKey())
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
        gravity = Gravity.CENTER
        val headline = when {
            opening && replay -> "Welcome back."
            opening -> "Welcome to your new Home."
            replay -> "All set."
            else -> "Make yourself at home."
        }
        val view = SetupTitleView(context, headline, choices.typeface, choices.motion)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, dp(240)))
        val action = button(if (opening) "Next" else "Enter Telum", "title") { if (opening) leaveTitle() else enter() }
        action.alpha = 0f
        action.translationY = dp(14).toFloat()
        action.isFocusable = false
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(12) })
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

    private fun go(page: Int) {
        if (page == 3) connectionsFrom = step
        fadeTo {
            step = page
            prefs.setupStep = page
            render()
        }
    }

    /** Final touches has nothing to connect with every feature off. Setup then ends, and resumes, on this page. */
    private fun goOn() = if (choices.music || choices.watching || choices.weather) go(3) else finish()

    private fun finish() {
        val draft = selection ?: return
        if (draft.selected.isEmpty()) { go(0); return }
        fadeTo(out = 600L, back = 400L) { title(opening = false) }
    }

    private fun exit() = fadeTo(out = 400L) { host.exit() }

    override fun onDetachedFromWindow() {
        removeCallbacks(revealAction)
        animate().cancel()
        super.onDetachedFromWindow()
    }

    fun appsChanged(available: List<AppEntry>) {
        entries = available
        inventoryLoaded = true
        inventoryChanged = true
        val keys = entries.map { it.key }
        val visible = keys.filter { it !in prefs.hidden }.toSet()
        selection = (selection ?: SetupApps(keys, visible)).reconcile(keys, visible)
        prefs.saveSetupApps(selection!!)
        if (step == 3) refreshConnections()
        else if (!titling && !transitioning && step == 0) render()
    }

    fun artChanged(available: List<AppEntry>) {
        entries = available
        if (!inventoryChanged) picker?.updateEntries(available)
    }

    fun back(): Boolean {
        if (transitioning) return true
        if (titling) {
            // With no button to focus yet, Back arrives from the activity, past dispatchKeyEvent.
            if (opening) { if (replay) exit() } else if (titleAction?.isFocusable == true) leaveTitle()
            return true
        }
        if (step == 0 && picker?.handleBack() == true) return true
        if (step > 0) go(if (step == 3) connectionsFrom else step - 1)
        else if (replay) exit()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (transitioning) return true
        if (titling && titleAction?.isFocusable != true) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) back()
            return true
        }
        val index = options.indexOfFirst { it.isFocused }
        if (index >= 0 && event.keyCode in ARROWS) {
            if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> options.getOrNull(index - 1)?.requestFocus()
                KeyEvent.KEYCODE_DPAD_DOWN -> (options.getOrNull(index + 1) ?: controls["next"])?.requestFocus()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (transitioning || (titling && titleAction?.isFocusable != true)) true else super.dispatchTouchEvent(event)

    /**
     * After a permission screen, the city dialog or a background read. With TV listings access
     * already granted (a rerun), the read for Live Activities can take only tens of milliseconds,
     * so it can finish before this page is attached or while it is still fading in. Neither may
     * drop the result: a page not yet attached renders anyway, and a fading one renders when the
     * fade ends.
     */
    fun refreshConnections() {
        if (step != 3 || titling) return
        if (transitioning) connectionsChanged = true else render(focusedKey())
    }

    private fun focusedKey() = controls.entries.firstOrNull { it.value.hasFocus() }?.key

    private fun update(next: SetupChoices, focus: String) {
        choices = next
        prefs.saveSetupDraft(choices)
        render(focus)
    }

    // ------------------------------------------------------------------ pages

    private fun clearPage() {
        removeAllViews()
        controls.clear()
        options.clear()
        scroller = null
        picker = null
    }

    private fun render(focus: String? = null) {
        inventoryChanged = false
        connectionsChanged = false
        val scrollY = if (focus != null) scroller?.scrollY ?: 0 else 0
        clearPage()
        gravity = Gravity.TOP
        val header = row()
        header.addView(label(listOf("Choose your apps", "Choose a style", "Features", "Final touches")[step], 32f, ink, 700),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(dots(if (step < 2) step + 1 else step))
        addView(header)
        space(this, 24)
        val body = row()
        body.gravity = Gravity.TOP
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        when (step) {
            0 -> appSelection(body)
            1 -> presets(body)
            2 -> customize(body)
            3 -> connections(body)
        }
        // The app page carries its own footer.
        if (step > 0) footer()
        val target = focus?.let { controls[it] } ?: when (step) {
            0 -> null
            1 -> controls["next"] ?: chosenCard()
            else -> options.firstOrNull() ?: controls["next"]
        }
        if (step == 0) picker?.focusFirstApp() ?: controls["retry"]?.requestFocus() else target?.requestFocus()
        // Restore the list's place, then keep the focused row on screen: a new font can change
        // every row's height.
        scroller?.post {
            scroller?.scrollTo(0, scrollY)
            val row = options.firstOrNull { it.isFocused } ?: return@post
            row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
        }
    }

    /** The place in setup. Features belong to the style, so the two pages share a dot. */
    private fun dots(place: Int) = row().apply {
        contentDescription = "Step $place of 3"
        for (i in 1..3) {
            val dot = GradientDrawable().apply {
                setColor(if (i == place) accent else Color.rgb(74, 86, 105))
                cornerRadius = dp(4).toFloat()
            }
            addView(View(context).apply { background = dot },
                LayoutParams(dp(if (i == place) 24 else 8), dp(8)).apply { marginStart = dp(8) })
        }
    }

    private fun chosenCard() = controls.getValue(if (choices == SetupChoices.LIGHT) "light" else "recommended")

    private fun footer() {
        space(this, 14)
        val footer = row()
        if (replay) footer.addView(button("Exit setup", "exit") { exit() }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
        footer.addView(View(context), LayoutParams(0, 1, 1f))
        if (step == 1) footer.addView(button("Customise", "customize") { go(2) }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
        val next = when (step) {
            // OK on a card goes on. Settings that match neither card need their own way.
            1 -> if (choices.presetName == "Custom") "Keep my settings" else null
            2 -> "Continue"
            else -> if (replay) "Save and Enter" else "Finish"
        }
        if (next != null) footer.addView(button(next, "next") { if (step == 3) finish() else goOn() },
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(12) })
        addView(footer)
        val up = if (step == 1) chosenCard() else options.lastOrNull()
        val buttons = listOfNotNull(controls["exit"], controls["customize"], controls["next"])
        buttons.forEachIndexed { index, button ->
            button.nextFocusLeftId = (buttons.getOrNull(index - 1) ?: button).id
            button.nextFocusRightId = (buttons.getOrNull(index + 1) ?: button).id
            button.nextFocusUpId = up?.id ?: button.id
            button.nextFocusDownId = button.id
        }
        if (step == 1) for (card in listOf("recommended", "light")) controls.getValue(card).nextFocusDownId = buttons.last().id
    }

    private fun appSelection(body: LinearLayout) {
        if (!inventoryLoaded || entries.isEmpty()) {
            val status = column()
            status.addView(label(if (inventoryLoaded) "No apps found." else "Loading apps…", 20f, muted),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            space(status, 18)
            status.addView(button("Try again", "retry") { host.retryApps() }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
            body.addView(status)
            return
        }
        picker = SetupAppsView(context, selection!!, entries, choices.typeface, { draft ->
            selection = draft
            prefs.saveSetupApps(draft)
        }, { go(1) }, if (replay) ({ exit() }) else null)
        body.addView(picker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun presets(body: LinearLayout) {
        fun card(name: String, key: String, preset: SetupChoices, detail: String) {
            val selected = choices == preset
            val card = column().apply { setPadding(dp(20), dp(18), dp(20), dp(20)) }
            card.addView(label(name, 24f, ink, 700).apply {
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(10)
                if (selected) setCompoundDrawablesRelative(null, null, tick(), null)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)))
            space(card, 12)
            card.addView(HomePreview(context, preset))
            interactive(card, key, selected) { choices = preset; prefs.saveSetupDraft(preset); goOn() }
            card.contentDescription = "$name. $detail ${if (selected) "Selected" else "Press OK to select"}"
            body.addView(card, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (key == "recommended") marginEnd = dp(16)
            })
        }
        card("Recommended", "recommended", SetupChoices.RECOMMENDED, "Colours from your apps and smooth animations. " +
            "Music controls, idle artwork and artist photos. Live Activities and weather for your city.")
        card("Light", "light", SetupChoices.LIGHT, "Just your apps. A plain background and reduced motion.")
        val recommended = controls.getValue("recommended")
        val light = controls.getValue("light")
        recommended.nextFocusRightId = light.id
        light.nextFocusLeftId = recommended.id
    }

    private fun tick() = context.getDrawable(R.drawable.symbol_check_circle)!!.mutate().apply {
        setTint(accent)
        setBounds(0, 0, dp(26), dp(26))
    }

    /** Lines up with the list in [SetupAppsView]. A [notice] stays in view under a list that scrolls. */
    private fun list(body: LinearLayout, notice: String? = null): LinearLayout {
        val items = column()
        scroller = ScrollView(context).apply {
            isFillViewport = false
            isFocusable = false
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(32))
            addView(items)
        }
        val page = column()
        page.addView(scroller, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
        if (notice != null) page.addView(label(notice, 13f, muted).apply { setPadding(dp(16), dp(8), 0, 0) })
        body.addView(page, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(276) })
        return items
    }

    private fun option(parent: LinearLayout, key: String, title: String, value: String, detail: String,
                       indent: Boolean = false, action: () -> Unit): (String) -> Unit {
        val item = row().apply { setPadding(dp(if (indent) 36 else 16), 0, dp(16), 0) }
        item.addView(label(title, if (indent) 15f else 16f, if (indent) muted else ink, if (indent) 600 else 700).apply {
            maxLines = 1
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val valueView = label(value, 14f, accent, 700).apply { maxLines = 1; setPadding(dp(12), 0, 0, 0) }
        item.addView(valueView)
        interactive(item, key, action = action)
        val setValue: (String) -> Unit = { shown ->
            valueView.text = shown
            item.contentDescription = "$title. $shown. $detail Press OK to change."
        }
        setValue(value)
        options += item
        parent.addView(item, LayoutParams(LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(6) })
        return setValue
    }

    private fun customize(body: LinearLayout) {
        val items = list(body)
        fun toggle(key: String, title: String, on: Boolean, detail: String, indent: Boolean = false, next: () -> SetupChoices) =
            option(items, key, title, if (on) "On" else "Off", detail, indent) { update(next(), key) }
        option(items, "wallpaper", "Background", backgroundName(choices.wallpaper),
            "Follow the colours of the app you're on, or pick a fixed background.") {
            update(choices.copy(wallpaper = BACKGROUNDS[(BACKGROUNDS.indexOf(choices.wallpaper) + 1) % BACKGROUNDS.size]), "wallpaper")
        }
        option(items, "motion", "Motion", if (choices.motion) "Full" else "Reduced",
            "Full animations, or shorter and simpler ones.") { update(choices.copy(motion = !choices.motion), "motion") }
        toggle("watching", "Live Activities", choices.watching,
            "What you're watching, from apps that share it. Needs TV listings access.") { choices.copy(watching = !choices.watching) }
        toggle("music", "Music controls", choices.music,
            "Play, pause and skip from Home. Needs notification access.") { choices.copy(music = !choices.music) }
        if (choices.music) {
            toggle("idle", "Music idle display", choices.musicIdle,
                "Shows dimmed album art after a minute without input while music plays.", indent = true) {
                choices.copy(musicIdle = !choices.musicIdle)
            }
            toggle("photos", "Artist photos", choices.artistPhotos,
                "Shows artist photos while music plays. Artist names are sent to TheAudioDB.", indent = true) {
                choices.copy(artistPhotos = !choices.artistPhotos)
            }
        }
        toggle("weather", "Weather", choices.weather,
            "Shows the forecast for a city you choose. The city is sent to Open-Meteo.") { choices.copy(weather = !choices.weather) }
        if (choices.weather) option(items, "units", "Temperature", if (choices.fahrenheit) "Fahrenheit" else "Celsius",
            "Celsius or Fahrenheit.", indent = true) { update(choices.copy(fahrenheit = !choices.fahrenheit), "units") }
        option(items, "names", "App names", if (choices.names) "Always" else "When highlighted",
            "When names appear under your apps.") { update(choices.copy(names = !choices.names), "names") }
        option(items, "clock", "Clock", if (choices.clock24) "24-hour" else "12-hour",
            "12-hour or 24-hour time.") { update(choices.copy(clock24 = !choices.clock24), "clock") }
        option(items, "font", "Font", Fonts.name(choices.typeface),
            "The typeface used throughout Telum.") { update(choices.copy(typeface = if (choices.typeface == "manrope") "inter" else "manrope"), "font") }
    }

    private fun backgroundName(id: String) = if (id == "dynamic") "App colours" else id.replaceFirstChar { it.uppercase() }

    private fun connections(body: LinearLayout) {
        val items = list(body, if (choices.music && choices.artistPhotos) "Artist names are sent to TheAudioDB." else null)
        if (choices.music) {
            val ready = host.musicReady()
            option(items, "connectMusic", "Music controls", if (ready) "Connected" else "Open Settings",
                (if (ready) "" else "Turn on notification access in Settings. ") + "Telum doesn't read or keep your notifications.") {
                host.connectMusic()
            }
        }
        if (choices.watching) {
            val ready = host.watchingReady()
            // Setup resumed after a restart reads the rows and the app list at the same time.
            val found = if (ready) readShelves().takeIf { inventoryLoaded } else null
            option(items, "connectWatching", "Live Activities",
                if (!ready) "Allow access" else if (found == null) "Checking…" else "Connected",
                "Allow TV listings access to see what you're watching on Home. What appears depends on each app.") { host.connectWatching() }
            if (found != null) activities(items, found)
        }
        if (choices.weather) option(items, "city", "Weather city",
            prefs.setupLocation.place.substringBefore(',').ifBlank { "Choose city" },
            "Your search is sent to Open-Meteo. Telum doesn't use your device's location.") { host.chooseCity() }
    }

    /** The rows each app shares, or null while they are first read; then the page renders again. */
    private fun readShelves(): Map<String, List<Shelf>>? {
        if (shelves == null && !previewing) {
            previewing = true
            host.previewActivities { result ->
                previewing = false
                shelves = result
                refreshConnections()
            }
        }
        return shelves
    }

    /** What each chosen app shows in Live Activities, chosen here so Home isn't empty at first. */
    private fun activities(items: LinearLayout, found: Map<String, List<Shelf>>) {
        val chosen = selection?.let { s -> s.order.filter { it in s.selected } }.orEmpty()
        val apps = chosen.mapNotNull { key -> entries.firstOrNull { it.key == key } }
            .distinctBy { it.pkg }.filter { !found[it.pkg].isNullOrEmpty() }
        for (app in apps) {
            val rows = found.getValue(app.pkg)
            val auto = rows.any { it.progress }
            val choicesForApp = (if (auto) listOf("auto") else emptyList()) + "off" + rows.map { it.name }.distinct()
            fun current() = prefs.setupRowChoice(app.pkg) ?: if (auto) "auto" else "off"
            fun labelFor(choice: String) = when (choice) { "auto" -> "Automatic"; "off" -> "Off"; else -> choice }
            var updateValue: ((String) -> Unit)? = null
            updateValue = option(items, "row:${app.pkg}", app.label, labelFor(current()),
                "Choose what ${app.label} shows on Home." + if (auto) " Automatic shows what you're watching." else "",
                indent = true) {
                val next = choicesForApp[(choicesForApp.indexOf(current()).coerceAtLeast(0) + 1) % choicesForApp.size]
                prefs.setSetupRowChoice(app.pkg, if (next == "auto" || (next == "off" && !auto)) null else next)
                updateValue?.invoke(labelFor(current()))
            }
        }
    }

    /**
     * A small Home with what [choices] puts on it, in Home's own 960 x 540 units. A local
     * drawing: setup never fetches artwork, weather or media for it.
     */
    private class HomePreview(context: Context, private val choices: SetupChoices) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Fonts.face(context.assets, choices.typeface, 600)
            textSize = 27f
            textAlign = Paint.Align.RIGHT
        }
        private val tiles = intArrayOf(0xff5f97a6.toInt(), 0xff8f78ad.toInt(), 0xff5f9c86.toInt(), 0xffbb8a62.toInt(), 0xff6a8dc0.toInt(),
            0xffb06a78.toInt(), 0xff7d8fa3.toInt(), 0xff6c74b8.toInt(), 0xff93a066.toInt(), 0xff4f8fae.toInt())
        private val backdrop = Palette.theme(choices.wallpaper).let { mood ->
            val colors = if (choices.wallpaper == "dynamic") intArrayOf(0xff24616b.toInt(), 0xff2b3a63.toInt(), 0xff5a2f6b.toInt())
                else intArrayOf(mood.b, mood.base)
            LinearGradient(0f, 0f, 960f, 540f, colors, null, Shader.TileMode.CLAMP)
        }
        private val hills = Path().apply {
            moveTo(676f, 214f)
            cubicTo(730f, 160f, 770f, 190f, 806f, 222f)
            cubicTo(840f, 196f, 880f, 186f, 912f, 204f)
            lineTo(912f, 249f)
            quadTo(912f, 259f, 902f, 259f)
            lineTo(686f, 259f)
            quadTo(676f, 259f, 676f, 249f)
            close()
        }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, w * 9 / 16)
        }

        private fun bar(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, radius: Float = h / 2f) {
            paint.color = color
            canvas.drawRoundRect(x, y, x + w, y + h, radius, radius, paint)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.scale(width / 960f, height / 540f)
            paint.shader = backdrop
            canvas.drawRoundRect(0f, 0f, 960f, 540f, 24f, 24f, paint)
            paint.shader = null

            var right = 912f
            fun topText(text: String) {
                paint.color = Color.WHITE
                canvas.drawText(text, right, 56f, paint)
                right -= paint.measureText(text)
            }
            topText(if (choices.clock24) "20:30" else "8:30")
            if (choices.weather) {
                right -= 26f
                topText(if (choices.fahrenheit) "54°" else "12°")
                right -= 24f
                Glyphs.draw(canvas, "partly", right, 46f, 32f, Color.WHITE)
                right -= 16f
            }
            if (choices.music) {
                val left = right - 26f - 248f
                bar(canvas, left, 22f, 248f, 48f, withAlpha(Color.WHITE, .16f))
                bar(canvas, left + 6f, 28f, 36f, 36f, 0xffe0a36a.toInt())
                bar(canvas, left + 58f, 41f, 126f, 10f, withAlpha(Color.WHITE, .75f))
                Glyphs.draw(canvas, "media-pause", left + 216f, 46f, 24f, Color.WHITE)
            }

            if (choices.watching) {
                bar(canvas, 48f, 126f, 130f, 12f, withAlpha(Color.WHITE, .45f))
                bar(canvas, 48f, 156f, 330f, 34f, Color.WHITE, 10f)
                bar(canvas, 48f, 224f, 240f, 7f, withAlpha(Color.WHITE, .25f))
                bar(canvas, 48f, 224f, 100f, 7f, Color.WHITE)
                bar(canvas, 676f, 126f, 236f, 100f, 0xffe9a56b.toInt(), 10f)
                paint.color = 0xfffbe3b4.toInt()
                canvas.drawCircle(846f, 166f, 17f, paint)
                paint.color = 0xff3d5168.toInt()
                canvas.drawPath(hills, paint)
            }

            tiles.forEachIndexed { i, color ->
                bar(canvas, 48f + i % HOME_COLUMNS * 177f, 290f + i / HOME_COLUMNS * 128f, 156f, 88f, color, 11f)
            }
        }
    }
}
