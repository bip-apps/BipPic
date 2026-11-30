package app.bippic

import android.content.Context

/** Version shown in Settings (from the installed package, so no BuildConfig is needed). */
object BuildConfigInfo {
    fun versionName(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} · build ${info.longVersionCode}"
    }.getOrDefault("?")
}
