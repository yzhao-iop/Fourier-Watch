package com.fourierwatch.clock.render

import android.content.Context
import android.graphics.Typeface
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * The face's hand: Tinos Bold, the open, metric-compatible twin of Times New
 * Roman, bundled under assets/fonts (SIL Open Font License, see OFL.txt there).
 * Android ships no Times New Roman; Tinos carries the same widths and serif
 * structure, so the digits match the approved face.
 */
object FaceFonts {

    private const val ASSET = "fonts/Tinos-Bold.ttf"
    private const val TAG = "FaceFonts"

    @Volatile
    private var bold: Typeface? = null

    @Volatile
    private var fromModule: Typeface? = null

    fun bold(context: Context): Typeface {
        bold?.let { return it }
        synchronized(this) {
            bold?.let { return it }
            val loaded = load(context.applicationContext)
            bold = loaded
            return loaded
        }
    }

    /**
     * Loads the bundled face out of [apkPath], the module's own APK. The AOD
     * process runs as a different app, so its AssetManager cannot see the
     * module's assets; the TTF is extracted from the APK once into the host's
     * cache and built from that file. Returns null when the APK cannot be
     * read, and the caller falls back to [bold].
     */
    fun fromApk(context: Context, apkPath: String?): Typeface? {
        // A face loaded earlier in this process stays valid even when the
        // module cannot report its APK path again: getModuleApplicationInfo is
        // a framework call that can fail transiently, and the path only names
        // where the bytes came from.
        fromModule?.let { return it }
        if (apkPath.isNullOrBlank()) return null
        synchronized(this) {
            fromModule?.let { return it }
            val loaded = runCatching { load(context.applicationContext, apkPath) }
                .onFailure { Log.w(TAG, "could not read $ASSET from $apkPath", it) }
                .getOrNull()
            fromModule = loaded
            return loaded
        }
    }

    private fun load(context: Context, apkPath: String): Typeface? {
        val apk = File(apkPath)
        // Length and mtime identify the module build: an update changes both,
        // so a rebuilt APK is not masked by a stale cached face.
        val target = File(context.cacheDir, "face-${apk.length()}-${apk.lastModified()}.ttf")
        if (!target.exists() || target.length() == 0L) {
            if (!extract(apk, target)) return null
        }
        Typeface.Builder(target).build()?.let { return it }
        // A truncated or corrupt cache file (an interrupted copy, a full
        // disk) would fail on every attach; drop it and rebuild once from the
        // APK instead of falling back to the serif forever.
        target.delete()
        if (!extract(apk, target)) return null
        return Typeface.Builder(target).build()
    }

    /**
     * Copies the TTF out of the APK into [target]. The copy goes to a unique
     * temporary file that is fsynced and then renamed into place: a process
     * killed mid-copy cannot leave a truncated file under the final name, and
     * the module may run in several host processes at once, which must not
     * write into each other's file.
     */
    private fun extract(apk: File, target: File): Boolean {
        val temp = File.createTempFile("face-", ".tmp", target.parentFile)
        try {
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry("assets/$ASSET") ?: return false
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
            }
            return temp.renameTo(target)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun load(context: Context): Typeface = try {
        Typeface.Builder(context.assets, ASSET).build()
    } catch (error: Exception) {
        Typeface.create("serif", Typeface.BOLD)
    }
}
