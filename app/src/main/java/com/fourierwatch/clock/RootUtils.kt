package com.fourierwatch.clock

import java.util.concurrent.TimeUnit

object RootUtils {
    fun exec(command: String, timeoutSeconds: Long = 3): String? = runCatching {
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroy()
            null
        } else {
            process.inputStream.bufferedReader().readText()
        }
    }.getOrNull()

    fun isRooted(): Boolean = exec("id")?.contains("uid=0") == true
}
