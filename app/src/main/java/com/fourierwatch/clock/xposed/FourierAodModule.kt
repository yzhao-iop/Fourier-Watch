package com.fourierwatch.clock.xposed

import android.app.Activity
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.dreams.DreamService
import android.util.Log
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import com.fourierwatch.clock.FourierClockView
import com.fourierwatch.clock.aod.AodHost
import com.fourierwatch.clock.aod.AodHosts
import com.fourierwatch.clock.aod.AodStatus
import com.fourierwatch.clock.render.FaceFonts
import com.fourierwatch.clock.settings.ClockSettings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap

/**
 * LSPosed module that replaces the system always-on display with the Fourier
 * face. [AodHosts] lists the hosts the module is scoped to and the surface
 * each one exposes:
 *
 *  - ColorOS, OxygenOS and realme UI (`com.oplus.aod`, legacy
 *    `com.oneplus.aod`): the AOD is an Activity, so the overlay follows the
 *    Activity lifecycle. It attaches only while the display is
 *    non-interactive; an AOD activity can resume a moment before the display
 *    finishes turning off, so a short retry chain waits for that.
 *  - MagicOS, HyperOS, One UI and legacy OxygenOS: the AOD is a
 *    [DreamService]; the overlay is added to the dream window from the first
 *    dream callback that has one. Only doze dreams — the ones the framework
 *    starts with `canDoze` set, never a screensaver or a Settings preview —
 *    receive the overlay; when the start flags cannot be read, the keyguard
 *    is used as a fallback. AOSP's own doze is not covered: SystemUI's
 *    DozeService is windowless, so there is no dream window to draw into.
 *  - ColorOS 16/17 SystemUI (`com.android.systemui`): the AOD scene is not a
 *    window of its own; SystemUI inflates
 *    `com.oplus.systemui.aod.aodclock.off.AodRootLayout` inside the keyguard
 *    window and shows it while dozing. The module hooks the scene's own show
 *    callbacks (`BaseRootLayout.setVisibility`, the two AOD controllers'
 *    `startShow` / `onDreamingStopped`) and adds the face as a child of that
 *    layout — the same injection point the community ColorOS 17 AOD modules
 *    use. No window is created: the face follows the AOD scene's lifetime
 *    exactly and composites above the stock clock by elevation.
 *
 * Hooks never throw into the host: everything after `proceed()` is wrapped,
 * and a ROM whose process does not fire any of these callbacks simply keeps
 * its own AOD. Settings come from the framework's remote-preferences store,
 * which the module app fills through the libxposed service; inside a hooked
 * process that store is a snapshot, so [RemotePrefsView] re-reads it
 * periodically.
 */
class FourierAodModule : XposedModule() {

    private var prefs: SharedPreferences? = null
    private var faceLogged = false
    private var aodHost: AodHost? = null

    /**
     * The process this module instance was loaded into. The SystemUI AOD scene
     * lives in the main process only; hooking a subprocess would either do
     * nothing or attach a second face, so subprocesses stay untouched.
     */
    private var processName: String? = null

    /** Class loader of the host SystemUI, used to find the OPlus AOD classes. */
    private var hostClassLoader: ClassLoader? = null

    /** Hooks are installed once; a second ready callback must not double them. */
    private var oplusHooked = false

    /**
     * Whether SystemUI's doze service last reported the AOD scene on screen.
     * `updateAodIsShow` / `hideAod` are the scene's own account of its state;
     * an AOD that is switched off never reports itself as showing.
     */
    @Volatile
    private var aodShowing = false

    /**
     * The stock AOD clock's own show flag (`AodData.mAodIsInShow`), the field
     * community ColorOS AOD modules read. It is true only while the AOD clock
     * is actually on screen, so it is false when the AOD is switched off in
     * the system settings — which the scene's visibility callbacks cannot
     * tell apart from a normal show.
     */
    @Volatile
    private var aodDataGetInstance: Method? = null
    @Volatile
    private var aodIsInShowField: Field? = null

    /**
     * Visible scene roots whose attach is waiting for the display to settle,
     * and how many turns each has waited. Weak keys so a discarded scene is
     * not held; synchronized because scene callbacks can arrive on the scene's
     * own thread.
     */
    private val aodAttachRetries: MutableMap<ViewGroup, Int> =
        Collections.synchronizedMap(WeakHashMap<ViewGroup, Int>())

    /** Whether the attached-face watch is already queued. */
    private var aodWatchPosted = false

