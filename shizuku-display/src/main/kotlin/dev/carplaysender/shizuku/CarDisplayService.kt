package dev.carplaysender.shizuku

import android.app.AppOpsManager
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.SearchManager
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Parcel
import android.os.Process
import android.view.Display
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/**
 * The privileged half: Shizuku instantiates this in its own process as the shell user, which may
 * create trusted displays, start any app on them and inject input. It only ever acts on the one
 * display it created.
 *
 * Several platform calls here are not public API. Processes started this way are exempt from
 * Android's hidden-API checks, but a platform update can still change these methods.
 */
@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
class CarDisplayService(private val base: Context) : ICarDisplayService.Stub() {
    private val shell = ShellContext(base)
    private val inputManager = shell.getSystemService(InputManager::class.java)
    private val taskManager: Any = Class.forName("android.app.ActivityTaskManager").getMethod("getInstance").invoke(null)!!
    private val mediaManager: MediaSessionManager? by lazy(::connectToMedia)
    private val audioManager = shell.getSystemService(AudioManager::class.java)
    private val audioBridge = CarAudioBridge(shell)
    private val playerWatch = PlayerWatch(shell)
    private val callTest = CallTest(shell)
    private val callAudio = CallAudio(shell)
    private val injectInputEvent = InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
    private val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.java)
    // Calls arrive on several threads. Those that change the display or its windows take turns, so that none works on
    // a display that is just closing. Only starting an assistant and looking for text fields do not, as both take long
    // and touches would have to wait.
    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var overlay: CarOverlay? = null
    private val assistScreenshot = AssistScreenshot()
    /** Tasks seen on the car display, so that a window the user made a pop-up on the phone is left alone. */
    private val carTasks: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    init {
        ServiceLog.i(TAG, "Service started as uid ${Process.myUid()} on API ${Build.VERSION.SDK_INT}")
        watchTasks()
        assistScreenshot.recover()
    }

    @Synchronized
    override fun createDisplay(name: String, width: Int, height: Int, densityDpi: Int, surface: Surface?): Int = reporting("createDisplay") {
        release()
        val manager = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(shell)
        val created = manager.createVirtualDisplay(name, width, height, densityDpi, surface, flags())
        display = created
        overlay = CarOverlay(created.display.displayId, width, height)
        setKeyboardPolicy(created.display.displayId, IME_POLICY_LOCAL)
        created.display.displayId.also { ServiceLog.i(TAG, "Created display $it: ${width}x$height at $densityDpi dpi") }
    }

    /** Without [IME_POLICY_LOCAL], a text field on the car display opens the keyboard on the phone. */
    private fun setKeyboardPolicy(displayId: Int, policy: Int) {
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
            val windows = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            Class.forName("android.view.IWindowManager").getMethod("setDisplayImePolicy", Int::class.java, Int::class.java)
                .invoke(windows, displayId, policy)
        } catch (e: ReflectiveOperationException) {
            ServiceLog.w(TAG, "Could not choose where the keyboard opens", e) // inconvenient, but the display still works
        }
    }

    @Synchronized
    override fun setSurface(displayId: Int, surface: Surface?) {
        find(displayId)?.surface = surface
    }

    @Synchronized
    override fun releaseDisplay(displayId: Int) {
        if (find(displayId) != null) release()
    }

    private fun find(displayId: Int): VirtualDisplay? = display?.takeIf { it.display.displayId == displayId }

    private fun release() {
        val current = display ?: return
        val displayId = current.display.displayId
        overlay?.remove()
        overlay = null
        val removed = removeDisplayTasks(displayId)
        if (removed > 0) {
            ServiceLog.i(TAG, "Removed $removed task(s) from virtual display $displayId before release")
            runCatching { Thread.sleep(80L) }
        }
        current.release()
        display = null
    }

    /**
     * Explicitly removes every task hosted on our virtual display (such as embedded Google Maps
     * and launcher windows) before tearing down the display so Samsung One UI's Now Bar / Recents
     * does not keep an orphaned task alive after the CarPlay session ends.
     */
    private fun removeDisplayTasks(displayId: Int): Int {
        val currentTasks = runCatching { tasks(displayId, visibleOnly = false) }.getOrDefault(emptyList())
        if (currentTasks.isEmpty()) return 0
        val service = runCatching { taskService() }.getOrNull() ?: return 0
        val removeTask = runCatching {
            Class.forName("android.app.IActivityTaskManager").getMethod("removeTask", Int::class.java)
        }.getOrNull() ?: return 0
        var removed = 0
        for (task in currentTasks) {
            val ok = runCatching { removeTask.invoke(service, task.taskId) as? Boolean ?: false }.getOrDefault(false)
            if (ok) removed++
            ServiceLog.i(TAG, "removeTask(${task.taskId}, ${task.component?.packageName}) -> $ok")
        }
        return removed
    }

    @Synchronized
    override fun launch(displayId: Int, packageName: String, className: String?, dataUri: String?, bounds: Rect?): Int = reporting("launch") {
        checkNotNull(find(displayId)) { "The car display is gone" }
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        // Our own windows share a package, so for those the activity has to match too.
        fun window() = findTask(displayId, packageName, className.takeIf { packageName == base.packageName })
        // One that is open already comes to the front first and moves then, so that its picture moves along.
        if (bounds != null && (picturesFollow || window() == null)) {
            options.setLaunchBounds(bounds)
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.java).invoke(options, windowMode)
        }
        val intent = if (dataUri != null) {
            Intent(Intent.ACTION_VIEW, Uri.parse(dataUri)).setPackage(packageName)
        } else {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(packageName, requireNotNull(className) { "No activity given" }))
                .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val result = startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle())
        // An app that was already open comes to the front at its old size, and Android moves a new
        // window a little when it would start in the corner of another one.
        if (bounds != null && result >= 0) {
            window()?.let {
                place(it, bounds)
                // Without freeform windows our own would cover each other; the dashboard is better then.
                check(packageName != base.packageName || !picturesFollow || hasOwnPlace(it)) { "This phone has no freeform windows" }
            }
        }
        result.also { ServiceLog.i(TAG, "Launched $packageName on $displayId at ${bounds ?: "full screen"}: $it") }
    }

    /** Context.startActivity would name this app's package as the caller, which uid 2000 may not do. */
    private fun startActivity(intent: Intent, options: Bundle): Int {
        val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val start = Class.forName("android.app.IActivityManager").getMethod(
            "startActivityAsUser",
            Class.forName("android.app.IApplicationThread"), String::class.java, Intent::class.java,
            String::class.java, IBinder::class.java, String::class.java, Int::class.java, Int::class.java,
            Class.forName("android.app.ProfilerInfo"), Bundle::class.java, Int::class.java
        )
        return start.invoke(manager, null, SHELL_PACKAGE, intent, null, null, null, 0, 0, null, options, USER_CURRENT) as Int
    }

    override fun injectMotion(displayId: Int, event: MotionEvent): Boolean = inject(displayId, event)

    override fun injectKey(displayId: Int, event: KeyEvent): Boolean {
        // Android handles this key globally, and without a call it can switch the phone's screen off.
        if (event.keyCode == KeyEvent.KEYCODE_ENDCALL && audioManager.mode !in CALL_MODES) return false
        return inject(displayId, event)
    }

    @Synchronized
    private fun inject(displayId: Int, event: InputEvent): Boolean = reporting("inject") {
        if (find(displayId) == null) return@reporting false
        setDisplayId.invoke(event, displayId)
        injectInputEvent.invoke(inputManager, event, INJECT_ASYNC) as Boolean
    }

    override fun windows(displayId: Int): List<CarWindow> = reporting("windows") {
        tasks(displayId).mapNotNull { task ->
            carTasks += task.taskId
            val component = task.component ?: return@mapNotNull null
            CarWindow().apply {
                taskId = task.taskId
                this.component = component.flattenToString()
                bounds = boundsOf(task)
            }
        }
    }

    override fun isOnPhone(taskId: Int): Boolean = reporting("isOnPhone") {
        tasks(Display.DEFAULT_DISPLAY, visibleOnly = false, limit = MAX_PHONE_TASKS).any { it.taskId == taskId }
    }

    @Synchronized
    override fun setCorners(displayId: Int, corners: IntArray, radius: Int, color: Int, card: Rect?, frameWidth: Int) {
        if (find(displayId) != null) overlay?.setCorners(corners, radius, color, card, frameWidth)
    }

    @Synchronized
    override fun cover(displayId: Int, area: Rect, panes: Array<Rect>, icons: List<Bitmap>?, cardColor: Int) {
        if (find(displayId) != null) overlay?.cover(area, panes.toList(), icons, cardColor)
    }

    @Synchronized
    override fun uncover(displayId: Int) {
        if (find(displayId) != null) overlay?.uncoverSoon()
    }

    @Synchronized
    override fun glow(displayId: Int, light: Int) {
        if (find(displayId) != null) overlay?.glow(light)
    }

    @Synchronized
    override fun arrange(displayId: Int, taskIds: IntArray, bounds: Array<Rect>): Unit = reporting("arrange") {
        checkNotNull(find(displayId)) { "The car display is gone" }
        val open = tasks(displayId).associateBy { it.taskId }
        val changes = taskIds.indices.mapNotNull { i -> open[taskIds[i]]?.let { WindowChange(it, null, bounds[i], toTop = false) } }
        try {
            changeWindows(changes, animated = true)
        } catch (e: NoSuchMethodException) { // one after the other then
            for (change in changes) resizeTask(change.task.taskId, change.bounds)
        }
    }

    override fun fillPhone(taskId: Int): Unit = reporting("fillPhone") {
        carTasks -= taskId
        val task = tasks(Display.DEFAULT_DISPLAY, visibleOnly = false, limit = MAX_PHONE_TASKS).firstOrNull { it.taskId == taskId }
        if (task != null && hasOwnPlace(task)) {
            changeWindows(listOf(WindowChange(task, WINDOWING_MODE_UNDEFINED, Rect(), toTop = false))) // as the phone's screen has it
            ServiceLog.i(TAG, "Made task $taskId full screen on the phone")
        }
    }

    /**
     * Android tells when a task changes displays, which is sooner than asking every second. The
     * listener's class is not public, so this answers its one interesting call by hand. Without it
     * [fillPhone] still gets called, a moment later.
     */
    private fun watchTasks() {
        try {
            val listener = Class.forName("android.app.ITaskStackListener")
            val stub = Class.forName("android.app.ITaskStackListener\$Stub")
            val displayChanged = stub.getDeclaredField("TRANSACTION_onTaskDisplayChanged").apply { isAccessible = true }.getInt(null)
            val binder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code != displayChanged) return code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION || super.onTransact(code, data, reply, flags)
                    data.enforceInterface(listener.name)
                    val taskId = data.readInt()
                    if (data.readInt() == Display.DEFAULT_DISPLAY && taskId in carTasks) {
                        val token = clearCallingIdentity()
                        try {
                            fillPhone(taskId)
                        } catch (e: IllegalStateException) { // already logged
                        } finally {
                            restoreCallingIdentity(token)
                        }
                    }
                    return true
                }
            }
            val proxy = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            Class.forName("android.app.IActivityTaskManager").getMethod("registerTaskStackListener", listener).invoke(taskService(), proxy)
        } catch (e: ReflectiveOperationException) {
            ServiceLog.w(TAG, "Apps that move to the phone become full screen a little later", e)
        }
    }

    private fun windowConfiguration(task: ActivityManager.RunningTaskInfo): Any =
        Configuration::class.java.getField("windowConfiguration").get(task.javaClass.getMethod("getConfiguration").invoke(task))!!

    private fun boundsOf(task: ActivityManager.RunningTaskInfo): Rect =
        windowConfiguration(task).let { Rect(it.javaClass.getMethod("getBounds").invoke(it) as Rect) }

    /** Whether the window has a place of its own instead of the whole display. */
    private fun hasOwnPlace(task: ActivityManager.RunningTaskInfo): Boolean =
        windowConfiguration(task).let { it.javaClass.getMethod("getWindowingMode").invoke(it) == windowMode }

    /** What the task is, whatever it shows right now. */
    private val ActivityManager.RunningTaskInfo.component: ComponentName? get() = baseActivity ?: topActivity

    private fun findTask(displayId: Int, packageName: String, className: String?) = tasks(displayId).firstOrNull {
        it.component?.packageName == packageName && (className == null || it.component?.className == className)
    }

    /**
     * Samsung's window manager moves a window's picture along when its bounds change. Google's leaves it where
     * the window was, out of sight behind another one, unless it is asked to move the window itself.
     */
    private val picturesFollow = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /**
     * The kind of window that may have any size. Google's window manager draws a title bar on every freeform
     * one if the phone has no desktop mode, such as a Pixel 7a, but none on those that split screen is made of.
     */
    private val windowMode = if (picturesFollow) WINDOWING_MODE_FREEFORM else WINDOWING_MODE_MULTI_WINDOW

    private fun place(task: ActivityManager.RunningTaskInfo, bounds: Rect) {
        if (picturesFollow && !hasOwnPlace(task)) {
            // Android does not resize a full-screen window, and does not say so. WhatsApp's call screen opens as one.
            try {
                changeWindows(listOf(WindowChange(task, windowMode, bounds, toTop = false)))
                ServiceLog.i(TAG, "Gave ${task.component?.packageName} a window of its own at $bounds")
                return
            } catch (e: NoSuchMethodException) { // then the usual way is all there is
            }
        }
        if (picturesFollow) return resizeTask(task.taskId, bounds)
        if (boundsOf(task) == bounds && hasOwnPlace(task)) return
        try {
            changeWindows(listOf(WindowChange(task, windowMode, bounds, toTop = false)), animated = true)
        } catch (e: NoSuchMethodException) {
            resizeTask(task.taskId, bounds)
        }
    }

    private fun resizeTask(taskId: Int, bounds: Rect) {
        taskManager.javaClass.getMethod("resizeTask", Int::class.java, Rect::class.java).invoke(taskManager, taskId, bounds)
    }

    @Synchronized
    override fun resize(displayId: Int, taskId: Int, bounds: Rect): Boolean = reporting("resize") {
        checkNotNull(find(displayId)) { "The car display is gone" }
        val task = tasks(displayId).firstOrNull { it.taskId == taskId } ?: return@reporting false
        place(task, bounds)
        true
    }

    @Synchronized
    override fun raiseAndResize(displayId: Int, taskId: Int, bounds: Rect): Boolean = reporting("raiseAndResize") {
        checkNotNull(find(displayId)) { "The car display is gone" }
        val task = tasks(displayId).firstOrNull { it.taskId == taskId } ?: return@reporting false
        raise(taskId)
        place(task, bounds)
        true
    }

    override fun textField(displayId: Int): Int {
        val token = Binder.clearCallingIdentity()
        return try {
            if (find(displayId) == null) ICarDisplayService.FIELD_NONE else TextFields.find(displayId)
        } catch (e: Exception) {
            ServiceLog.w(TAG, "Could not tell whether a text field is active", e)
            ICarDisplayService.FIELD_NONE
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    @Synchronized
    override fun setKeyboardOnPhone(displayId: Int, onPhone: Boolean) {
        val token = Binder.clearCallingIdentity()
        try {
            if (find(displayId) != null) setKeyboardPolicy(displayId, if (onPhone) IME_POLICY_PHONE else IME_POLICY_LOCAL)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    @Synchronized
    override fun showWheel(displayId: Int, area: Rect, picture: Bitmap) {
        if (find(displayId) != null) overlay?.showWheel(area, picture)
    }

    @Synchronized
    override fun hideWheel(displayId: Int) {
        if (find(displayId) != null) overlay?.hideWheel()
    }

    override fun isListening(packageName: String): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            shell.getSystemService(AppOpsManager::class.java).isOpActive(AppOpsManager.OPSTR_RECORD_AUDIO, shell.packageManager.getPackageUid(packageName, 0), packageName)
        } catch (e: Exception) {
            ServiceLog.w(TAG, "Could not tell whether $packageName listens", e)
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun startAssistant(
        displayId: Int, packageName: String, className: String, action: String, listener: String, bounds: Rect, screenshot: Boolean
    ): Boolean = reporting("startAssistant") {
        checkNotNull(find(displayId)) { "The car display is gone" }
        playerWatch.start()
        when {
            action.isNotEmpty() -> startOtherAssistant(displayId, ComponentName(packageName, className), action, listener, bounds)
            screenshot -> startAssistant(displayId, packageName, className, listener, bounds)
            else -> assistScreenshot.without { startAssistant(displayId, packageName, className, listener, bounds) }
        }
    }

    /** One that is not the phone's own. It can be told where to open, but may still choose the phone. */
    private fun startOtherAssistant(displayId: Int, activity: ComponentName, action: String, listener: String, bounds: Rect): Boolean {
        val token = Binder.clearCallingIdentity()
        try {
            val already = (tasks(Display.DEFAULT_DISPLAY) + tasks(displayId)).map { it.taskId }
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).setLaunchBounds(bounds).toBundle()
            val result = startActivity(Intent(action).setComponent(activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
            ServiceLog.i(TAG, "Asked ${activity.flattenToShortString()} to listen on $displayId: $result")
            if (result < 0) return false
            // The same app may be open as an ordinary one too, which has to stay where it is.
            fun List<ActivityManager.RunningTaskInfo>.listening() =
                firstOrNull { it.component?.packageName == activity.packageName && (it.taskId !in already || it.component == activity) }
            var seen = 0
            repeat(ASSISTANT_CHECKS) {
                Thread.sleep(ASSISTANT_CHECK_MS)
                // Bixby shows its bar on the phone, whatever it is told.
                if (seen == 0 && it % ASSISTANT_SETTLED == 0 && isListening(listener)) return true
                val onPhone = tasks(Display.DEFAULT_DISPLAY).listening()
                val task = onPhone ?: tasks(displayId).listening()
                // Some only hand over to another window at first.
                seen = if (task != null) seen + 1 else 0
                if (task != null && seen >= ASSISTANT_SETTLED) {
                    if (onPhone != null) {
                        Class.forName("android.app.IActivityTaskManager").getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java)
                            .invoke(taskService(), onPhone.taskId, displayId)
                    }
                    floatInFront(task, bounds)
                    return true
                }
            }
            return isListening(listener)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun startAssistant(displayId: Int, packageName: String, className: String, listener: String, bounds: Rect): Boolean {
        val token = Binder.clearCallingIdentity()
        try {
            val already = tasks(Display.DEFAULT_DISPLAY).filter { it.topActivity?.packageName == packageName }.map { it.taskId }
            val systemAssist = launchSystemAssist()
            val launched = systemAssist ||
                (className.isNotEmpty() && startActivity(
                    Intent(Intent.ACTION_VOICE_COMMAND).setComponent(ComponentName(packageName, className)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
                ) >= 0)
            if (!launched) return false
            if (showOnCar(displayId, packageName, className, bounds, already)) {
                ServiceLog.i(TAG, "$packageName opened a window")
                return true
            }
            // VoiceInteractionSession can listen and reply without creating a separate Activity task.
            val listens = isListening(listener)
            ServiceLog.i(TAG, "$packageName opened no window, listens: $listens")
            if (listens || !systemAssist) return systemAssist
            // Android says the request went out, but nothing came of it. Ask the app itself.
            val again = startActivity(
                Intent(VOICE_ASSIST).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            )
            val shown = again >= 0 && showOnCar(displayId, packageName, className, bounds, already)
            ServiceLog.i(TAG, "Asked $packageName directly: $again, window: $shown, listens: ${isListening(listener)}")
            return true
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /** Waits for the assistant's window and puts it on the car display. False if none comes. */
    private fun showOnCar(displayId: Int, packageName: String, className: String, bounds: Rect, already: List<Int>): Boolean {
        val move = Class.forName("android.app.IActivityTaskManager").getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java)
        repeat(ASSISTANT_CHECKS) {
            Thread.sleep(ASSISTANT_CHECK_MS)
            val phoneTasks = tasks(Display.DEFAULT_DISPLAY)
            val onPhone = phoneTasks.firstOrNull {
                it.component?.packageName == packageName && it.component?.className != className && it.taskId !in already
            } ?: phoneTasks.firstOrNull()?.takeIf {
                it.component?.packageName == packageName && it.component?.className != className &&
                    it.component?.className?.contains("Floaty", ignoreCase = true) == true
            }
            if (onPhone != null) {
                move.invoke(taskService(), onPhone.taskId, displayId)
                floatInFront(onPhone, bounds)
                return true
            }
            val onCar = findTask(displayId, packageName, null)
            // The activity started above only hands over to the assistant's real window.
            if (onCar != null && onCar.component?.className != className) {
                floatInFront(onCar, bounds)
                return true
            }
        }
        return false
    }

    /**
     * Triggers the system assistant in voice-listening mode (as a power/home button long-press does),
     * which works without a Bluetooth headset connected — unlike ACTION_VOICE_COMMAND on Google's
     * HandsFreeActivity, which exits immediately when no BT headset is attached.
     */
    private fun launchSystemAssist(): Boolean = try {
        val searchManager = shell.getSystemService(android.app.SearchManager::class.java)
        val args = android.os.Bundle().apply {
            // 6 = INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS (opens Gemini listening immediately)
            putInt("invocation_type", 6)
        }
        android.app.SearchManager::class.java.getMethod("launchAssist", android.os.Bundle::class.java)
            .invoke(searchManager, args)
        ServiceLog.i(TAG, "Triggered system assistant via SearchManager.launchAssist")
        true
    } catch (e: Exception) {
        val cause = (e as? InvocationTargetException)?.targetException ?: e
        ServiceLog.w(TAG, "SearchManager.launchAssist unavailable, falling back to VOICE_COMMAND: $cause")
        false
    }

    private fun raise(taskId: Int) {
        Class.forName("android.app.IActivityTaskManager").getMethod("setFocusedTask", Int::class.java).invoke(taskService(), taskId)
    }

    /**
     * Gives a full-screen window bounds and puts it in front. Android keeps windows with bounds of
     * their own above full-screen ones, so nothing less brings such a window to the front.
     */
    private fun floatInFront(task: ActivityManager.RunningTaskInfo, bounds: Rect) =
        changeWindows(listOf(WindowChange(task, windowMode, bounds, toTop = true)))

    /** A null [mode] stays as it is. */
    private class WindowChange(val task: ActivityManager.RunningTaskInfo, val mode: Int?, val bounds: Rect, val toTop: Boolean)

    /** @param animated lets Android's window manager move the pictures too, which it needs for a new place on the same display */
    private fun changeWindows(changes: List<WindowChange>, animated: Boolean = false) {
        val transaction = Class.forName("android.window.WindowContainerTransaction")
        val token = Class.forName("android.window.WindowContainerToken")
        val change = transaction.getConstructor().newInstance()
        for (it in changes) {
            val window = it.task.javaClass.getMethod("getToken").invoke(it.task)
            if (it.mode != null) transaction.getMethod("setWindowingMode", token, Int::class.java).invoke(change, window, it.mode)
            transaction.getMethod("setBounds", token, Rect::class.java).invoke(change, window, it.bounds)
            if (it.toTop) transaction.getMethod("reorder", token, Boolean::class.java).invoke(change, window, true)
        }
        val organizer = Class.forName("android.window.WindowOrganizer")
        val instance = organizer.getConstructor().newInstance()
        if (animated) organizer.getMethod("startNewTransition", Int::class.java, transaction).invoke(instance, TRANSIT_CHANGE, change)
        else organizer.getMethod("applyTransaction", transaction).invoke(instance, change)
    }

    private fun taskService(): Any? = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)

    override fun focus(displayId: Int, taskId: Int): Boolean = reporting("focus") {
        if (tasks(displayId).none { it.taskId == taskId }) return@reporting false
        raise(taskId)
        true
    }

    /** Tasks on a display, topmost first. */
    @Suppress("UNCHECKED_CAST")
    private fun tasks(displayId: Int, visibleOnly: Boolean = true, limit: Int = MAX_TASKS): List<ActivityManager.RunningTaskInfo> {
        val flag = Boolean::class.java
        return try {
            taskManager.javaClass.getMethod("getTasks", Int::class.java, flag, flag, Int::class.java)
                .invoke(taskManager, limit, visibleOnly, false, displayId) as List<ActivityManager.RunningTaskInfo>
        } catch (e: NoSuchMethodException) { // Android 12 and 13 cannot ask for one display
            val all = taskManager.javaClass.getMethod("getTasks", Int::class.java, flag, flag)
                .invoke(taskManager, limit * 4, visibleOnly, false) as List<ActivityManager.RunningTaskInfo>
            all.filter { it.javaClass.getField("displayId").getInt(it) == displayId }
        }
    }

    /**
     * Apps get their media services set up as they start; a process started by the shell does not
     * and has to do it itself. Null if that fails, which only costs the music controls.
     */
    private fun connectToMedia(): MediaSessionManager? = try {
        for (name in listOf("android.media.MediaFrameworkInitializer", "android.media.MediaFrameworkPlatformInitializer")) {
            val initializer = Class.forName(name)
            if (initializer.getMethod("getMediaServiceManager").invoke(null) == null) {
                val services = Class.forName("android.media.MediaServiceManager")
                initializer.getMethod("setMediaServiceManager", services).invoke(null, services.getConstructor().newInstance())
            }
        }
        shell.getSystemService(MediaSessionManager::class.java)
    } catch (e: Exception) {
        ServiceLog.w(TAG, "Music controls are unavailable", e)
        null
    }

    override fun mediaSession(): MediaSession.Token? = reporting("mediaSession") {
        val sessions = mediaManager?.getActiveSessions(null).orEmpty()
        (sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull())?.sessionToken
    }

    override fun openAudioCapture(channel: Int, sampleRate: Int, channels: Int): ParcelFileDescriptor =
        reporting("openAudioCapture") { audioBridge.openCapture(channel, sampleRate, channels) }

    override fun closeAudioCapture(channel: Int) =
        reporting("closeAudioCapture") { audioBridge.closeCapture(channel) }

    override fun openMicInjection(uid: Int, sampleRate: Int, channels: Int): ParcelFileDescriptor =
        reporting("openMicInjection") { audioBridge.openMicInjection(uid, sampleRate, channels) }

    override fun closeMicInjection() =
        reporting("closeMicInjection") { audioBridge.closeMicInjection() }

    override fun canCarryCall(): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            callAudio.canCarry()
        } catch (e: Exception) { // then it stays on the phone, which always works
            ServiceLog.w(TAG, "Could not tell whether the call may go to the car", e)
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun setPhoneSilent(silent: Boolean) = reporting("setPhoneSilent") { audioBridge.setPhoneSilent(silent) }

    override fun followCalls(allowed: Boolean): Boolean {
        val token = Binder.clearCallingIdentity()
        return try {
            val uid = shell.packageManager.getPackageUid(base.packageName, 0) // never for another app
            AppOpsManager::class.java.getMethod("setMode", String::class.java, Int::class.java, String::class.java, Int::class.java)
                .invoke(shell.getSystemService(AppOpsManager::class.java), OP_MANAGE_ONGOING_CALLS, uid, base.packageName, if (allowed) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_DEFAULT)
            ServiceLog.i(TAG, if (allowed) "The app may follow calls" else "The app may no longer follow calls")
            true
        } catch (e: Exception) { // then calls only have sound in the car
            ServiceLog.w(TAG, "Could not change whether the app may follow calls", e)
            false
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun testCall(): Int = reporting("testCall") {
        val token = Binder.clearCallingIdentity()
        try {
            callTest.run()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    override fun setLogSink(sink: ICarLogSink?) = ServiceLog.attach(sink)

    override fun bluetoothAddress(): String? = reporting("bluetoothAddress") {
        val secure = runCatching {
            android.provider.Settings.Secure.getString(shell.contentResolver, "bluetooth_address")
        }.getOrNull()?.trim()?.uppercase()
        if (isRealMac(secure)) return@reporting secure

        val proc = runCatching {
            Runtime.getRuntime().exec(arrayOf("dumpsys", "bluetooth_manager"))
        }.getOrNull() ?: return@reporting null
        try {
            val out = proc.inputStream.bufferedReader().use { reader ->
                var found: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    val match = BT_ADDRESS_REGEX.find(line)
                    if (match != null) {
                        val candidate = match.groupValues[1].uppercase()
                        if (isRealMac(candidate)) {
                            found = candidate
                            break
                        }
                    }
                }
                found
            }
            out
        } finally {
            runCatching { proc.destroy() }
        }
    }

    private fun isRealMac(value: String?): Boolean =
        value != null &&
            MAC_EXACT_REGEX.matches(value) &&
            value != "02:00:00:00:00:00" &&
            value != "00:00:00:00:00:00"

    override fun destroy() {
        synchronized(this) { release() }
        audioBridge.closeAll()
        exitProcess(0)
    }

    /** Binder only carries a few exception types; anything else would reach the app as a silent default. */
    private inline fun <T> reporting(what: String, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        val cause = (e as? InvocationTargetException)?.targetException ?: e
        ServiceLog.e(TAG, "$what failed", cause)
        throw IllegalStateException("$what failed: $cause")
    }

    private fun flags(): Int {
        var flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or SUPPORTS_TOUCH or DESTROY_CONTENT_ON_REMOVAL
        if (Build.VERSION.SDK_INT >= 33) {
            // Its own display group and "always unlocked" keep apps running there while the phone is locked or off.
            flags = flags or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
        }
        if (Build.VERSION.SDK_INT >= 34) flags = flags or OWN_FOCUS
        return flags
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL_PACKAGE
        override fun getOpPackageName() = SHELL_PACKAGE
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PACKAGE).build()
    }

    private companion object {
        const val TAG = "CarDisplayService"
        const val VOICE_ASSIST = "android.intent.action.VOICE_ASSIST"
        const val SHELL_PACKAGE = "com.android.shell"
        const val USER_CURRENT = -2
        const val TRANSIT_CHANGE = 6
        const val WINDOWING_MODE_UNDEFINED = 0
        const val WINDOWING_MODE_FREEFORM = 5
        const val WINDOWING_MODE_MULTI_WINDOW = 6
        const val INJECT_ASYNC = 0
        const val MAX_TASKS = 16
        /** An app the user left open hours ago still counts. */
        const val MAX_PHONE_TASKS = 200
        const val ASSISTANT_CHECKS = 40
        const val ASSISTANT_CHECK_MS = 75L
        const val ASSISTANT_SETTLED = 4
        const val IME_POLICY_LOCAL = 0
        const val IME_POLICY_PHONE = 1
        const val OP_MANAGE_ONGOING_CALLS = "android:manage_ongoing_calls"
        val CALL_MODES = setOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)

        // DisplayManager flags that are not public API.
        const val SUPPORTS_TOUCH = 1 shl 6
        const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        const val TRUSTED = 1 shl 10
        const val OWN_DISPLAY_GROUP = 1 shl 11
        const val ALWAYS_UNLOCKED = 1 shl 12
        const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
        const val OWN_FOCUS = 1 shl 14
        val MAC_EXACT_REGEX = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")
        val BT_ADDRESS_REGEX = Regex("(?i)\\baddress\\s*:\\s*([0-9a-f]{2}(?::[0-9a-f]{2}){5})")
    }
}
