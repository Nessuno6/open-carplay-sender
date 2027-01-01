package dev.carplaysender.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.media.session.MediaController
import android.os.RemoteException
import android.provider.Settings
import android.view.Surface
import dev.carplaysender.launcher.AppCatalog
import dev.carplaysender.launcher.CarLauncher
import dev.carplaysender.launcher.CarLauncherHost
import dev.carplaysender.launcher.CarLayout
import dev.carplaysender.launcher.CarPage
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.CarUiState
import dev.carplaysender.launcher.HomeActivity
import dev.carplaysender.launcher.CarMessage
import dev.carplaysender.launcher.MapBarActivity
import dev.carplaysender.launcher.MessageAlertActivity
import dev.carplaysender.launcher.messageAlert
import dev.carplaysender.launcher.MapTopActivity
import dev.carplaysender.launcher.TaskbarActivity
import dev.carplaysender.launcher.Place
import dev.carplaysender.launcher.SidebarActivity
import dev.carplaysender.launcher.SplitApps
import dev.carplaysender.launcher.SplitChoice
import dev.carplaysender.launcher.SplitHandleActivity
import dev.carplaysender.launcher.homeMapSplit
import dev.carplaysender.launcher.split
import dev.carplaysender.launcher.homeMapSplit
import dev.carplaysender.launcher.splitChoice
import dev.carplaysender.launcher.stacked
import dev.carplaysender.launcher.withNewest
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.DisplaySource
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.shizuku.CarWindow
import dev.carplaysender.shizuku.ICarDisplayService
import dev.carplaysender.shizuku.InjectionStats
import dev.carplaysender.shizuku.ShizukuDisplaySource
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The car screen with real apps: our launcher's sidebar and home page plus any app beside them,
 * on a Shizuku display. Sidebar and content are separate windows that never overlap, so touching
 * one does not bring it in front of the other.
 */