    /**
     * AOD root layouts seen so far. The overlay is removed from them when the
     * AOD scene stops or the screen wakes; weak keys so a discarded scene is
     * not held. Main thread only, like every view operation here.
     */
    private val aodRoots: MutableSet<ViewGroup> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>()),
    )

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        processName = runCatching { param.processName }.getOrNull()
    }

    /**
     * True when this instance runs in the scoped package's main process. The
     * module is loaded into every process of a scoped package; only the main
     * one hosts the AOD scene on the SystemUI path.
     */
    private fun isMainProcess(packageName: String): Boolean =
        processName == null || processName == packageName

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        val host = AodHosts.forPackage(param.packageName) ?: return
        if (host.windowSurface && !isMainProcess(param.packageName)) {
            log(Log.INFO, TAG, "Skipping subprocess $processName")
            return
        }
        aodHost = host
        log(Log.INFO, TAG, "Loading into ${param.packageName} (${host.family})")
        prefs = RemotePrefsView {
            runCatching { getRemotePreferences(ClockSettings.PREFS) }.getOrNull()
        }
        if (host.activitySurface) hookActivitySurface()
        // The OPlus AOD classes are application classes: they can only be
        // hooked once the package's own classloader exists, which is what
        // onPackageReady signals. Dream hosts use framework classes and are
        // hooked here; the SystemUI dream path is only a fallback and runs
        // from onPackageReady as well.
        if (!host.windowSurface && host.dreamSurface) hookDreamSurface()
        reportLoaded()
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val host = AodHosts.forPackage(param.packageName) ?: return
        if (!host.windowSurface) return
        if (!param.isFirstPackage || !isMainProcess(param.packageName)) return
        if (oplusHooked) return
        oplusHooked = true
        hostClassLoader = param.classLoader
        // A reflection failure inside the installer must not abort the ready
        // callback: the DreamService fallback below is the safety net, and the
        // host must never see this throw.
        val aodHooked = runCatching { hookOplusAodSurface() }
            .onFailure { log(Log.ERROR, TAG, "ColorOS AOD hook install failed", it) }
            .getOrDefault(false)
        // ColorOS draws the AOD in SystemUI's own AOD layout; the dream hook
        // is only a fallback for builds where those classes are missing.
        // Running both would attach two faces to one scene.
        if (!aodHooked && host.dreamSurface) hookDreamSurface()
    }

    /** ColorOS-style hosts: the AOD is an Activity. */
    private fun hookActivitySurface() {
        val instrumentation = Instrumentation::class.java
        runCatching {
            hook(instrumentation.getDeclaredMethod("callActivityOnResume", Activity::class.java))
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.getArg(0) as? Activity)?.let { activity ->
                        runCatching { attachToActivity(activity) }
                            .onFailure { log(Log.ERROR, TAG, "activity attach failed", it) }
                    }
                    result
                }
        }.onFailure { log(Log.ERROR, TAG, "callActivityOnResume hook failed", it) }

        runCatching {
            hook(instrumentation.getDeclaredMethod("callActivityOnPause", Activity::class.java))
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .intercept { chain ->
                    val activity = chain.getArg(0) as? Activity
                    val result = chain.proceed()
                    if (activity != null) {
                        runCatching { detachFromActivity(activity) }
                            .onFailure { log(Log.ERROR, TAG, "activity detach failed", it) }
                    }
                    result
                }
        }.onFailure { log(Log.ERROR, TAG, "callActivityOnPause hook failed", it) }
    }

    /** Doze-style hosts: the AOD is a DreamService. */
    private fun hookDreamSurface() {
        val dream = DreamService::class.java
        // getWindow() is the one call every dream makes before it can draw,
        // and subclasses do not override it, so the base hook always fires.
        // The other callbacks cover implementations that draw before or
        // without going through getWindow(); attaching is idempotent, so the
        // first one with a window wins and later ones only re-raise the
        // overlay above content the dream added afterwards.
        //
        // onWindowCreated is private in the framework (the Android 11+
        // DreamActivity flow assigns the dream window there; before 11 the
        // dream created its window directly and getWindow still covers it).
        // getDeclaredMethod still finds it at runtime and libxposed hooks
        // private methods, so the hook installs where the method exists and
        // is skipped where it does not.
        val installed = listOf(
            hookDreamAttach(dream),
            hookDreamMethod(dream, "getWindow"),
            hookDreamMethod(dream, "setContentView", View::class.java),
            hookDreamMethod(dream, "onWindowCreated", Window::class.java),
            hookDreamMethod(dream, "onAttachedToWindow"),
            hookDreamMethod(dream, "onDreamingStarted"),
        ).count { it }
        if (installed == 0) log(Log.ERROR, TAG, "No DreamService hook could be installed")
    }

    /**
     * Records how each dream was started. The framework's private `attach`
     * receives `canDoze` — true only for the doze/AOD dream — and, on Android
     * 14+, `isPreviewMode`. That flag is the authoritative way to tell the AOD
     * apart from a screensaver or a Settings preview; the keyguard alone cannot
     * (it can lock several seconds after screen-off, while the doze dream is
     * already running). The signature differs by version — three parameters
     * through Android 13, four from Android 14 — so the method is found by
     * name and shape.
     */
    private fun hookDreamAttach(dream: Class<DreamService>): Boolean {
        val attach = dream.declaredMethods.firstOrNull { method ->
            method.name == "attach" &&
                method.parameterTypes.size >= 3 &&
                method.parameterTypes[0] == IBinder::class.java &&
                method.parameterTypes[1] == Boolean::class.javaPrimitiveType
        } ?: run {
            log(Log.DEBUG, TAG, "DreamService.attach not found")
            return false
        }
        val hasPreviewFlag = attach.parameterTypes.size == 4
        return runCatching {
            hook(attach)
                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        val service = chain.getThisObject() as? DreamService
                        if (service != null) {
                            val canDoze = chain.getArg(1) as? Boolean ?: false
                            val preview = hasPreviewFlag && chain.getArg(2) as? Boolean == true
                            synchronized(dreamFlags) {
                                dreamFlags[service] = DreamFlags(canDoze, preview)
                            }
                        }
                    }.onFailure { log(Log.ERROR, TAG, "dream attach flags failed", it) }
                    result
                }
            true
        }.getOrElse {
            log(Log.DEBUG, TAG, "DreamService.attach not hooked", it)
            false
        }
    }

    private fun hookDreamMethod(
        dream: Class<DreamService>,
        name: String,
        vararg parameters: Class<*>,
    ): Boolean = runCatching {
        hook(dream.getDeclaredMethod(name, *parameters))
            .setPriority(XposedInterface.PRIORITY_DEFAULT)
            .intercept { chain ->
                val result = chain.proceed()
                runCatching {
                    val service = chain.getThisObject() as? DreamService
                    if (service != null) {
                        // Calling getWindow() from its own hook would re-enter
                        // this interceptor; its return value is the window.
                        val window = if (name == "getWindow") {
                            result as? Window
                        } else {
                            service.window
                        }
                        attachToDream(service, window)
                    }
                }.onFailure { log(Log.ERROR, TAG, "dream attach failed", it) }
                result
            }
        true
    }.getOrElse {
        log(Log.DEBUG, TAG, "DreamService.$name not hooked", it)
        false
    }

    private fun attachToActivity(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val name = activity.javaClass.name.lowercase(Locale.ROOT)
        val excluded = if (aodHost?.packageName == COLOROS_PACKAGE) EXCLUDED else EXPERIMENTAL_EXCLUDED
        if (excluded.any { name.contains(it) }) return

        val decor = activity.window?.decorView as? ViewGroup ?: return

        // The app's own switch: when it is off, a face that is already up
        // comes down now instead of waiting for the next pause.
        val settings = loadSettings()
        if (!settings.aodEnabled) {
            activityRetries.remove(activity)
            decor.findViewWithTag<View>(OVERLAY_TAG)?.let { overlay ->
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                log(Log.INFO, TAG, "Removed overlay from ${activity.javaClass.name} (switch off)")
            }
            return
        }

        if (decor.findViewWithTag<View>(OVERLAY_TAG) != null) {
            activityRetries.remove(activity)
            return
        }

        // The old gate was `KeyguardManager.isKeyguardLocked`, which is false
        // for the whole "lock after timeout" window and false outright when no
        // secure lock is set — exactly when ColorOS still shows the AOD. The
        // power state is what the AOD actually follows: the Activity resumes
        // just before the display finishes turning off, so wait for it.
        val power = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive != false) {
            scheduleActivityRetry(activity)
            return
        }

        activityRetries.remove(activity)
        decor.addView(createOverlay(activity, settings), overlayParams())
        log(Log.INFO, TAG, "Attached overlay to ${activity.javaClass.name}")
    }

    /**
     * Retries a resumed AOD activity until the display reports non-interactive.
     * Bounded, so a preview screen that stays interactive is left alone; the
     * counter resets when the activity pauses or the overlay attaches.
     */
    private fun scheduleActivityRetry(activity: Activity) {
        val attempts = synchronized(activityRetries) {
            val next = (activityRetries[activity] ?: 0) + 1
            activityRetries[activity] = next
            next
        }
        if (attempts > ACTIVITY_RETRY_LIMIT) {
            log(
                Log.DEBUG,
                TAG,
                "AOD activity ${activity.javaClass.name} stayed interactive; not attaching",
            )
            return
        }
        mainHandler.postDelayed({
            runCatching { attachToActivity(activity) }
                .onFailure { log(Log.ERROR, TAG, "activity attach retry failed", it) }
        }, ACTIVITY_RETRY_MS)
    }

    private fun attachToDream(service: DreamService, window: Window?) {
        if (window == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { runCatching { attachToDream(service, window) } }
            return
        }
        if (aodHost == null) return
        // The SystemUI surface exists only on OPPO / OnePlus / realme; on any
        // other device its dream path must not attach to a ROM's doze dream.
        if (aodHost?.oplusOnly == true && !AodHosts.isOplus(service)) return

        val decor = window.decorView as? ViewGroup ?: return

        // Same switch rule as the activity path: off means down now.
        val settings = loadSettings()
        if (!settings.aodEnabled) {
            decor.findViewWithTag<View>(OVERLAY_TAG)?.let { overlay ->
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                log(Log.INFO, TAG, "Removed overlay from dream (switch off)")
            }
            return
        }

        val existing = decor.findViewWithTag<View>(OVERLAY_TAG)
        if (existing != null) {
            // Dreams add their own content after the first callback; keep the
            // overlay above whatever they draw.
            if (decor.getChildAt(decor.childCount - 1) !== existing) {
                decor.bringChildToFront(existing)
            }
            return
        }

        val flags = synchronized(dreamFlags) { dreamFlags[service] }
        if (flags != null) {
            // attach() is the framework's own account of why this dream runs:
            // the AOD is the doze dream (canDoze), never a screensaver or a
            // preview. The keyguard is deliberately not consulted — it can
            // lock seconds after the doze dream has already started.
            if (!flags.canDoze || flags.preview) return
        } else {
            // The attach hook is unavailable (an unusual framework): fall back
            // to the keyguard. Locking can lag screen-off by the "lock after
            // timeout" setting (up to 30 minutes), so keep sampling for as long
            // as the dream window lives instead of giving up after a fixed
            // count; the window liveness check ends the chain with the dream.
            // Only one chain is kept per dream.
            val keyguard = service.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (keyguard?.isKeyguardLocked != true) {
                if (dreamRetries.add(service)) {
                    mainHandler.postDelayed({
                        dreamRetries.remove(service)
                        runCatching {
                            if (decor.isAttachedToWindow) attachToDream(service, window)
                        }
                    }, DREAM_RETRY_MS)
                }
                return
            }
        }

        decor.addView(createOverlay(service, settings), overlayParams())
        log(Log.INFO, TAG, "Attached overlay to dream ${service.javaClass.name}")
    }

    /**
     * ColorOS 16/17 SystemUI: the AOD is a scene inside SystemUI's own view
     * tree, not a window of its own. SystemUI inflates
     * `com.oplus.systemui.aod.aodclock.off.AodRootLayout` and shows it while
     * dozing; the community ColorOS 17 AOD modules inject at exactly these
     * callbacks, so the module does the same instead of creating a window:
     *
     *  - `BaseRootLayout.setVisibility(VISIBLE)` when the scene is shown;
     *  - `BaseAodController.startShow` and
     *    `BaseAodClockLayoutController.startShow` when a controller starts
     *    it; `getRootLayout()` returns the root;
     *  - `onDreamingStopped` when the scene ends.
     *
     * The face becomes a child of the AOD layout (or of its black mask when
     * that is showing, so the mask cannot cover it), with a high elevation so
     * it stays above the stock clock regardless of child order.
     */
    private fun hookOplusAodSurface(): Boolean {
        val loader = hostClassLoader ?: javaClass.classLoader
        val rootClass = runCatching { Class.forName(OPLUS_AOD_ROOT, false, loader) }.getOrNull()
        if (rootClass == null) {
            log(Log.WARN, TAG, "AOD root class not found: $OPLUS_AOD_ROOT")
            return false
        }
        val baseRoot = runCatching { Class.forName(OPLUS_AOD_BASE_ROOT, false, loader) }.getOrNull()
        var installed = 0

        if (baseRoot != null) {
            val visibilityMethods = runCatching {
                baseRoot.declaredMethods.filter { method ->
                    method.name == "setVisibility" &&
                        method.parameterTypes.size == 1 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        !Modifier.isAbstract(method.modifiers)
                }
            }.getOrElse {
                log(Log.WARN, TAG, "BaseRootLayout methods unavailable", it)
                emptyList()
            }
            visibilityMethods
                .forEach { method ->
                    installed += runCatching {
                        hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .intercept { chain ->
                                val result = chain.proceed()
                                runCatching {
                                    val root = chain.getThisObject() as? ViewGroup
                                        ?: return@runCatching
                                    if (!rootClass.isInstance(root)) return@runCatching
                                    if (chain.getArg(0) as? Int == View.VISIBLE) {
                                        scheduleAodAttach(root)
                                    } else {
                                        mainHandler.post {
                                            runCatching { detachAodOverlay(root) }
                                        }
                                    }
                                }.onFailure {
                                    log(Log.ERROR, TAG, "AOD visibility hook failed", it)
                                }
                                result
                            }
                        1
                    }.onFailure {
                        log(Log.WARN, TAG, "BaseRootLayout.setVisibility hook failed", it)
                    }.getOrDefault(0)
                }
        } else {
            log(Log.DEBUG, TAG, "AOD root class not found: $OPLUS_AOD_BASE_ROOT")
        }

        for (name in listOf(OPLUS_AOD_CONTROLLER, OPLUS_AOD_CLOCK_CONTROLLER)) {
            val controller = runCatching { Class.forName(name, false, loader) }.getOrNull()
            if (controller == null) {
                log(Log.DEBUG, TAG, "AOD controller not found: $name")
                continue
            }
            val methods = runCatching { controller.declaredMethods.toList() }
                .getOrElse {
                    log(Log.WARN, TAG, "AOD controller methods unavailable: $name", it)
                    emptyList()
                }
            methods
                .filter { it.name == "startShow" && !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    installed += runCatching {
                        hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .intercept { chain ->
                                val result = chain.proceed()
                                runCatching {
                                    val root = callRootLayout(chain.getThisObject(), rootClass)
                                        ?: return@runCatching
                                    scheduleAodAttach(root)
                                }.onFailure {
                                    log(Log.ERROR, TAG, "AOD startShow hook failed", it)
                                }
                                result
                            }
                        1
                    }.onFailure {
                        log(Log.WARN, TAG, "Hook failed: ${controller.name}.startShow", it)
                    }.getOrDefault(0)
                }
            methods
                .filter { it.name == "onDreamingStopped" && !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    installed += runCatching {
                        hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .intercept { chain ->
                                // View work is posted, never run inside the
                                // hook: the scene tears down around this call.
                                mainHandler.post {
                                    runCatching { detachAllAodOverlays() }
                                        .onFailure {
                                            log(Log.ERROR, TAG, "AOD stop detach failed", it)
                                        }
                                }
                                chain.proceed()
                            }
                        1
                    }.onFailure {
                        log(Log.WARN, TAG, "Hook failed: ${controller.name}.onDreamingStopped", it)
                    }.getOrDefault(0)
                }
        }

        // The stock clock's own hide/show callbacks. `hideClock` runs when the
        // scene starts leaving (wake, energy-saving timeout), before the root
        // toggles visibility, but it also fires for transient hides while the
        // AOD stays up. The stock flag tells the two apart — AodNotify's
        // onClockHidden makes the same check — and `hideAod`, the screen-on
        // receiver and the keyguard hook still remove the face on wake.
        val clockClass = runCatching { Class.forName(OPLUS_AOD_CLOCK, false, loader) }.getOrNull()
        if (clockClass != null) {
            val clockMethods = runCatching { clockClass.declaredMethods.toList() }
                .getOrElse {
                    log(Log.WARN, TAG, "AOD clock methods unavailable", it)
                    emptyList()
                }
            if (debugTuning()) {
                log(Log.INFO, TAG, "AodClockLayout methods: " +
                    clockMethods.joinToString { it.name })
            }
            clockMethods
                .filter { !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    when (method.name) {
                        "hideClock" -> installed += runCatching {
                            hook(method)
                                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                                .intercept { chain ->
                                    val result = chain.proceed()
                                    // Read the flag after the hide, as
                                    // AodNotify's onClockHidden does: a
                                    // transient hide keeps it true; only a
                                    // real teardown clears it. When the flag
                                    // is unavailable the wake signals still
                                    // take the face down.
                                    if (stockAodShowing() == false) detachSoon()
                                    result
                                }
                            1
                        }.onFailure {
                            log(Log.WARN, TAG, "Hook failed: AodClockLayout.hideClock", it)
                        }.getOrDefault(0)
                        "showClock" -> installed += runCatching {
                            hook(method)
                                .setPriority(XposedInterface.PRIORITY_DEFAULT)
                                .intercept { chain ->
                                    val result = chain.proceed()
                                    runCatching {
                                        val clock = chain.getThisObject() as? View
                                        val root = aodRootOf(clock, rootClass)
                                            ?: synchronized(aodRoots) { aodRoots.firstOrNull() }
                                        if (root != null) scheduleAodAttach(root)
                                    }.onFailure {
                                        log(Log.ERROR, TAG, "AodClockLayout.showClock failed", it)
                                    }
                                    result
                                }
                            1
                        }.onFailure {
                            log(Log.WARN, TAG, "Hook failed: AodClockLayout.showClock", it)
                        }.getOrDefault(0)
                    }
                }
        } else {
            log(Log.DEBUG, TAG, "AOD clock class not found: $OPLUS_AOD_CLOCK")
        }

        // SystemUI's doze service owns the scene: it starts and hides it and
        // reports whether it is on screen. `hideAod` runs at the start of the
        // wake animation, so the face leaves before the lock screen animates
        // in; `updateAodIsShow` is the scene's authoritative on/off account.
        // These are the callbacks the community ColorOS AOD modules hook.
        val dozeService = runCatching {
            Class.forName(OPLUS_DOZE_SERVICE, false, loader)
        }.getOrNull()
        if (dozeService != null) {
            val dozeMethods = runCatching { dozeService.declaredMethods.toList() }
                .getOrElse {
                    log(Log.WARN, TAG, "Doze service methods unavailable", it)
                    emptyList()
                }
            if (debugTuning()) {
                log(Log.INFO, TAG, "OplusDozeServiceEx methods: " +
                    dozeMethods.joinToString { it.name })
            }
            dozeMethods
                .filter { !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    when (method.name) {
                        "updateAodIsShow" -> installed += hookDozeSignal(method) { showing ->
                            // A build whose method takes no flag reports the
                            // state through the stock clock's own field.
                            val on = showing ?: stockAodShowing()
                            if (on == true) {
                                aodShowing = true
                                attachToTrackedRoot()
                            } else if (on == false) {
                                aodShowing = false
                                detachSoon()
                            }
                        }
                        "hideAod" -> installed += hookDozeSignal(method) { _ ->
                            aodShowing = false
                            detachSoon()
                        }
                        "startShow" -> installed += hookDozeSignal(method) { showing ->
                            // Where the method takes a flag, false is not a
                            // show; the scene's visibility hook covers that.
                            if (showing != false) {
                                aodShowing = true
                                attachToTrackedRoot()
                            }
                        }
                        "onDreamingStarted" -> installed += hookDozeSignal(method) { started ->
                            // The framework's no-arg onDreamingStarted passes
                            // no flag (null): only an explicit false is a stop.
                            if (started != false) {
                                aodShowing = true
                                attachToTrackedRoot()
                            }
                        }
                        "onDreamingStopped" -> installed += hookDozeSignal(method) { _ ->
                            aodShowing = false
                            detachSoon()
                        }
                    }
                }
        } else {
            log(Log.DEBUG, TAG, "Doze service not found: $OPLUS_DOZE_SERVICE")
        }

        // The stock clock's own show flag: `AodData.getInstance(ctx)` holds
        // `mAodIsInShow`, true only while the AOD clock is on screen. The
        // scene is inflated for the screen-off transition even when the AOD
        // is off in the system settings; this flag is what tells the two
        // apart, so the overlay is gated on it.
        val aodData = runCatching {
            Class.forName(OPLUS_AOD_DATA, false, loader)
        }.getOrNull()
        if (aodData != null) {
            aodDataGetInstance = runCatching {
                aodData.getMethod("getInstance", Context::class.java).apply { isAccessible = true }
            }.getOrNull()
            aodIsInShowField = findAodIsInShowField(aodData)
            // Always logged: whether the gate that keeps the face off a
            // disabled AOD is actually armed is the first thing to check.
            log(
                Log.INFO,
                TAG,
                "AodData flag: ${aodIsInShowField?.name ?: "not found"}, " +
                    "getInstance=${aodDataGetInstance != null}",
            )
        } else {
            log(Log.DEBUG, TAG, "AodData not found: $OPLUS_AOD_DATA")
        }

        // The keyguard's exit callback ends the unlock animation. Detaching
        // first keeps the face out of its last frame on fingerprint unlock.
        val keyguardMediator = runCatching {
            Class.forName(SYSTEMUI_KEYGUARD_MEDIATOR, false, loader)
        }.getOrNull()
        if (keyguardMediator != null) {
            runCatching { keyguardMediator.declaredMethods.toList() }
                .getOrElse {
                    log(Log.WARN, TAG, "Keyguard mediator methods unavailable", it)
                    emptyList()
                }
                .filter {
                    it.name == "onKeyguardExitFinished" && !Modifier.isAbstract(it.modifiers)
                }
                .forEach { method ->
                    installed += runCatching {
                        hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .intercept { chain ->
                                aodShowing = false
                                detachNow()
                                chain.proceed()
                            }
                        1
                    }.onFailure {
                        log(
                            Log.WARN,
                            TAG,
                            "Hook failed: KeyguardViewMediator.onKeyguardExitFinished",
                            it,
                        )
                    }.getOrDefault(0)
                }
        } else {
            log(Log.DEBUG, TAG, "Keyguard mediator not found: $SYSTEMUI_KEYGUARD_MEDIATOR")
        }

        // The scene asks the display controller for DOZE windows here; the
        // stock calls it when the AOD starts and when the screen wakes. Logging
        // the states documents the ROM's constants, and a request that leaves
        // DOZE while the device is interactive is a second, early wake signal.
        val displayUtil = runCatching {
            Class.forName(OPLUS_AOD_DISPLAY_UTIL, false, loader)
        }.getOrNull()
        if (displayUtil != null) {
            val displayMethods = runCatching { displayUtil.declaredMethods.toList() }
                .getOrElse {
                    log(Log.WARN, TAG, "AOD display util methods unavailable", it)
                    emptyList()
                }
            if (debugTuning()) {
                log(Log.INFO, TAG, "AODDisplayUtil methods: " +
                    displayMethods.joinToString { it.name })
            }
            displayMethods
                .filter { it.name == "requestScreenState" && !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    installed += runCatching {
                        hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .intercept { chain ->
                                val state = chain.getArg(0) as? Int
                                log(Log.DEBUG, TAG, "requestScreenState($state)")
                                if (state != null && state != AOD_DISPLAY_STATE_DOZE &&
                                    isInteractive()
                                ) {
                                    aodShowing = false
                                    detachSoon()
                                }
                                chain.proceed()
                            }
                        1
                    }.onFailure {
                        log(Log.WARN, TAG, "Hook failed: AODDisplayUtil.requestScreenState", it)
                    }.getOrDefault(0)
                }
        } else {
            log(Log.DEBUG, TAG, "AOD display util not found: $OPLUS_AOD_DISPLAY_UTIL")
        }

        if (installed == 0) {
            log(Log.ERROR, TAG, "No ColorOS AOD hook could be installed")
        } else {
            log(Log.INFO, TAG, "ColorOS AOD hooks installed ($installed)")
        }
        logAodSettings()
        return installed > 0
    }

    /**
     * Logs the AOD switches this ROM exposes (debug only). The system AOD
     * setting is not read for gating — its key differs between ColorOS
     * builds — but the dump makes the key visible when a device is tested.
     */
    private fun logAodSettings() {
        if (!debugTuning()) return
        val resolver = runCatching { hostContext()?.contentResolver }.getOrNull() ?: return
        for (key in AOD_SETTING_KEYS) {
            val secure = runCatching { Settings.Secure.getInt(resolver, key) }.getOrNull()
            val system = runCatching { Settings.System.getInt(resolver, key) }.getOrNull()
            if (secure != null || system != null) {
                log(Log.INFO, TAG, "AOD setting $key: secure=$secure system=$system")
            }
        }
    }

    /**
     * Hooks one doze-service callback. The boolean argument, where the method
     * has one, is read before the call; the action runs after it, when the
     * scene has already moved to the new state. The action may run on the
     * scene's own thread, so it only touches volatiles and the thread-safe
     * helpers; [attachToTrackedRoot] hops to the main thread itself.
     */
    private inline fun hookDozeSignal(
        method: Method,
        crossinline action: (Boolean?) -> Unit,
    ): Int = runCatching {
        val booleanArg = method.parameterTypes.firstOrNull() == Boolean::class.javaPrimitiveType
        hook(method)
            .setPriority(XposedInterface.PRIORITY_DEFAULT)
            .intercept { chain ->
                val arg = if (booleanArg) chain.getArg(0) as? Boolean else null
                val result = chain.proceed()
                runCatching { action(arg) }
                    .onFailure { log(Log.ERROR, TAG, "${method.name} signal failed", it) }
                result
            }
        1
    }.onFailure {
        log(Log.WARN, TAG, "Hook failed: ${method.declaringClass.simpleName}.${method.name}", it)
    }.getOrDefault(0)

    /**
     * Finds the AOD clock's show flag on [clazz] or a superclass. The field is
     * read directly, as the community modules do; a renamed build is matched
     * by a boolean field carrying "AodIsInShow" in its name.
     */
    private fun findAodIsInShowField(clazz: Class<*>): Field? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            val fields = runCatching { current.declaredFields.toList() }
                .getOrElse { emptyList() }
            val field = fields.firstOrNull { it.name == "mAodIsInShow" }
                ?: fields.firstOrNull { candidate ->
                    !Modifier.isStatic(candidate.modifiers) &&
                        candidate.name.contains("AodIsInShow", ignoreCase = true) &&
                        (candidate.type == Boolean::class.javaPrimitiveType ||
                            candidate.type == Boolean::class.javaObjectType)
                }
            if (field != null) {
                return runCatching { field.apply { isAccessible = true } }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }

    /**
     * `getRootLayout()` on an AOD controller. The method is looked up by name
     * first and by its AOD-root return type second, so an obfuscated rename
     * still resolves.
     */
    private fun callRootLayout(controller: Any?, rootClass: Class<*>?): ViewGroup? {
        if (controller == null) return null
        val method = controller.javaClass.methods.firstOrNull {
            it.name == "getRootLayout" && it.parameterCount == 0
        } ?: controller.javaClass.methods.firstOrNull { candidate ->
            candidate.parameterCount == 0 &&
                rootClass != null &&
                rootClass.isAssignableFrom(candidate.returnType)
        }
        return runCatching {
            method?.apply { isAccessible = true }?.invoke(controller) as? ViewGroup
        }.getOrNull()
    }

    /** Attaches after the current main-thread turn: `setVisibility(VISIBLE)`
     * and `startShow` fire before the scene has laid out, and the black mask
     * only becomes visible during that pass.
     */
    private fun scheduleAodAttach(root: ViewGroup) {
        aodRoots.add(root)
        // A fresh scene callback gets a fresh settle budget: the previous
        // chain may have spent it on an earlier transition.
        aodAttachRetries.remove(root)
        mainHandler.post {
            runCatching { attachToAodRoot(root) }
                .onFailure { log(Log.ERROR, TAG, "AOD attach failed", it) }
        }
    }

    /**
     * Re-runs the attach after the display has had a turn to settle. Returns
     * true when a retry was queued; false once the retry budget is spent.
     */
    private fun retryAodAttach(root: ViewGroup): Boolean {
        val attempts = (aodAttachRetries[root] ?: 0) + 1
        if (attempts > AOD_ATTACH_RETRY_LIMIT) return false
        aodAttachRetries[root] = attempts
        mainHandler.postDelayed({
            runCatching { attachToAodRoot(root) }
                .onFailure { log(Log.ERROR, TAG, "AOD attach retry failed", it) }
        }, AOD_ATTACH_RETRY_MS)
        return true
    }

    /** Attaches to the most recent live scene root, when one has been seen. */
    private fun attachToTrackedRoot() {
        // The doze callbacks arrive on the scene's own thread; every view read
        // and the retry bookkeeping belong to the main thread.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { runCatching { attachToTrackedRoot() } }
            return
        }
        val root = synchronized(aodRoots) {
            aodRoots.firstOrNull { it.isAttachedToWindow && it.isShown }
                ?: aodRoots.firstOrNull { it.isAttachedToWindow }
                ?: aodRoots.firstOrNull()
        } ?: return
        scheduleAodAttach(root)
    }

    private fun attachToAodRoot(root: ViewGroup) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { runCatching { attachToAodRoot(root) } }
            return
        }
        if (!root.isAttachedToWindow) {
            // A scene root from an earlier AOD can stay in the tracked set; a
            // child added to a detached tree is never drawn. Wait a few turns
            // for a freshly inflated scene to reach its window, then let go.
            if (retryAodAttach(root)) return
            aodAttachRetries.remove(root)
            if (debugTuning()) {
                log(Log.DEBUG, TAG, "AOD root detached; not attaching")
            }
            return
        }
        val settings = loadSettings()
        if (!settings.aodEnabled) {
            // The app's own switch may have been turned off while the face
            // was up; never leave a stale overlay on the scene.
            detachAodOverlay(root)
            return
        }
        // One snapshot of the stock clock's flag for every gate below. It is
        // the one signal that separates a real AOD from a scene inflated for
        // the screen-off transition with the AOD switched off in Settings.
        val requireStockFlag = aodTuning().requireStockFlag
        val stockShown = stockAodShowing()
        if (requireStockFlag && stockShown == false) {
            // The stock AOD clock is not on screen: the AOD is switched off
            // in the system settings, or its energy-saving timeout hid it.
            // The scene can still be inflated for the screen-off transition;
            // give the flag a turn to catch up, then stay out.
            if (retryAodAttach(root)) return
            aodAttachRetries.remove(root)
            if (debugTuning()) {
                log(Log.DEBUG, TAG, "Stock AOD clock not showing; not attaching")
            }
            return
        }
        val state = displayState()
        when (state) {
            Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> {
                // The panel is dozing: a real AOD is on screen. Attach below.
            }
            Display.STATE_OFF -> {
                // The panel is off, so the face must not attach here. But wait
                // when the scene itself says it is on screen: the power-save
                // AOD hides the clock and turns the panel off between taps,
                // and the next tap brings it back through this same root.
                // Without the wait the face would be lost for that AOD.
                if ((stockShown == true || aodShowing) && retryAodAttach(root)) return
                aodAttachRetries.remove(root)
                if (debugTuning()) {
                    log(Log.DEBUG, TAG, "Display off; not attaching")
                }
                return
            }
            else -> {
                // STATE_ON during the screen-off animation, or a state this
                // build does not report: retry through the transition instead
                // of dropping the only attach trigger the scene gives us.
                // After the budget, attach only when the scene reports an AOD
                // and the screen is not interactive; a disabled AOD leaves
                // the panel ON or OFF, never in DOZE.
                if (retryAodAttach(root)) return
                if (isInteractive() || (stockShown != true && !aodShowing)) {
                    aodAttachRetries.remove(root)
                    if (debugTuning()) {
                        log(Log.DEBUG, TAG, "Scene visible without an AOD show; not attaching")
                    }
                    return
                }
            }
        }
        aodAttachRetries.remove(root)
        val container = aodContainer(root)
        if (!container.isShown) {
            // The scene (or its black mask) is not on screen yet. Adding the
            // face now would not draw it, and moving a live face into a hidden
            // container would take it off the visible one.
            if (retryAodAttach(root)) return
            aodAttachRetries.remove(root)
            if (debugTuning()) {
                log(Log.DEBUG, TAG, "AOD container not shown; not attaching")
            }
            return
        }
        registerScreenReceiver(container.context)
        // One scene can move its clock between the AOD root and the black
        // mask; the face follows it instead of staying under the mask.
        val overlay = root.rootView.findViewWithTag<View>(OVERLAY_TAG)
        if (overlay != null) {
            val parent = overlay.parent as? ViewGroup
            if (parent !== container) {
                parent?.removeView(overlay)
                container.addView(overlay, overlayParams())
            } else if (container.getChildAt(container.childCount - 1) !== overlay) {
                container.bringChildToFront(overlay)
            }
            scheduleAodWatch()
            return
        }
        container.addView(createOverlay(container.context, settings), overlayParams())
        reportStatus(AodStatus.ACTION_EVENT, AodStatus.EVENT_ATTACHED, "aod root")
        log(
            Log.INFO,
            TAG,
            "Attached overlay to ${root.javaClass.name} " +
                "(display=$state, aodShowing=$aodShowing, stock=$stockShown)",
        )
        scheduleAodWatch()
    }

    /**
     * The black mask ColorOS fades the clock under in power-save AOD. When it
     * is showing, the face must be inside it, or the mask would dim it too.
     */
    private fun aodContainer(root: ViewGroup): ViewGroup {
        val id = runCatching {
            root.resources.getIdentifier(AOD_BLACK_CONTAINER, "id", SYSTEMUI_PACKAGE)
        }.getOrDefault(0)
        if (id != 0) {
            val black = root.rootView.findViewById<View>(id)
            if (black is ViewGroup && black.visibility == View.VISIBLE && black.isAttachedToWindow) {
                return black
            }
        }
        return root
    }

    private fun detachAodOverlay(root: ViewGroup) {
        val overlay = root.rootView.findViewWithTag<View>(OVERLAY_TAG) ?: return
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        log(Log.INFO, TAG, "Removed overlay from ${root.javaClass.name}")
        reportStatus(AodStatus.ACTION_EVENT, AodStatus.EVENT_DETACHED)
    }

    private fun detachAllAodOverlays() {
        val roots = synchronized(aodRoots) { aodRoots.toList() }
        var removed = false
        for (root in roots) {
            val overlay = root.rootView.findViewWithTag<View>(OVERLAY_TAG) ?: continue
            runCatching { (overlay.parent as? ViewGroup)?.removeView(overlay) }
                .onFailure { log(Log.WARN, TAG, "AOD detach failed", it) }
            removed = true
        }
        if (removed) reportStatus(AodStatus.ACTION_EVENT, AodStatus.EVENT_DETACHED)
    }

    /** Detaches on the calling thread when it is the main thread, else on the next turn. */
    private fun detachNow() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { detachAllAodOverlays() }
                .onFailure { log(Log.WARN, TAG, "AOD wake detach failed", it) }
        } else {
            detachSoon()
        }
    }

    /**
     * Pulls the face out ahead of the next queued main-thread work. On wake the
     * scene animates the lock screen in at 60/120 fps; removing the overlay
     * before that queue runs keeps the face out of the first animation frame
     * instead of one frame (or a broadcast hop) later.
     */
    private fun detachSoon() {
        mainHandler.postAtFrontOfQueue {
            runCatching { detachAllAodOverlays() }
                .onFailure { log(Log.WARN, TAG, "AOD early detach failed", it) }
        }
    }

    /**
     * While a face is attached, re-checks the app switch and the panel state.
     * The scene's own callbacks cover the normal transitions; this catches the
     * ones that do not announce — the switch turned off while the face is up,
     * or a panel that turned off without a stop callback. Either way the face
     * must not stay attached and keep the scene asking for DOZE frames.
     */
    private val aodWatch = object : Runnable {
        override fun run() {
            aodWatchPosted = false
            // A throw here (a broken prefs mirror, a scene tearing down) must
            // not stop the watch: the face would then stay attached through
            // the next wake. Keep watching and log the failure.
            val keepWatching = runCatching { aodWatchStep() }
                .onFailure { log(Log.ERROR, TAG, "AOD watch failed", it) }
                .getOrDefault(true)
            if (keepWatching) scheduleAodWatch()
        }
    }

    /** One watch tick; true while the face stays attached. */
    private fun aodWatchStep(): Boolean {
        if (!hasAttachedOverlay()) return false
        if (!loadSettings().aodEnabled) {
            log(Log.INFO, TAG, "AOD switch turned off; removing overlay")
            detachAllAodOverlays()
            return false
        }
        if (aodTuning().requireStockFlag && stockAodShowing() == false) {
            log(Log.INFO, TAG, "Stock AOD clock hidden; removing overlay")
            detachAllAodOverlays()
            return false
        }
        if (displayState() == Display.STATE_OFF) {
            // The overlay only attaches in DOZE (or a non-interactive scene
            // the doze service announced), so an OFF panel here means the
            // AOD has ended, whatever the last signal said.
            log(Log.INFO, TAG, "Display off; removing overlay")
            detachAllAodOverlays()
            return false
        }
        if (isInteractive()) {
            // The screen is awake. The wake signals normally take the face
            // down before this; this is the backstop for a missed one, and
            // the last thing that may keep a face over the lock screen.
            log(Log.INFO, TAG, "Screen awake; removing overlay")
            detachAllAodOverlays()
            return false
        }
        return true
    }

    private fun scheduleAodWatch() {
        if (aodWatchPosted) return
        aodWatchPosted = true
        mainHandler.postDelayed(aodWatch, AOD_WATCH_MS)
    }

    private fun hasAttachedOverlay(): Boolean {
        val roots = synchronized(aodRoots) { aodRoots.toList() }
        return roots.any { root ->
            runCatching { root.rootView.findViewWithTag<View>(OVERLAY_TAG) != null }
                .getOrDefault(false)
        }
    }

    /** Walks up from a scene view to the AOD root layout that contains it. */
    private fun aodRootOf(view: View?, rootClass: Class<*>): ViewGroup? {
        var current: View? = view
        while (current != null) {
            if (rootClass.isInstance(current)) return current as ViewGroup
            current = current.parent as? View
        }
        return null
    }

    private fun isInteractive(): Boolean = runCatching {
        (hostContext()?.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.isInteractive == true
    }.getOrDefault(false)

    /**
     * The current settings, or the defaults when the mirror cannot be read.
     * The remote store is cross-process and can hold a key whose type changed
     * between app versions; a failed read must never take the host down.
     */
    private fun loadSettings(): ClockSettings =
        runCatching { ClockSettings.load(prefs) }.getOrDefault(ClockSettings())

    /**
     * The default display's power state. A real AOD runs in [Display.STATE_DOZE]
     * (or DOZE_SUSPEND in power-save mode); a disabled AOD leaves the panel
     * [Display.STATE_OFF]. The state is what tells the two apart when the scene
     * is inflated for the screen-off transition anyway.
     */
    private fun displayState(): Int = runCatching {
        (hostContext()?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN
    }.getOrDefault(Display.STATE_UNKNOWN)

    /**
     * The stock AOD clock's show flag, or null when this SystemUI build does
     * not expose it. False means the AOD is not on screen: switched off in
     * the system settings, or hidden by the energy-saving timeout.
     */
    private fun stockAodShowing(): Boolean? {
        val getInstance = aodDataGetInstance ?: return null
        val field = aodIsInShowField ?: return null
        val context = hostContext() ?: return null
        return runCatching { field.get(getInstance.invoke(null, context)) as? Boolean }.getOrNull()
    }

    private var screenReceiverRegistered = false

    /**
     * Screen-on is the one event the AOD callbacks do not cover: the scene can
     * stay visible for a moment while the display wakes, and a missed
     * `onDreamingStopped` must not leave the face over the lock screen. The
     * receiver is registered on the first attach, when the scene's own Context
     * exists; `ACTION_SCREEN_ON` is a protected system broadcast, so a
     * non-exported receiver still receives it.
     */
    private fun registerScreenReceiver(context: Context) {
        if (screenReceiverRegistered) return
        val app = context.applicationContext ?: context
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
            log(Log.INFO, TAG, "Screen receiver registered")
        }.onFailure { log(Log.ERROR, TAG, "screen receiver registration failed", it) }
    }

    /**
     * Reports this host's load to the settings app. Every host reports, not
     * just SystemUI, so the 息屏 page can tell the module apart from a scope
     * that was never enabled. The broadcast needs a host Context, which may
     * not exist yet when the module is loaded into the process, so it retries.
     */
    private fun reportLoaded(attempt: Int = 0) {
        if (hostContext() == null) {
            if (attempt < CONTEXT_RETRY_LIMIT) {
                mainHandler.postDelayed({ reportLoaded(attempt + 1) }, CONTEXT_RETRY_MS)
            }
            return
        }
        reportStatus(AodStatus.ACTION_LOADED, "loaded", aodHost?.packageName.orEmpty())
    }

    /** The hooked process's Application; null while the process is still starting. */
    private fun hostContext(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

    /**
     * Tells the settings app what the module did. The remote-preferences store
     * is read-only inside a hooked process, so a package-addressed broadcast is
     * the one channel back; the 息屏 page listens while it is open.
     */
    private fun reportStatus(action: String, event: String, detail: String = "") {
        val context = hostContext() ?: return
        runCatching {
            context.sendBroadcast(
                Intent(action)
                    .setPackage(AodStatus.APP_PACKAGE)
                    .putExtra(AodStatus.EXTRA_EVENT, event)
                    .putExtra(AodStatus.EXTRA_DETAIL, detail)
                    .putExtra(AodStatus.EXTRA_WALL, System.currentTimeMillis()),
            )
        }.onFailure { log(Log.WARN, TAG, "status broadcast failed", it) }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                // Runs on the main thread; detach synchronously so the face is
                // out of the scene before the wake animation's next frame.
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    aodShowing = false
                    detachNow()
                }
            }
        }
    }

    private fun createOverlay(context: Context, settings: ClockSettings): FourierClockView {
        // On-device tuning, overridable without a rebuild:
        //   adb shell settings put global fourier_aod_frame_ms 33
        //   adb shell settings put global fourier_aod_animate 0
        //   adb shell settings put global fourier_aod_debug 1
        //   adb shell settings put global fourier_aod_require_stock_flag 0
        val tuning = aodTuning()
        return FourierClockView(context).apply {
            tag = OVERLAY_TAG
            clockStyle = settings.toStyle()
            dark = true
            // The minute is traced across the full minute. 100 ms (10 fps) is
            // smooth enough for the trace and still leaves the panel room to
            // throttle; the adb knob can change it on a device.
            animateTrace = tuning.animate
            frameDelayMs = tuning.frameMs
            traceDebugLog = tuning.debug
            followOrientation = true
            statePrefs = prefs
            faceTypeface = moduleFaceTypeface(context)
            // The overlay is a child of the system's own AOD layout (or of a
            // dream / AOD activity on other hosts). A high Z keeps it above
            // the stock clock even when that view is brought to the front
            // later: ViewGroup draws children in Z order.
            elevation = OVERLAY_ELEVATION
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** Pacing and logging knobs read from Settings.Global, for on-device testing. */
    private data class AodTuning(
        val frameMs: Long,
        val animate: Boolean,
        val debug: Boolean,
        val requireStockFlag: Boolean,
    )

    private fun aodTuning(): AodTuning {
        val resolver = runCatching { hostContext()?.contentResolver }.getOrNull()
        fun read(key: String, def: Int): Int = runCatching {
            if (resolver == null) def else Settings.Global.getInt(resolver, key, def)
        }.getOrDefault(def)
        return AodTuning(
            frameMs = read(KEY_FRAME_MS, 100).toLong().coerceIn(16L, 60_000L),
            animate = read(KEY_ANIMATE, 1) != 0,
            debug = read(KEY_DEBUG, 0) != 0,
            requireStockFlag = read(KEY_REQUIRE_STOCK_FLAG, 1) != 0,
        )
    }

    private fun debugTuning(): Boolean = aodTuning().debug

    private fun overlayParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )

    /**
     * The digit face from the module's own APK. The AOD process is a different
     * app, so its AssetManager cannot see the module's assets; the module hands
     * over its APK path and [FaceFonts] extracts the bundled TTF once. Without
     * this the face would silently fall back to the system serif.
     */
    private fun moduleFaceTypeface(context: Context): Typeface? {
        val path = runCatching { getModuleApplicationInfo().sourceDir }.getOrNull()
        val face = FaceFonts.fromApk(context, path)
        if (!faceLogged) {
            faceLogged = true
            if (face != null) {
                log(Log.INFO, TAG, "Face font loaded from $path")
            } else {
                log(Log.WARN, TAG, "Face font unavailable ($path); using the system serif")
            }
        }
        return face
    }

    private fun detachFromActivity(activity: Activity) {
        activityRetries.remove(activity)
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val overlay = decor.findViewWithTag<View>(OVERLAY_TAG) ?: return
        decor.removeView(overlay)
        log(Log.INFO, TAG, "Removed overlay from ${activity.javaClass.name}")
    }

    /** How one dream was started, as reported by the private DreamService.attach. */
    private data class DreamFlags(val canDoze: Boolean, val preview: Boolean)

    private companion object {
        const val TAG = "FourierAod"
        const val OVERLAY_TAG = "fourier_aod_overlay"
        const val COLOROS_PACKAGE = "com.oplus.aod"

        /**
         * The ColorOS 17 AOD scene, as injected by the community AOD modules.
         * `AodRootLayout` is the scene's root view; `BaseRootLayout` is its
         * base class whose `setVisibility` announces the scene; the two
         * controllers start and stop it and return the root from
         * `getRootLayout()`. All four live in SystemUI's class loader.
         */
        const val SYSTEMUI_PACKAGE = "com.android.systemui"
        const val OPLUS_AOD_ROOT = "com.oplus.systemui.aod.aodclock.off.AodRootLayout"
        const val OPLUS_AOD_BASE_ROOT = "com.oplus.systemui.aod.aodclock.off.BaseRootLayout"
        const val OPLUS_AOD_CLOCK = "com.oplus.systemui.aod.aodclock.off.AodClockLayout"
        const val OPLUS_AOD_CONTROLLER = "com.oplus.systemui.aod.controller.BaseAodController"
        const val OPLUS_AOD_CLOCK_CONTROLLER =
            "com.oplus.systemui.aod.controller.BaseAodClockLayoutController"
        const val OPLUS_AOD_DISPLAY_UTIL = "com.oplus.systemui.aod.display.AODDisplayUtil"
        const val OPLUS_AOD_DATA = "com.oplus.systemui.aod.aodclock.constant.AodData"

        /**
         * The doze service that owns the scene's lifetime, and the keyguard
         * mediator whose exit callback ends the unlock animation. Both are the
         * signals the community ColorOS AOD modules use to follow the AOD.
         */
        const val OPLUS_DOZE_SERVICE = "com.android.systemui.aod.OplusDozeServiceEx"
        const val SYSTEMUI_KEYGUARD_MEDIATOR =
            "com.android.systemui.keyguard.KeyguardViewMediator"

        /** The scene's DOZE request constant, as used by the community AOD modules. */
        const val AOD_DISPLAY_STATE_DOZE = 1

        /** Settings.Global keys for on-device AOD pacing tests. */
        const val KEY_FRAME_MS = "fourier_aod_frame_ms"
        const val KEY_ANIMATE = "fourier_aod_animate"
        const val KEY_DEBUG = "fourier_aod_debug"
        const val KEY_REQUIRE_STOCK_FLAG = "fourier_aod_require_stock_flag"

        /** AOD switch keys seen across ColorOS builds; logged, never gated on. */
        val AOD_SETTING_KEYS = listOf(
            "aod_enabled",
            "aod_enable",
            "aod_always_on",
            "doze_enabled",
            "doze_always_on",
            "aod_tap_to_show",
            "super_power_save_keep_aod",
            "aod_persist",
        )

        /** The black mask ColorOS fades the clock under in power-save AOD. */
        const val AOD_BLACK_CONTAINER = "workshop_aod_black_container"

        /** Keyguard-fallback sampling pace while the dream window is alive. */
        const val DREAM_RETRY_MS = 2_000L

        /** Activity path: how long a resumed AOD activity may stay interactive. */
        const val ACTIVITY_RETRY_MS = 500L
        const val ACTIVITY_RETRY_LIMIT = 20

        /** Scene path: how long a visible scene may wait for the panel to settle. */
        const val AOD_ATTACH_RETRY_MS = 100L
        const val AOD_ATTACH_RETRY_LIMIT = 30

        /** How often the attached-face watch re-checks the switch and the panel. */
        const val AOD_WATCH_MS = 2_000L

        /** How long to wait for the host Application before giving up on the receiver. */
        const val CONTEXT_RETRY_MS = 250L
        const val CONTEXT_RETRY_LIMIT = 40

        /** Z given to the in-window overlay so it draws last among siblings. */
        const val OVERLAY_ELEVATION = 10_000f

        /** Per-dream start flags; weak keys so finished services are not held. */
        val dreamFlags = Collections.synchronizedMap(WeakHashMap<DreamService, DreamFlags>())

        /** Dreams that already have a keyguard-fallback retry pending. */
        val dreamRetries: MutableSet<DreamService> = Collections.synchronizedSet(
            Collections.newSetFromMap(WeakHashMap<DreamService, Boolean>()),
        )

        /** Resumed AOD activities and how many retries they have used. */
        val activityRetries = Collections.synchronizedMap(WeakHashMap<Activity, Int>())

        /** ColorOS keeps the verified list. */
        val EXCLUDED = listOf(
            "settings",
            "setting",
            "guide",
            "preview",
            "permission",
            "webview",
            "browser",
            "about",
        )

        /**
         * The experimental hosts also skip pickers and informational screens
         * that may be resumed over the lock screen; none of these words occur
         * in the name of a real AOD activity. `dreamactivity` is the
         * framework's own wrapper for windowed dreams (Android 11+): it runs
         * in the host process and owns the dream window, so letting the
         * Activity path attach there would bypass the doze/preview gate above;
         * the dream path already covers doze dreams.
         */
        val EXPERIMENTAL_EXCLUDED = EXCLUDED + listOf(
            "dreamactivity",
            "picker",
            "tutorial",
            "wizard",
            "help",
            "notice",
            "dialog",
            "chooser",
        )

        val mainHandler = Handler(Looper.getMainLooper())
    }
}
