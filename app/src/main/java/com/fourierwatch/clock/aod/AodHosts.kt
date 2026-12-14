package com.fourierwatch.clock.aod

import android.content.Context
import android.os.Build
import java.util.Locale

/**
 * One ROM family's always-on-display host.
 *
 * [activitySurface], [dreamSurface] and [windowSurface] describe how the host
 * draws the AOD: as an Activity (ColorOS and legacy OxygenOS), as an
 * [android.service.dreams.DreamService] (the doze-style implementations used
 * by MagicOS, HyperOS and One UI), or as an AOD scene inside SystemUI's own
 * view tree (ColorOS 16/17, where the AOD surface moved out of the dedicated
 * AOD app). A host may expose more than one surface; the one the ROM actually
 * uses draws and the others stay dormant.
 *
 * The dream path attaches only to doze dreams (the framework starts the AOD
 * dream with `canDoze` set; screensavers and Settings previews are not),
 * falling back to the keyguard when the start flags cannot be read. The
 * Activity path attaches only while the display is non-interactive and never
 * on the framework's own DreamActivity wrapper. The window path hooks the
 * OPlus AOD scene's own show callbacks and adds the face into that layout;
 * the dream path is only its fallback when the OPlus AOD classes are absent.
 * None of them runs on settings, preview or picker screens.
 *
 * [oplusOnly] hosts exist only to cover the OPlus SystemUI surface; they are
 * hidden from the settings page and skipped at attach time on other brands.
 */
data class AodHost(
    val packageName: String,
    val family: String,
    val activitySurface: Boolean,
    val dreamSurface: Boolean,
    val windowSurface: Boolean = false,
    val oplusOnly: Boolean = false,
)

/**
 * The AOD hosts the module knows how to inject into, most specific first.
 *
 * The list drives both the LSPosed scope (scope.list must name the same
 * packages) and the 息屏 page's host readout. AOSP's own doze is not listed:
 * SystemUI's `DozeService` calls `setWindowless(true)`, so a DreamService hook
 * never gets a window to draw into. A ROM that is not listed is not broken by
 * the module: its process simply never loads it.
 *
 * ColorOS 16/17 moved the AOD and lock-screen media surfaces into SystemUI
 * (and its plugin APKs), so the dedicated AOD app is no longer guaranteed to
 * draw the clock. Both packages are scoped on OPlus devices: the AOD app keeps
 * the legacy Activity path, SystemUI covers the window path. On other brands
 * the SystemUI entry is hidden and never attaches.
 */
object AodHosts {

    val all: List<AodHost> = listOf(
        AodHost(
            packageName = "com.oplus.aod",
            family = "ColorOS",
            activitySurface = true,
            dreamSurface = true,
        ),
        AodHost(
            packageName = "com.oneplus.aod",
            family = "OxygenOS",
            activitySurface = true,
            dreamSurface = true,
        ),
        AodHost(
            packageName = "com.hihonor.aod",
            family = "MagicOS",
            activitySurface = true,
            dreamSurface = true,
        ),
        AodHost(
            packageName = "com.miui.aod",
            family = "HyperOS",
            activitySurface = true,
            dreamSurface = true,
        ),
        AodHost(
            packageName = "com.samsung.android.app.aodservice",
            family = "One UI",
            activitySurface = true,
            dreamSurface = true,
        ),
        AodHost(
            packageName = "com.android.systemui",
            family = "SystemUI",
            activitySurface = false,
            dreamSurface = true,
            windowSurface = true,
            oplusOnly = true,
        ),
    )

    fun forPackage(packageName: String): AodHost? =
        all.firstOrNull { it.packageName == packageName }

    /** The first host installed on this device, or null when none is known. */
    fun installed(context: Context): AodHost? = installedAll(context).firstOrNull()

    /**
     * Every host installed on this device that can draw here. OPlus-only hosts
     * are left out elsewhere so the 息屏 page never sends an AOSP user to scope
     * SystemUI for a surface the module cannot use.
     */
    fun installedAll(context: Context): List<AodHost> {
        val oplus = isOplus(context)
        return all.filter { host ->
            if (host.oplusOnly && !oplus) return@filter false
            runCatching { context.packageManager.getPackageInfo(host.packageName, 0) }.isSuccess
        }
    }

    /** True on OPPO/OnePlus/realme builds, where SystemUI hosts the AOD surface. */
    fun isOplus(context: Context): Boolean {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER + " " + Build.DISPLAY)
            .lowercase(Locale.ROOT)
        if (listOf("oplus", "oppo", "oneplus", "realme").any { brand.contains(it) }) return true
        return listOf("com.oplus.aod", "com.oneplus.aod").any { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }
    }
}
