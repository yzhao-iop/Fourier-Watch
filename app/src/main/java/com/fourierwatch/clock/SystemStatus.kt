package com.fourierwatch.clock

import android.content.Context
import com.fourierwatch.clock.aod.AodHost
import com.fourierwatch.clock.aod.AodHosts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SystemStatus(
    val root: Boolean = false,
    val lsposed: Boolean = false,
    val aodHost: AodHost? = null,
    /** False until [detect] has run; the defaults alone are not a verdict. */
    val detected: Boolean = false,
) {
    companion object {
        suspend fun detect(context: Context): SystemStatus = withContext(Dispatchers.IO) {
            val root = RootUtils.isRooted()
            val managerInstalled = runCatching {
                context.packageManager.getPackageInfo("org.lsposed.manager", 0)
            }.isSuccess
            val lsposedDaemon = root && RootUtils.exec(
                "ls /data/adb/lspd >/dev/null 2>&1 && echo yes",
            )?.contains("yes") == true
            SystemStatus(
                root = root,
                lsposed = managerInstalled || lsposedDaemon,
                aodHost = AodHosts.installed(context),
                detected = true,
            )
        }
    }
}
