package dev.carplaysender.app

import kotlinx.coroutines.CancellationException
import dev.carplaysender.launcher.CarKeyboard
import android.widget.Toast
import android.os.SystemClock
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import dev.carplaysender.launcher.letterWheel
import dev.carplaysender.launcher.CarScreenLink
import dev.carplaysender.launcher.letterWheelPainter
import dev.carplaysender.protocol.iap2.TrackInfo
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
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
import androidx.compose.ui.graphics.asAndroidBitmap
import dev.carplaysender.launcher.serviceColors
import dev.carplaysender.launcher.CarDimens
import dev.carplaysender.launcher.roundCorners
import dev.carplaysender.launcher.Combo
import dev.carplaysender.launcher.FAVOURITES_APP
import dev.carplaysender.launcher.FavouritesActivity
import dev.carplaysender.launcher.PLAYER_APP
import dev.carplaysender.launcher.PlayerActivity
import dev.carplaysender.launcher.withPlayer
import dev.carplaysender.launcher.HomeActivity
import dev.carplaysender.launcher.CarMessage
import dev.carplaysender.launcher.MapBarActivity
import dev.carplaysender.launcher.MessageAlertActivity
import dev.carplaysender.launcher.CallActivity
import dev.carplaysender.launcher.CarCall
import dev.carplaysender.launcher.call
import dev.carplaysender.launcher.AssistantLight
import dev.carplaysender.launcher.Assistants
import dev.carplaysender.launcher.assistant
import dev.carplaysender.launcher.messageAlert
import dev.carplaysender.launcher.MapTopActivity
import dev.carplaysender.launcher.TaskbarActivity
import dev.carplaysender.launcher.SMALLEST_SIDE
import dev.carplaysender.launcher.SideHandleActivity
import dev.carplaysender.launcher.SidebarActivity
import dev.carplaysender.launcher.SplitApps
import dev.carplaysender.launcher.SplitChoice
import dev.carplaysender.launcher.SplitHandleActivity
import dev.carplaysender.launcher.homeMapSplit
import dev.carplaysender.launcher.of
import dev.carplaysender.launcher.partialSplit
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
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
@OptIn(ExperimentalCoroutinesApi::class) // flatMapLatest
class AppsCarScreen(
    private val context: Context,
    service: ICarDisplayService,
    surface: Surface,
    private val log: (String) -> Unit,
    /** What the car asked for so far; null if nothing. */
    @Volatile private var carNight: Boolean? = null,
    private val onAssistantStarted: suspend () -> Unit = {},
    /** What plays now, for the car's own displays; null for nothing. */
    private val onTrack: (TrackInfo?) -> Unit = {},
    onStats: (InjectionStats) -> Unit = {}
) : DisplaySource, CarLauncherHost {
    override val sourceId = "apps"

    private val display = ShizukuDisplaySource(service, surface, onStats)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> log("The launcher had a problem: ${e.message}") })
    private val mutex = Mutex()
    private lateinit var layout: CarLayout
    private var gap = 0
    private val placer = WindowPlacer()
    @Volatile private var fraction = 0.5f
    /** The second app's part of what it shares with the third. */
    @Volatile private var side = 0.5f
    @Volatile private var embeddedMapApp: String? = null
    private val awayApps = AwayApps()
    /** The apps that stayed when others of a split screen left for the phone; the home window fills the rest. */
    private var stayed = emptyList<PlacedApp>()
    private val _state = MutableStateFlow(CarUiState())
    override val state: StateFlow<CarUiState> = _state.asStateFlow()

    private val sidebar = ComponentName(context, SidebarActivity::class.java)
    private val home = ComponentName(context, HomeActivity::class.java)
    private val handle = ComponentName(context, SplitHandleActivity::class.java)
    private val sideHandle = ComponentName(context, SideHandleActivity::class.java)
    private val mapTop = ComponentName(context, MapTopActivity::class.java)
    private val mapBar = ComponentName(context, MapBarActivity::class.java)
    private val taskbar = ComponentName(context, TaskbarActivity::class.java)
    private val messageAlert = ComponentName(context, MessageAlertActivity::class.java)
    private val callCard = ComponentName(context, CallActivity::class.java)
    /** Windows that take no keys, so the knob skips them. */
    private val keyless = setOf(handle, sideHandle, mapTop, mapBar, taskbar)
    private val assistants = Assistants.installed(context)
    private val keySounds = KeySounds(context)
    private val speller = KnobSpeller({ keySounds.play(it, _state.value.style) }, display::type)
    private var size = 0 to 0
    private val assistant get() = Assistants.choose(assistants, CarPreferences.get(context).settings.value.assistant)

    override suspend fun start(config: DisplayConfig) {
        layout = CarLauncher.layout(config.widthPixels, config.heightPixels, config.densityDpi, CarPreferences.get(context).settings.value.taskbar)
        gap = (SplitHandleActivity.GAP.value * config.densityDpi / 160).roundToInt()
        _state.update { it.copy(stacked = layout.stacked, dark = isDark(), style = style(), assistant = assistant?.packageName) }
        size = config.widthPixels to config.heightPixels
        try {
            display.start(config)
            CarLauncher.host.value = this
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
        scope.launch { followDrag() }
        scope.launch { followSpeller() }
        scope.launch { watchField() }
        scope.launch { followKeyboard() }
        scope.launch {
            _state.map { it.media }.distinctUntilChanged().flatMapLatest { media -> media?.let { tracks(context, it) } ?: flowOf(null) }.collect { onTrack(it) }
        }
        scope.launch { CarPreferences.get(context).settings.map { it.look to it.style }.distinctUntilChanged().collect { mutex.withLock { attempt("change the look") { updateLook() } } } }
        scope.launch {
            CarPreferences.get(context).settings.map { it.assistant }.distinctUntilChanged().collect { _state.update { it.copy(assistant = assistant?.packageName) } }
        }
        scope.launch { CarMessages.incoming.collect(::announce) }
        scope.launch {
            CarPhone.call.collect { call ->
                val before = _state.value.call
                _state.update { it.copy(call = call) } // without one, the card closes itself
                if (call != null && (before == null || call.state == CarCall.State.INCOMING && before.state != call.state)) showCall()
            }
        }
        scope.launch {
            CarMessages.removed.collect { key ->
                // Read or dismissed on the phone. While it is being read here, let it finish.
                if (_state.value.message?.let { it.key == key && it.state == CarMessage.State.NEW } == true) dismissMessage()
            }
        }
        scope.launch {
            while (true) {
                mutex.withLock {
                    attempt("read the car display") {
                        refresh()
                        updateLook() // the phone may have become light or dark
                        updateCorners()
                    }
                }
                delay(REFRESH_MS)
            }
        }
    }

    private suspend fun start(activity: ComponentName, bounds: Rect) = display.launch(activity.packageName, activity.className, bounds)

    private val CarWindow.activity get() = ComponentName.unflattenFromString(component)
    /** Our windows for favourites and music count as apps of their own. */
    private val ownApps = mapOf(
        FAVOURITES_APP to ComponentName(context, FavouritesActivity::class.java),
        PLAYER_APP to ComponentName(context, PlayerActivity::class.java)
    )
    private val CarWindow.app get() = activity.let { own -> ownApps.entries.firstOrNull { it.value == own }?.key } ?: component.substringBefore('/')

    private suspend fun window(activity: ComponentName) = display.windows().firstOrNull { it.activity == activity }

    /** Windows of apps, topmost first. Those behind the home page are open, but nobody can see them. */
    private fun appWindows(all: List<CarWindow>) =
        all.takeWhile { it.activity != home }.filter { it.app != context.packageName && !isAssistantOverlay(it) }

    /** @param afterCommand the user just did something on the car, which a notice must not cover. */
    private suspend fun refresh(afterCommand: Boolean = false) {
        var all = display.windows()
        // Something else may have come to the front, but a call that rings has to be seen.
        if (_state.value.call?.state == CarCall.State.INCOMING && all.firstOrNull()?.activity != callCard) start(callCard, layout.call())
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
                .filter { it.app != context.packageName && !isAssistantOverlay(it) }
            if (intruding.isNotEmpty() || mapWindow == null) {
                // Another app opened on top, or the map exited: leave embedded-home mode cleanly.
                embeddedMapApp = null
                _state.update { it.copy(homeMapEmbedded = false) }
                all.firstOrNull { it.activity == home }?.let { display.resize(it, layout.content) }
            } else {
                // Keep the map inside its card.
                val place = layout.homeMapSplit()?.map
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

        // Touching the notice puts it in front of the apps beside it, which are still visible.
        val windows = (appWindows(all) + all.filter { it.isStayed }).distinctBy { it.taskId }
        val apps = windows.map { it.app }.distinct()
        _state.value.split?.let { split ->
            val remaining = split.all.filter(apps::contains)
            // One half was closed, or an app opened another one on top of both.
            if (remaining.size < 2 || apps.first() !in remaining) {
                _state.update { it.copy(split = null) }
                windows.firstOrNull()?.let { display.resize(it, layout.content) }
            } else if (remaining.size < split.all.size) {
                split.keep(remaining)?.let { arrange(it, if (remaining[0] == split.first) fraction else .5f) }
            }
        }
        placeNewWindows(windows)
        awayApps.seen(onScreen(windows))
        val token = display.mediaSession()
        _state.update { old ->
            old.copy(
                visibleApps = old.split?.all ?: stayed.map { it.packageName }.ifEmpty { apps.take(1) },
                media = if (old.media?.sessionToken == token) old.media else token?.let { MediaController(context, it) }
            )
        }
    }

    /** The apps in [windows] that can be seen, and where. */
    private fun onScreen(windows: List<CarWindow>): List<PlacedApp> {
        val split = _state.value.split
        if (split != null) {
            val place = CarPlace.Half(split, fraction, side)
            return split.all.mapNotNull { app -> windows.firstOrNull { it.app == app }?.let { PlacedApp(app, it.taskId, place) } }
        }
        if (stayed.isNotEmpty()) return stayed
        val top = windows.firstOrNull() ?: return emptyList()
        return listOf(PlacedApp(top.app, top.taskId, CarPlace.Full))
    }

    private val CarWindow.isStayed get() = stayed.any { it.taskId == taskId }

    /** Gives the apps of a split screen that are open their places, and the handle its. */
    private suspend fun arrange(split: SplitApps, share: Float, sideShare: Float = side) {
        fraction = share
        side = sideShare
        val parts = layout.split(split, share, gap, side)
        val windows = display.windows()
        val places = split.all.mapNotNull { app -> windows.firstOrNull { it.app == app }?.let { it to parts.of(split, app)!! } } +
            listOfNotNull(
                windows.firstOrNull { it.activity == handle }?.let { it to parts.handle },
                parts.sideHandle?.let { place -> windows.firstOrNull { it.activity == sideHandle }?.let { it to place } }
            )
        display.arrange(places.toMap())
        _state.update { it.copy(split = split, splitFraction = share, sideFraction = side) }
    }

    /** Says where apps went, in the place they left. The live map's card does that by itself. */
    private suspend fun showOnPhone(left: List<PlacedApp>, all: List<CarWindow>) {
        val place = left.lastOrNull { it.place != CarPlace.HomeMap }?.place ?: return
        _state.update { it.copy(page = CarPage.ON_PHONE, split = null) } // the split handle closes itself
        if (place is CarPlace.Half) return showBeside(place, all)
        stayed = emptyList()
        all.firstOrNull { it.activity == home }?.let { display.raiseAndResize(it, layout.content) }
    }

    /** Puts the home window, with the notice, next to the apps of a split screen that are still here. */
    private suspend fun showBeside(place: CarPlace.Half, all: List<CarWindow>) {
        val here = place.split.all.mapNotNull { app -> all.firstOrNull { it.app == app } }
        stayed = here.map { PlacedApp(it.app, it.taskId, place) }
        val parts = layout.partialSplit(place.split, place.fraction, gap, here.map { it.app }.toSet(), place.side)
        all.firstOrNull { it.activity == home }?.let { display.raiseAndResize(it, parts.free) }
        for (window in here.reversed()) {
            parts.windows[window.app]?.let { if (window.bounds != it) display.resize(window, it) }
            display.focus(window)
        }
    }

    /** Ends the notice beside apps once nothing is away any more or something opened on top. */
    private suspend fun checkStayed(all: List<CarWindow>) {
        val place = stayed.firstOrNull()?.place as? CarPlace.Half ?: return
        val here = all.filter { it.isStayed }
        val waiting = place.split.all.any { it in awayApps.packages }
        val covered = appWindows(all).firstOrNull()?.isStayed == false
        if (waiting && !covered) {
            if (here.size < stayed.size) showBeside(place, all) // one of them was closed
            return
        }
        stayed = emptyList()
        all.firstOrNull { it.activity == home }?.let { display.resize(it, layout.content) }
        val rest = place.split.keep(here.map { it.app })
        if (rest != null && !covered) {
            openSplit(rest, if (rest.first == place.split.first) place.fraction else .5f)
        } else {
            for (window in here) display.resize(window, layout.content)
            if (!covered) here.firstOrNull()?.let { display.focus(it) }
        }
    }

    /** Where the handle is being dragged to. */
    private val dragTo = MutableStateFlow<Drag?>(null)

    private data class Drag(val fraction: Float, val side: Boolean)

    override fun previewSplit(fraction: Float?, side: Boolean) { dragTo.value = fraction?.let { Drag(it.coerceIn(.06f, .94f), side) } }

    /** Follows the finger with cards instead of the apps, which could not redraw that fast. */
    private suspend fun followDrag() {
        var covered = false
        dragTo.collect { to ->
            val split = _state.value.split
            attempt("show the new sizes") {
                if (to != null && split != null) cover(split, if (to.side) fraction else to.fraction, if (to.side) to.fraction else side, withIcons = !covered)
                else if (covered) display.uncover()
            }
            covered = to != null && split != null
        }
    }

    private fun iconOf(app: String) = AppCatalog.current.value?.let {
        if (app == PLAYER_APP) it.musicApp(CarPreferences.get(context).settings.value) else it.find(app)
    }?.icon

    private suspend fun cover(split: SplitApps, share: Float, sideShare: Float = side, withIcons: Boolean = true) {
        val parts = layout.split(split, share, gap, sideShare)
        val icons = if (withIcons) split.all.mapNotNull { iconOf(it)?.asAndroidBitmap() } else null
        display.cover(layout.content, split.all.map { parts.of(split, it)!! }, icons?.takeIf { it.size == split.all.size }, colors().card)
    }

    private fun isDark(): Boolean {
        val phone = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return CarPreferences.get(context).settings.value.look.isDark(carNight, phone)
    }

    private fun style() = CarPreferences.get(context).settings.value.style

    /** Changes the windows and the corners around them together; either one alone flashes. */
    private suspend fun updateLook() {
        val before = _state.value
        val next = _state.updateAndGet { it.copy(dark = isDark(), style = style()) }
        if (next.dark == before.dark && next.style == before.style) return
        delay(LOOK_CHANGE_MS) // until the windows are drawn
        updateCorners()
    }

    private fun colors() = serviceColors(context, _state.value.style, _state.value.dark)

    /** The car switched to day or night, for instance with its headlights. */
    fun setCarNight(night: Boolean) {
        carNight = night
        act("change the look") { updateLook() }
    }

    private var corners = IntArray(0)
    private var framed: Rect? = null
    private var cornerColor: Int? = null

    /** Our windows in the colour of the page. One UI cuts their corners off, which shows what is below. */
    private val pageWindows = setOf(sidebar, home, handle, sideHandle, mapTop, mapBar) + ownApps.values

    /** Android leaves the corners of apps square on the car display, or see-through, so the service paints over them. */
    private suspend fun updateCorners() {
        val open = display.windows()
        // See-through, so the corners below it still show.
        val floats = CarPreferences.get(context).settings.value.assistantOverApps
        val windows = open.filter {
            // So is a handle while it shows the button to swap.
            val expanded = (it.activity == handle || it.activity == sideHandle) && minOf(it.bounds.width(), it.bounds.height()) > gap * 2
            !expanded && !(floats && isAssistantOverlay(it))
        }
        val map = embeddedMapApp
        val apps = (if (map == null) appWindows(windows) else windows.filter { it.app == map }).map { it.taskId }.toSet()
        val radius = (CarDimens.AppRadius.value * layout.densityDpi / 160).roundToInt()
        // Corners are painted over everything, so none where the assistant's bar and answers are.
        val bar = if (floats && open.any { isAssistantOverlay(it) }) listOf(layout.assistant() to false) else emptyList()
        val next = roundCorners(bar + windows.map { it.bounds to (it.taskId in apps || it.activity in pageWindows) }, radius)
        // A card for the assistant lies over the apps, unless the user touched one of them.
        val card = windows.withIndex().firstOrNull { isAssistantOverlay(it.value) }
            ?.takeIf { (i, window) -> windows.take(i).none { Rect.intersects(it.bounds, window.bounds) } }?.value?.bounds
        val top = open.firstOrNull { it.activity !in keyless && it.activity != sidebar }
        val assistant = assistant
        val listens = assistant != null && (top != null && isAssistantOverlay(top) || assistant.light == AssistantLight.FROM_BELOW && display.isListening(assistant.listener))
        display.glow(if (listens) assistant!!.light.id else ICarDisplayService.LIGHT_OFF)
        val color = colors().page
        if (next.contentEquals(corners) && card == framed && color == cornerColor) return
        display.setCorners(next, radius, color, card, (CarDimens.AssistantFrame.value * layout.densityDpi / 160).roundToInt())
        corners = next
        cornerColor = color
        framed = card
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
        stayed = emptyList()
        // First, because the margins close themselves while there is no live map.
        _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = true) }
        if (!start(mapTop, hs.top) || !start(mapBar, hs.bar)) log("The live map's margins did not open")
        // Last, so that the knob starts in the map.
        if (start(mapActivity, hs.map)) {
            embeddedMapApp = mapPkg
            return true
        }
        embeddedMapApp = null
        _state.update { it.copy(homeMapEmbedded = false) }
        start(home, layout.content)
        return false
    }

    private suspend fun clearEmbeddedHomeMap() {
        if (embeddedMapApp == null && !_state.value.homeMapEmbedded && stayed.isEmpty()) return
        stayed = emptyList()
        embeddedMapApp = null
        _state.update { it.copy(homeMapEmbedded = false) }
        window(home)?.let { if (it.bounds != layout.content) display.resize(it, layout.content) }
    }

    /** Apps open windows by themselves too, wherever Android puts them. */
    private suspend fun placeNewWindows(windows: List<CarWindow>) {
        val split = _state.value.split
        for (window in windows) {
            if (!placer.needsPlace(window.taskId, outside = !layout.content.contains(window.bounds)) || window.isStayed) continue
            val bounds = split?.let { layout.split(it, fraction, gap, side).of(it, window.app) } ?: layout.content
            if (window.bounds != bounds) display.resize(window, bounds)
        }
        placer.keepOnly(display.windows().map { it.taskId }.toSet())
    }

    override fun open(packageName: String) = act("open $packageName") { openFull(packageName) }

    private suspend fun openFull(packageName: String) {
        clearEmbeddedHomeMap()
        if (openAt(packageName, layout.content)) _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false) }
    }

    override fun openBeside(packageName: String) = act("open $packageName beside") {
        clearEmbeddedHomeMap()
        val first = _state.value.recentApps.firstOrNull()
        when {
            first == null -> if (openAt(packageName, layout.content)) _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false) }
            first == packageName -> return@act
            else -> openSplit(SplitApps(first, packageName), 0.5f)
        }
    }

    override fun openCombo(combo: Combo) = act("open a combination") {
        val apps = combo.apps(AppCatalog.current.value, CarPreferences.get(context).settings.value) ?: return@act
        clearEmbeddedHomeMap()
        openSplit(apps.withPlayer(AppCatalog.current.value), combo.share / 100f)
    }

    private suspend fun openSplit(split: SplitApps, share: Float, sideShare: Float = .5f) {
        fraction = share
        side = sideShare
        val parts = layout.split(split, share, gap, side)
        // The first one last, so that it has the focus.
        if (split.all.reversed().all { openAt(it, parts.of(split, it)!!) }) {
            _state.update { it.copy(page = CarPage.HOME, split = split, splitFraction = share, sideFraction = side, homeMapEmbedded = false) }
            start(handle, parts.handle)
            parts.sideHandle?.let { start(sideHandle, it) }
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
                    openSplit(step.split, step.fraction, step.side)
                }
            }
        }
        return steps.isNotEmpty()
    }

    private suspend fun showHome() {
        stayed = emptyList()
        if (!embedHomeMap()) {
            embeddedMapApp = null
            _state.update { it.copy(page = CarPage.HOME, split = null, homeMapEmbedded = false) }
            start(home, layout.content)
        }
    }

    override fun endSplit() = act("end split screen") { keepOnly(_state.value.split?.first ?: return@act) }

    override fun swapSplit(side: Boolean) = act("swap split screen") {
        val split = _state.value.split ?: return@act
        if (side) return@act swapSide(split)
        // Two apps trade places with their sizes; of three, the second becomes the large one.
        val swapped = SplitApps(split.second, split.first, split.third)
        val share = if (split.third == null) (1f - fraction).coerceIn(0.25f, 0.75f) else fraction
        cover(swapped, share)
        val catalog = AppCatalog.current.value
        // The music card is for small places; large, it is the music app again, and the other way round.
        val large = if (swapped.first == PLAYER_APP) catalog?.musicApp(CarPreferences.get(context).settings.value)?.packageName else null
        val fitting = swapped.copy(first = large ?: swapped.first).withPlayer(catalog)
        if (fitting == swapped) arrange(swapped, share) else openSplit(fitting, share, this.side)
        display.uncover()
        focusApp(_state.value.split?.first ?: swapped.first)
    }

    /** The two small ones of three apps trade places with their sizes. */
    private suspend fun swapSide(split: SplitApps) {
        val swapped = SplitApps(split.first, split.third ?: return, split.second)
        cover(swapped, fraction, 1 - side)
        arrange(swapped, fraction, 1 - side)
        display.uncover()
        focusApp(swapped.first)
    }

    /** What a handle divides: everything, or the part of the two small apps. */
    private fun dividedBy(side: Boolean) = if (side) layout.split(fraction, gap).second else layout.content

    override fun expandHandle(active: Boolean, side: Boolean) = act("open the split handle") {
        val split = _state.value.split ?: return@act
        window(if (side) sideHandle else handle)?.let { handleWindow ->
            if (active) {
                // Reorder above the split apps atomically so the swap pill lies over them.
                display.raiseAndResize(handleWindow, dividedBy(side))
            } else {
                val parts = layout.split(split, fraction, gap, this.side)
                display.resize(handleWindow, (if (side) parts.sideHandle else parts.handle) ?: return@act)
                focusApp(split.first)
            }
        }
    }

    override fun splitFractionAt(x: Float, y: Float, side: Boolean): Float {
        val area = dividedBy(side)
        val vertical = layout.stacked != side
        val span = (if (vertical) area.height() else area.width()) - gap
        if (span <= 0) return 0.5f
        val position = if (vertical) (y - area.top - gap / 2f) / span else (x - area.left - gap / 2f) / span
        return position.coerceIn(0f, 1f)
    }

    override fun resizeSplit(fraction: Float, side: Boolean) = act("resize split screen") {
        try {
            _state.value.split?.let { if (side) divideSide(it, splitChoice(fraction, SMALLEST_SIDE)) else divide(it, splitChoice(fraction)) }
        } finally {
            dragTo.value = null // the cards fade out over the apps in their new places
        }
    }

    /** Dragging the side handle to an edge closes the app there and leaves the other two. */
    private suspend fun divideSide(split: SplitApps, choice: SplitChoice) {
        val third = split.third ?: return
        when (choice) {
            SplitChoice.OnlyFirst -> arrange(SplitApps(split.first, split.second), fraction)
            SplitChoice.OnlySecond -> arrange(SplitApps(split.first, third), fraction)
            is SplitChoice.Resize -> {
                cover(split, fraction, choice.fraction, withIcons = false)
                arrange(split, fraction, choice.fraction)
            }
        }
        focusApp(split.first)
    }

    private suspend fun divide(split: SplitApps, choice: SplitChoice) {
        when (choice) {
            SplitChoice.OnlyFirst -> keepOnly(split.first)
            SplitChoice.OnlySecond -> {
                val rest = split.keep(split.all - split.first)
                if (rest == null) keepOnly(split.second) else {
                    arrange(rest, .5f)
                    focusApp(rest.first)
                }
            }
            is SplitChoice.Resize -> {
                cover(split, choice.fraction, withIcons = false) // it may have snapped to another place
                arrange(split, choice.fraction)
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
        val assistant = assistant ?: return@act
        onAssistantStarted()
        display.glow(assistant.light.id) // right away; the window takes a moment
        val floats = CarPreferences.get(context).settings.value.assistantOverApps
        val bounds = if (floats) layout.content else layout.assistant()
        if (!display.startAssistant(assistant.packageName, assistant.className, assistant.action, assistant.listener, bounds, screenshot = !floats)) {
            display.glow(ICarDisplayService.LIGHT_OFF)
            log("${assistant.label} did not open")
        }
    }

    override fun back() = act("go back") {
        // The tap may have moved the focus to the taskbar, which ignores keys.
        val target = display.windows().firstOrNull { it.activity != sidebar && it.activity !in keyless } ?: return@act
        if (!display.focus(target)) return@act
        display.onHidEvent(HidInputEvent.Button(CarButton.BACK, true))
        display.onHidEvent(HidInputEvent.Button(CarButton.BACK, false))
    }

    private var carScreen: (suspend () -> Unit)? = null

    /** @param show leaves for the car's own screen */
    fun setCar(link: CarScreenLink?, show: (suspend () -> Unit)?) {
        carScreen = show
        _state.update { it.copy(car = link) }
    }

    override fun showCar() {
        scope.launch { carScreen?.invoke() }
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

    override fun answerCall() = CarPhone.answer()
    override fun endCall() = CarPhone.end()
    override fun muteCall() = CarPhone.toggleMute()
    override fun showCall() = act("show the call") { if (_state.value.call != null) start(callCard, layout.call()) }

    /** Shows what one of the car's own buttons asks for, such as the phone. */
    fun openForCar(url: String) {
        // What is playing may come from another app than the preferred one.
        val playing = _state.value.media?.packageName?.takeIf { url.startsWith("nowplaying", ignoreCase = true) }
        val app = playing ?: AppCatalog.current.value?.appFor(url, CarPreferences.get(context).settings.value)?.packageName
        if (app != null) open(app) else log("No app for the car's request '${url.substringBefore(':')}'")
    }

    private val AssistantLight.id get() = when (this) {
        AssistantLight.AROUND -> ICarDisplayService.LIGHT_AROUND
        AssistantLight.FROM_BELOW -> ICarDisplayService.LIGHT_FROM_BELOW
    }

    /** The assistant's window lies over the app in use; it is not that app. */
    private fun isAssistantOverlay(window: CarWindow) = window.app == assistant?.packageName && window.app !in _state.value.recentApps

    override fun show(page: CarPage) = act("show $page") {
        // The picker is for whatever is on screen, also if the user did not open it from here.
        if (page == CarPage.PICK_FOR_SPLIT) _state.value.visibleApps.firstOrNull { AppCatalog.current.value?.find(it) != null }?.let(::remember)
        if (page == CarPage.HOME) {
            showHome()
        } else {
            stayed = emptyList()
            embeddedMapApp = null
            _state.update { it.copy(page = page, split = null, homeMapEmbedded = false) }
            start(home, layout.content)
        }
    }

    private suspend fun openAt(packageName: String, bounds: Rect): Boolean {
        val activity = ownApps[packageName] ?: context.packageManager.getLaunchIntentForPackage(packageName)?.component
        val opened = activity != null && start(activity, bounds)
        if (opened) { if (packageName != PLAYER_APP) remember(packageName) } else log("Could not open $packageName on the car screen")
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
                    updateCorners()
                }
            }
        }
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) { // is an IllegalStateException too
            throw e
        } catch (e: IllegalStateException) { // reported by the service
            log("Could not $what: ${e.message}")
        } catch (e: RemoteException) {
            // The service died; whoever watches ShizukuAccess replaces this screen.
        }
    }

    private val keyboard get() = CarPreferences.get(context).settings.value.keyboard
    private var knobUsedLast = false
    private var fieldSearch: Job? = null
    private var remindedAt = 0L

    /**
     * Looks for a text field after everything that can open one. Returns true if the event must wait,
     * because turning the knob would leave a field that was tapped.
     */
    private fun followInput(event: HidInputEvent): Boolean {
        val firstTurn = event is HidInputEvent.RotaryKnob && !knobUsedLast
        when (event) {
            is HidInputEvent.MultiTouch -> {
                knobUsedLast = false
                // Scrolling the results must not bring the letters back, so here the app has to ask for a keyboard.
                if (event.points.none { it.isDown }) lookForField(ICarDisplayService.FIELD_WITH_KEYBOARD) else fieldSearch?.cancel()
            }
            is HidInputEvent.RotaryKnob, is HidInputEvent.Dpad -> knobUsedLast = true
            is HidInputEvent.Button -> if (event.pressed && event.key == CarButton.SELECT) {
                knobUsedLast = true
                lookForField(ICarDisplayService.FIELD_ACTIVE)
            }
        }
        if (!firstTurn || keyboard != CarKeyboard.WHEEL) return false
        fieldSearch?.cancel()
        fieldSearch = scope.launch { if (!openKeyboardFor(ICarDisplayService.FIELD_ACTIVE)) display.onHidEvent(event) }
        return true
    }

    /** @param field what there has to be, one of the FIELD constants; apps take a moment for it */
    private fun lookForField(field: Int) {
        fieldSearch?.cancel()
        if (keyboard == CarKeyboard.ON_SCREEN) return
        fieldSearch = scope.launch {
            repeat(FIELD_CHECKS) {
                delay(FIELD_CHECK_MS)
                if (openKeyboardFor(field)) return@launch
            }
        }
    }

    /** Opens the letters, or reminds whom the phone's keyboard is for. False if there is no such text field. */
    private suspend fun openKeyboardFor(field: Int): Boolean {
        var found = false
        attempt("look for a text field") {
            val now = display.textField()
            when (keyboard) {
                CarKeyboard.ON_SCREEN -> Unit
                CarKeyboard.WHEEL -> if (now >= field) {
                    found = true
                    val target = display.windows().firstOrNull { it.activity != sidebar && it.activity !in keyless }
                    speller.open(layout.letterWheel(target?.bounds))
                }
                CarKeyboard.ON_PHONE -> if (now == ICarDisplayService.FIELD_WITH_KEYBOARD) {
                    found = true
                    remindPassenger()
                }
            }
        }
        return found
    }

    private suspend fun remindPassenger() {
        val now = SystemClock.elapsedRealtime()
        if (remindedAt != 0L && now - remindedAt < REMIND_AGAIN_MS) return
        remindedAt = now
        withContext(Dispatchers.Main) { Toast.makeText(context, "Only to be used by the passenger", Toast.LENGTH_LONG).show() }
    }

    private suspend fun followKeyboard() = CarPreferences.get(context).settings.map { it.keyboard }.distinctUntilChanged().collect {
        if (it != CarKeyboard.WHEEL) speller.close()
        attempt("choose the keyboard") { display.setKeyboardOnPhone(it == CarKeyboard.ON_PHONE) }
    }

    /** While the letters are open: keeps the keyboard closed, and closes them when the text field is gone. */
    private suspend fun watchField() {
        speller.open.map { it != null }.distinctUntilChanged().collectLatest { open ->
            var misses = 0
            while (open) {
                attempt("look for a text field") {
                    when (display.textField()) {
                        ICarDisplayService.FIELD_NONE -> if (++misses >= 2) speller.close() // one look can come at a bad moment
                        ICarDisplayService.FIELD_WITH_KEYBOARD -> {
                            misses = 0
                            if (speller.open.value != null) display.closeKeyboard()
                            delay(FIELD_WATCH_MS) // it takes a moment to close
                        }
                        else -> misses = 0
                    }
                }
                delay(FIELD_WATCH_MS)
            }
        }
    }

    private suspend fun followSpeller() {
        var presses = 0
        combine(speller.open, _state.map { it.dark to it.style }.distinctUntilChanged()) { open, _ -> open }.collectLatest { open ->
            attempt("show the letters") {
                if (open == null) return@attempt display.hideWheel()
                val painter = letterWheelPainter(_state.value.style, colors(), open.area.width(), open.area.height(), layout.densityDpi)
                if (open.presses > presses) {
                    display.showWheel(open.area, painter.picture(open.wheel, pressed = true).asShared())
                    delay(PRESS_MS)
                }
                presses = open.presses
                display.showWheel(open.area, painter.picture(open.wheel).asShared())
            }
            presses = open?.presses ?: 0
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
        if (speller.handle(event, size.first, size.second)) return
        if (followInput(event)) return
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
        val beside = windows.filter { it.isStayed }
        val row = when {
            split != null -> listOfNotNull(windows.firstOrNull { it.activity == sidebar }) +
                split.all.mapNotNull { app -> windows.firstOrNull { it.app == app } }
            beside.isNotEmpty() -> listOfNotNull(windows.firstOrNull { it.activity == sidebar }) +
                (beside + listOfNotNull(windows.firstOrNull { it.activity == home })).sortedWith(compareBy({ it.bounds.left }, { it.bounds.top }))
            embedded != null -> listOfNotNull(
                windows.firstOrNull { it.activity == sidebar },
                windows.firstOrNull { it.app == embedded },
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
        onTrack(null)
        reader.close()
        keySounds.close()
        display.stop()
        AppCatalog.release()
    }

    private companion object {
        const val LOOK_CHANGE_MS = 45L
        const val REFRESH_MS = 1_000L
        const val FIELD_CHECKS = 5
        const val FIELD_CHECK_MS = 300L
        /** How long a pressed key looks pressed. */
        const val PRESS_MS = 110L
        const val REMIND_AGAIN_MS = 10_000L
        const val FIELD_WATCH_MS = 700L
        /** How long a new message stays, how long there is to reply, and how long the result shows. */
        const val ALERT_MS = 10_000L
        const val REPLY_MS = 15_000L
        const val RESULT_MS = 2_500L
    }
}