class AppsCarScreen(
    private val context: Context,
    service: ICarDisplayService,
    surface: Surface,
    private val log: (String) -> Unit,
    private val onAssistantStarted: suspend () -> Unit = {},
    onStats: (InjectionStats) -> Unit = {}
) : DisplaySource, CarLauncherHost {
    override val sourceId = "apps"

    private val display = ShizukuDisplaySource(service, surface, onStats)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> log("The launcher had a problem: ${e.message}") })
    private val mutex = Mutex()
    private lateinit var layout: CarLayout
    private var gap = 0
    private val placed = mutableSetOf<Int>()
    @Volatile private var fraction = 0.5f
    @Volatile private var embeddedMapApp: String? = null
    private val awayApps = AwayApps()
    /** The app that stayed when the other half of a split screen left for the phone; the home window fills the rest. */
    private var stayed: PlacedApp? = null
    private val _state = MutableStateFlow(CarUiState())
    override val state: StateFlow<CarUiState> = _state.asStateFlow()

    private val sidebar = ComponentName(context, SidebarActivity::class.java)
    private val home = ComponentName(context, HomeActivity::class.java)
    private val handle = ComponentName(context, SplitHandleActivity::class.java)
    private val mapTop = ComponentName(context, MapTopActivity::class.java)
    private val mapBar = ComponentName(context, MapBarActivity::class.java)
    private val taskbar = ComponentName(context, TaskbarActivity::class.java)
    private val messageAlert = ComponentName(context, MessageAlertActivity::class.java)
    /** Windows that take no keys, so the knob skips them. */
    private val keyless = setOf(handle, mapTop, taskbar)
    private val assistant = findAssistant()
    val assistantPackage: String? get() = assistant?.packageName

    override suspend fun start(config: DisplayConfig) {
        layout = CarLauncher.layout(config.widthPixels, config.heightPixels, config.densityDpi, CarPreferences.get(context).settings.value.taskbar)
        gap = (SplitHandleActivity.GAP.value * config.densityDpi / 160).roundToInt()
        _state.update { it.copy(stacked = layout.stacked, assistant = assistant?.packageName) }
        display.start(config)
        CarLauncher.host.value = this
        try {
            layout.taskbar?.let { if (!start(taskbar, it)) log("The taskbar did not open") }
            check(start(sidebar, layout.sidebar) && start(home, layout.content)) { "Android refused to start the launcher" }
        } catch (e: Exception) {
            stop()
            throw e
        }
        scope.launch {
            AppCatalog.refresh(context)
            mutex.withLock {
                attempt("embed live map") {
                    if (_state.value.page == CarPage.HOME && _state.value.split == null && _state.value.visibleApps.isEmpty()) {
                        embedHomeMap()
                    }
                }
            }
        }
        scope.launch { CarMessages.incoming.collect(::announce) }
        scope.launch {
            CarMessages.removed.collect { key ->
                // Read or dismissed on the phone. While it is being read here, let it finish.
                if (_state.value.message?.let { it.key == key && it.state == CarMessage.State.NEW } == true) dismissMessage()
            }
        }
        scope.launch {
            while (true) {
                mutex.withLock { attempt("read the car display") { refresh() } }
                delay(REFRESH_MS)
            }
        }
    }

    private suspend fun start(activity: ComponentName, bounds: Rect) = display.launch(activity.packageName, activity.className, bounds)

    private val CarWindow.activity get() = ComponentName.unflattenFromString(component)
    private val CarWindow.app get() = component.substringBefore('/')

    private suspend fun window(activity: ComponentName) = display.windows().firstOrNull { it.activity == activity }

    /** Windows of apps, topmost first. Those behind the home page are open, but nobody can see them. */
    private fun appWindows(all: List<CarWindow>) =
        all.takeWhile { it.activity != home }.filter { it.app != context.packageName && !isAssistantOverlay(it.app) }

    /** @param afterCommand the user just did something on the car, which a notice must not cover. */
    private suspend fun refresh(afterCommand: Boolean = false) {
        var all = display.windows()
        val left = awayApps.update(all.associate { it.taskId to it.app }, display::isOnPhone)
        _state.update { it.copy(onPhone = awayApps.packages) }
        if (left.isNotEmpty()) {
            log("Now on the phone: ${left.joinToString { it.packageName }}")
            for (app in left) display.fillPhone(app.taskId)
            if (!afterCommand || appWindows(all).isEmpty()) showOnPhone(left, all)
            all = display.windows()
        }
        checkStayed(all)
        if (_state.value.page == CarPage.ON_PHONE && awayApps.packages.isEmpty()) _state.update { it.copy(page = CarPage.HOME) }

        val embedded = embeddedMapApp
        if (embedded != null) {
            val mapWindow = all.firstOrNull { it.app == embedded }
            val intruding = all.takeWhile { it.activity != home && it.app != embedded }
                .filter { it.app != context.packageName && !isAssistantOverlay(it.app) }
            if (intruding.isNotEmpty() || mapWindow == null) {
                // Another app opened on top, or the map exited: leave embedded-home mode cleanly.
                embeddedMapApp = null
                _state.update { it.copy(homeMapEmbedded = false, homeMapFramed = false) }
                all.firstOrNull { it.activity == home }?.let { display.resize(it, layout.content) }
            } else {
                // Keep the map inside its card.
                val place = layout.homeMapSplit()?.let { if (_state.value.homeMapFramed) it.map else it.card }
                if (place != null && mapWindow.bounds != place) display.resize(mapWindow, place)
                awayApps.seen(listOf(PlacedApp(embedded, mapWindow.taskId, CarPlace.HomeMap)))
                val token = display.mediaSession()
                _state.update { old ->
                    old.copy(
                        visibleApps = emptyList(),
                        media = if (old.media?.sessionToken == token) old.media else token?.let { MediaController(context, it) }
                    )
                }
                return
            }
        }

        // Touching the notice puts it in front of the app beside it, which is still visible.
        val windows = appWindows(all).ifEmpty { all.filter { it.taskId == stayed?.taskId } }
        val apps = windows.map { it.app }.distinct()
        _state.value.split?.let { split ->
            val remaining = listOf(split.first, split.second).filter(apps::contains)
            // One half was closed, or an app opened another one on top of both.
            if (remaining.size < 2 || apps.first() !in remaining) {
                _state.update { it.copy(split = null) }
                windows.firstOrNull()?.let { display.resize(it, layout.content) }
            }
        }
        placeNewWindows(windows)
        awayApps.seen(onScreen(windows))
        val token = display.mediaSession()
        _state.update { old ->
            old.copy(
                visibleApps = old.split?.let { listOf(it.first, it.second) } ?: apps.take(1),
                media = if (old.media?.sessionToken == token) old.media else token?.let { MediaController(context, it) }
            )
        }
    }

    /** The apps in [windows] that can be seen, and where. */
    private fun onScreen(windows: List<CarWindow>): List<PlacedApp> {
        val split = _state.value.split
        if (split != null) {
            val place = CarPlace.Half(split, fraction)
            return listOf(split.first, split.second).mapNotNull { app -> windows.firstOrNull { it.app == app }?.let { PlacedApp(app, it.taskId, place) } }
        }
        val top = windows.firstOrNull() ?: return emptyList()
        return listOf(stayed?.takeIf { it.taskId == top.taskId } ?: PlacedApp(top.app, top.taskId, CarPlace.Full))
    }

    /** Says where apps went, in the place they left. The live map's card does that by itself. */
    private suspend fun showOnPhone(left: List<PlacedApp>, all: List<CarWindow>) {
        val gone = left.lastOrNull { it.place != CarPlace.HomeMap } ?: return
        val homeWindow = all.firstOrNull { it.activity == home } ?: return
        val place = gone.place
        val other = if (place is CarPlace.Half) all.firstOrNull { it.app == place.split.otherThan(gone.packageName) } else null
        _state.update { it.copy(page = CarPage.ON_PHONE, split = null) } // the split handle closes itself
        if (other != null && place is CarPlace.Half) {
            stayed = PlacedApp(other.app, other.taskId, place)
            val parts = layout.split(place.fraction, gap)
            val free = Rect(if (place.split.first == gone.packageName) parts.first else parts.second).apply { union(parts.handle) }
            display.raiseAndResize(homeWindow, free)
            display.focus(other)
        } else {
            stayed = null
            display.raiseAndResize(homeWindow, layout.content)
        }
    }

    /** Ends the notice beside an app once either of them is gone or something opened on top. */
    private suspend fun checkStayed(all: List<CarWindow>) {
        val app = stayed ?: return
        val window = all.firstOrNull { it.taskId == app.taskId }
        val covered = appWindows(all).any { it.taskId != app.taskId && all.indexOf(it) < (window?.let(all::indexOf) ?: 0) }
        val waiting = (app.place as? CarPlace.Half)?.split?.otherThan(app.packageName) in awayApps.packages
        if (window != null && waiting && !covered) return
        stayed = null
        all.firstOrNull { it.activity == home }?.let { display.resize(it, layout.content) }
        if (window != null) {
            display.resize(window, layout.content)
            if (!covered) display.focus(window)
        }
    }

    private fun preferredMapPackage(): String? {
        val settings = CarPreferences.get(context).settings.value
        return AppCatalog.current.value?.mapApp(settings)?.packageName
    }

    private suspend fun embedHomeMap(): Boolean {
        val hs = layout.homeMapSplit() ?: return false
        val mapPkg = preferredMapPackage() ?: return false
        if (mapPkg in awayApps.packages) return false // in use on the phone; only the Home key takes it back
        val mapActivity = context.packageManager.getLaunchIntentForPackage(mapPkg)?.component ?: return false
        if (!start(home, hs.widgets)) return false
        stayed = null
        // First, because the edges of the card close themselves while there is no live map.
        _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = true, homeMapFramed = true) }
        val framed = start(mapTop, hs.top) && start(mapBar, hs.bar)
        if (!framed) {
            log("The live map's card did not open")
            _state.update { it.copy(homeMapFramed = false) }
        }
        // Last, so that the knob starts in the map.
        if (start(mapActivity, if (framed) hs.map else hs.card)) {
            embeddedMapApp = mapPkg
            return true
        }
        embeddedMapApp = null
        _state.update { it.copy(homeMapEmbedded = false, homeMapFramed = false) }
        start(home, layout.content)
        return false
    }

    private suspend fun clearEmbeddedHomeMap() {
        if (embeddedMapApp == null && !_state.value.homeMapEmbedded && stayed == null) return
        stayed = null
        embeddedMapApp = null
        _state.update { it.copy(homeMapEmbedded = false, homeMapFramed = false) }
        window(home)?.let { if (it.bounds != layout.content) display.resize(it, layout.content) }
    }

    /** Apps open windows by themselves too, wherever Android puts them. Corrected once each, so that no app and we fight over it. */
    private suspend fun placeNewWindows(windows: List<CarWindow>) {
        val split = _state.value.split
        val parts = layout.split(fraction, gap)
        for (window in windows) {
            if (!placed.add(window.taskId)) continue
            val bounds = when (window.app) {
                split?.first -> parts.first
                split?.second -> parts.second
                else -> layout.content
            }
            if (window.bounds != bounds) display.resize(window, bounds)
        }
        placed.retainAll(display.windows().map { it.taskId }.toSet())
    }

    override fun open(packageName: String) = act("open $packageName") { openFull(packageName) }

    private suspend fun openFull(packageName: String) {
        clearEmbeddedHomeMap()
        if (openAt(packageName, layout.content)) _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false, homeMapFramed = false) }
    }

    override fun openBeside(packageName: String) = act("open $packageName beside") {
        clearEmbeddedHomeMap()
        val first = _state.value.recentApps.firstOrNull()
        when {
            first == null -> if (openAt(packageName, layout.content)) _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false, homeMapFramed = false) }
            first == packageName -> return@act
            else -> openSplit(SplitApps(first, packageName), 0.5f)
        }
    }

    private suspend fun openSplit(split: SplitApps, share: Float) {
        fraction = share
        val parts = layout.split(share, gap)
        if (openAt(split.second, parts.second) && openAt(split.first, parts.first)) {
            _state.update { it.copy(page = CarPage.HOME, split = split, splitFraction = share, homeMapEmbedded = false, homeMapFramed = false) }
            start(handle, parts.handle)
        }
    }

    override fun home() = act("go home") { if (!bringBack()) showHome() }

    /** Puts the apps that left for the phone back where they were. False if there are none. */
    private suspend fun bringBack(): Boolean {
        val steps = awayApps.takeBack(onCar = display.windows().map { it.app }.toSet())
        for (step in steps) {
            when (step) {
                is Return.HomeMap -> if (step.packageName == preferredMapPackage()) showHome() else openFull(step.packageName)
                is Return.Full -> openFull(step.packageName)
                is Return.Split -> {
                    clearEmbeddedHomeMap()
                    openSplit(step.split, step.fraction)
                }
            }
        }
        return steps.isNotEmpty()
    }

    private suspend fun showHome() {
        stayed = null
        if (!embedHomeMap()) {
            embeddedMapApp = null
            _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false, homeMapFramed = false) }
            start(home, layout.content)
        }
    }

    override fun endSplit() = act("end split screen") { keepOnly(_state.value.split?.first ?: return@act) }

    override fun swapSplit() = act("swap split screen") {
        val split = _state.value.split ?: return@act
        val swapped = SplitApps(split.second, split.first)
        val nextFraction = (1f - fraction).coerceIn(0.25f, 0.75f)
        fraction = nextFraction
        val parts = layout.split(nextFraction, gap)
        val windows = display.windows()
        windows.firstOrNull { it.app == swapped.first }?.let { display.resize(it, parts.first) }
        windows.firstOrNull { it.app == swapped.second }?.let { display.resize(it, parts.second) }
        windows.firstOrNull { it.activity == handle }?.let { display.resize(it, parts.handle) }
        _state.update { it.copy(split = swapped, splitFraction = nextFraction) }
        focusApp(swapped.first)
    }

    override fun dragSplit(active: Boolean) = act("move the split handle") {
        val split = _state.value.split ?: return@act
        window(handle)?.let { handleWindow ->
            if (active) {
                // Reorder above both split apps atomically so the drag preview and swap pill overlay them.
                display.raiseAndResize(handleWindow, layout.content)
            } else {
                display.resize(handleWindow, layout.split(fraction, gap).handle)
                focusApp(split.first)
            }
        }
    }

    override fun splitFractionAt(x: Float, y: Float): Float {
        val area = layout.content
        val span = (if (layout.stacked) area.height() else area.width()) - gap
        if (span <= 0) return 0.5f
        val position = if (layout.stacked) (y - area.top - gap / 2f) / span else (x - area.left - gap / 2f) / span
        return position.coerceIn(0f, 1f)
    }

    override fun resizeSplit(fraction: Float) = act("resize split screen") {
        val split = _state.value.split ?: return@act
        when (val choice = splitChoice(fraction)) {
            SplitChoice.OnlyFirst -> keepOnly(split.first)
            SplitChoice.OnlySecond -> keepOnly(split.second)
            is SplitChoice.Resize -> {
                this.fraction = choice.fraction
                val parts = layout.split(choice.fraction, gap)
                val windows = display.windows()
                windows.firstOrNull { it.app == split.first }?.let { display.resize(it, parts.first) }
                windows.firstOrNull { it.app == split.second }?.let { display.resize(it, parts.second) }
                windows.firstOrNull { it.activity == handle }?.let { display.resize(it, parts.handle) }
                _state.update { it.copy(splitFraction = choice.fraction) }
                focusApp(split.first) // the drag gave focus to the handle, which ignores keys
            }
        }
    }

    /** Ends split screen; without its state the handle closes itself. */
    private suspend fun keepOnly(packageName: String) {
        _state.update { it.copy(split = null) }
        display.windows().firstOrNull { it.app == packageName }?.let { display.resize(it, layout.content) }
        focusApp(packageName)
        remember(packageName)
    }

    private suspend fun focusApp(packageName: String) {
        display.windows().firstOrNull { it.app == packageName }?.let { display.focus(it) }
    }

    override fun talkToAssistant() = act("start the assistant") {
        onAssistantStarted()
        if (assistant != null && !display.startAssistant(assistant, layout.content)) log("The assistant did not open")
    }

    override fun back() = act("go back") {
        // The tap may have moved the focus to the taskbar, which ignores keys.
        val target = display.windows().firstOrNull { it.activity != sidebar && it.activity !in keyless } ?: return@act
        if (!display.focus(target)) return@act
        display.onHidEvent(HidInputEvent.Button(CarButton.BACK, true))
        display.onHidEvent(HidInputEvent.Button(CarButton.BACK, false))
    }

    override fun openLast() {
        val now = _state.value
        now.recentApps.firstOrNull { it !in now.visibleApps }?.let(::open)
    }

    private val reader = MessageReader(context)
    @Volatile private var message: IncomingMessage? = null
    private var messageJob: Job? = null

    /** Shows a new message. It replaces an older one, unless that is being read right now. */
    private fun announce(incoming: IncomingMessage) {
        val settings = CarPreferences.get(context).settings.value
        if (_state.value.message?.state == CarMessage.State.READING) return
        message = incoming
        _state.update {
            it.copy(
                message = CarMessage(
                    incoming.key, incoming.packageName, incoming.sender, incoming.group,
                    preview = incoming.texts.last().lineSequence().first().takeIf { settings.messagePreview },
                    replies = if (incoming.canReply) settings.replies else emptyList()
                )
            )
        }
        act("show a message") { start(messageAlert, layout.messageAlert()) }
        closeMessageAfter(ALERT_MS)
    }

    private fun setMessageState(state: CarMessage.State) = _state.update { it.copy(message = it.message?.copy(state = state)) }

    private fun closeMessageAfter(delayMs: Long) = messageTask {
        delay(delayMs)
        closeMessage()
    }

    /** Replaces whatever was going on with the message, such as the time until it closes. */
    @Synchronized
    private fun messageTask(block: suspend CoroutineScope.() -> Unit) {
        messageJob?.cancel()
        messageJob = scope.launch(block = block)
    }

    private fun closeMessage() {
        message = null
        _state.update { it.copy(message = null) } // the alert's window closes itself
    }

    override fun readMessage() {
        val current = message ?: return
        messageTask {
            setMessageState(CarMessage.State.READING)
            val who = listOfNotNull(current.sender, current.group).joinToString(", ")
            val said = reader.speak("$who. ${current.texts.joinToString(". ")}")
            setMessageState(if (said) CarMessage.State.READ else CarMessage.State.FAILED)
            delay(REPLY_MS)
            closeMessage()
        }
    }

    override fun replyToMessage(text: String) {
        val current = message ?: return
        messageTask {
            setMessageState(if (current.send(context, text)) CarMessage.State.SENT else CarMessage.State.FAILED)
            delay(RESULT_MS)
            closeMessage()
        }
    }

    override fun dismissMessage() = messageTask { closeMessage() }

    /** Shows what one of the car's own buttons asks for, such as the phone. */
    fun openForCar(url: String) {
        // What is playing may come from another app than the preferred one.
        val playing = _state.value.media?.packageName?.takeIf { url.startsWith("nowplaying", ignoreCase = true) }
        val app = playing ?: AppCatalog.current.value?.appFor(url, CarPreferences.get(context).settings.value)?.packageName
        if (app != null) open(app) else log("No app for the car's request '${url.substringBefore(':')}'")
    }

    /**
     * The phone's digital assistant, such as Gemini or Bixby, and its part that listens right away, as
     * a headset button would start it. Without such a part only the system can start it.
     */
    private fun findAssistant(): ComponentName? {
        val chosen = try {
            Settings.Secure.getString(context.contentResolver, "assistant")?.let(ComponentName::unflattenFromString)?.packageName
        } catch (e: SecurityException) {
            null
        }
        val able = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VOICE_COMMAND), 0).map { it.activityInfo }.filter { it.exported }
        // Never another app than the chosen one: the system starts that one, and its icon and microphone have to match.
        val app = chosen ?: GOOGLE
        return able.firstOrNull { it.packageName == app }?.let { ComponentName(it.packageName, it.name) }
            ?: chosen?.let { ComponentName(it, "") }
    }

    /** The assistant's window lies over the app in use; it is not that app. */
    private fun isAssistantOverlay(packageName: String) = packageName == assistant?.packageName && packageName !in _state.value.recentApps

    override fun show(page: CarPage) = act("show $page") {
        // The picker is for whatever is on screen, also if the user did not open it from here.
        if (page == CarPage.PICK_FOR_SPLIT) _state.value.visibleApps.firstOrNull { AppCatalog.current.value?.find(it) != null }?.let(::remember)
        if (page == CarPage.HOME) {
            showHome()
        } else {
            stayed = null
            embeddedMapApp = null
            _state.update { it.copy(page = page, split = null, homeMapEmbedded = false, homeMapFramed = false) }
            start(home, layout.content)
        }
    }

    override fun navigateTo(place: Place) = act("navigate") {
        val settings = CarPreferences.get(context).settings.value
        val app = AppCatalog.current.value?.mapApp(settings)?.packageName ?: return@act
        clearEmbeddedHomeMap()
        val uri = if (app == WAZE) "waze://?favorite=${place.query}&navigate=yes" else "geo:0,0?q=${place.query}"
        if (display.view(app, uri, layout.content)) remember(app)
    }

    private suspend fun openAt(packageName: String, bounds: Rect): Boolean {
        val activity = context.packageManager.getLaunchIntentForPackage(packageName)?.component
        val opened = activity != null && start(activity, bounds)
        if (opened) remember(packageName) else log("Could not open $packageName on the car screen")
        return opened
    }

    private fun remember(packageName: String) =
        _state.update { it.copy(recentApps = it.recentApps.withNewest(packageName)) }

    /** Runs a launcher command after any earlier one, then brings the state up to date. */
    private fun act(what: String, block: suspend () -> Unit) {
        scope.launch {
            mutex.withLock {
                attempt(what) {
                    block()
                    refresh(afterCommand = true)
                }
            }
        }
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: IllegalStateException) { // reported by the service
            log("Could not $what: ${e.message}")
        } catch (e: RemoteException) {
            // The service died; whoever watches ShizukuAccess replaces this screen.
        }
    }

    private var homeHeld = false
    private var voiceHeld = false
    private var nudge = 0

    /**
     * Home and sideways nudges of the knob move between the launcher and the open app, which no
     * single app could do. Pressing Home while already on the home page toggles focus to the
     * sidebar so rotary-only controllers without sideways nudge can reach it. Everything else goes
     * to the window that has focus.
     */
    override fun onHidEvent(event: HidInputEvent) {
        when {
            event is HidInputEvent.Button && event.key == CarButton.HOME -> {
                if (event.pressed && !homeHeld) {
                    if (_state.value.visibleApps.isEmpty() && _state.value.page == CarPage.HOME && _state.value.onPhone.isEmpty()) {
                        focusSidebar()
                    } else {
                        home()
                    }
                }
                homeHeld = event.pressed
            }
            event is HidInputEvent.Button && event.key == CarButton.VOICE_ASSISTANT -> {
                if (event.pressed && !voiceHeld) talkToAssistant()
                voiceHeld = event.pressed
            }
            event is HidInputEvent.Dpad && (event.left || event.right || nudge != 0) -> {
                val next = if (event.left) -1 else if (event.right) 1 else 0
                val changed = next != nudge
                nudge = next
                display.onHidEvent(HidInputEvent.Dpad(up = false, down = false, left = false, right = false)) // lets go of up and down
                if (changed && next != 0) moveFocus(next)
            }
            else -> display.onHidEvent(event)
        }
    }

    /** Toggles focus between the sidebar and the home page for rotary-only knobs without sideways nudge. */
    private fun focusSidebar() = act("focus sidebar") {
        val windows = display.windows()
        val focused = windows.firstOrNull { it.activity !in keyless }?.activity
        val target = if (focused == sidebar) {
            windows.firstOrNull { it.activity == home }
        } else {
            windows.firstOrNull { it.activity == sidebar }
        } ?: return@act
        if (display.focus(target)) display.onHidEvent(HidInputEvent.RotaryKnob(1))
    }

    /** Moves the knob one window to the right (1) or left (-1): sidebar, first app, second app. */
    private fun moveFocus(step: Int) = act("move focus") {
        val windows = display.windows()
        val split = _state.value.split
        val embedded = embeddedMapApp
        val beside = windows.firstOrNull { it.taskId == stayed?.taskId }
        val row = when {
            split != null -> listOfNotNull(
                windows.firstOrNull { it.activity == sidebar },
                windows.firstOrNull { it.app == split.first },
                windows.firstOrNull { it.app == split.second }
            )
            beside != null -> listOfNotNull(windows.firstOrNull { it.activity == sidebar }) +
                listOfNotNull(beside, windows.firstOrNull { it.activity == home }).sortedBy { it.bounds.left + it.bounds.top }
            embedded != null -> listOfNotNull(
                windows.firstOrNull { it.activity == sidebar },
                windows.firstOrNull { it.app == embedded },
                windows.firstOrNull { it.activity == mapBar },
                windows.firstOrNull { it.activity == home }
            )
            else -> listOfNotNull(
                windows.firstOrNull { it.activity == sidebar },
                windows.firstOrNull { it.activity != sidebar && it.activity !in keyless }
            )
        }
        val focused = windows.firstOrNull { it.activity !in keyless }?.taskId
        val target = row.getOrNull(row.indexOfFirst { it.taskId == focused } + step) ?: return@act
        // One step of the knob shows where focus went.
        if (display.focus(target)) display.onHidEvent(HidInputEvent.RotaryKnob(1)) else log("Could not move focus to ${target.app}")
    }

    fun cancelTouch() = display.cancelTouch()

    suspend fun setSurface(surface: Surface) = display.setSurface(surface)

    override fun requestRefresh() = display.requestRefresh()

    override suspend fun stop() = withContext(NonCancellable) {
        CarLauncher.host.compareAndSet(this@AppsCarScreen, null)
        scope.coroutineContext.job.cancelAndJoin()
        reader.close()
        display.stop()
        AppCatalog.release()
    }

    private companion object {
        const val REFRESH_MS = 1_000L
        /** How long a new message stays, how long there is to reply, and how long the result shows. */
        const val ALERT_MS = 10_000L
        const val REPLY_MS = 15_000L
        const val RESULT_MS = 2_500L
        const val WAZE = "com.waze"
        const val GOOGLE = "com.google.android.googlequicksearchbox"
    }
}
