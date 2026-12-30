package com.tvmusicmute.app.monitor

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.tvmusicmute.app.data.AppSettings
import com.tvmusicmute.app.data.CaptureCompatibility
import com.tvmusicmute.app.data.MediaAppInfo

/**
 * Discovers installed multimedia / TV / streaming apps and evaluates likely
 * AudioPlaybackCapture compatibility.
 */
object MediaAppDetector {

    private val knownDrmPackages = setOf(
        "com.netflix.ninja",
        "com.netflix.mediaclient",
        "com.amazon.amazonvideo.livingroom",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
        "ru.kinopoisk.tv",
        "ru.kinopoisk",
        "ru.ivi.client",
        "com.okko.tv",
        "ru.more.play",
        "com.apple.atve.androidtv.appletv",
        "com.hbo.hbonow",
        "com.wbd.stream",
        "com.spotify.tv.android",
        "com.spotify.music",
        "com.yandex.music",
        "ru.mts.music.android"
    )

    private val mediaKeywords = listOf(
        "youtube", "smarttube", "video", "media", "tv", "stream", "player",
        "vlc", "kodi", "plex", "jellyfin", "twitch", "tiktok", "music",
        "browser", "chrome", "firefox", "kino", "netflix", "spotify",
        "prime", "disney", "ivi", "okko", "rutube", "vk.tv", "mxtech", "mpv",
        "iptv", "tivimate", "televizo", "nova"
    )

    fun loadInstalledMediaApps(context: Context, settings: AppSettings): List<MediaAppInfo> {
        val pm = context.packageManager
        val selfPkg = context.packageName

        val tvPackages = queryLauncherPackages(pm, Intent.CATEGORY_LEANBACK_LAUNCHER)
        val mobilePackages = queryLauncherPackages(pm, Intent.CATEGORY_LAUNCHER)
        val allLauncherPackages = tvPackages + mobilePackages

        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val results = mutableListOf<MediaAppInfo>()

        for (appInfo in apps) {
            val pkg = appInfo.packageName
            if (pkg == selfPkg) continue
            if (pkg !in allLauncherPackages && !looksLikeMediaPackage(appInfo)) continue
            if (!isMediaCandidate(appInfo, pkg, tvPackages)) continue

            val label = try {
                pm.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                pkg
            }

            val icon = try {
                pm.getApplicationIcon(appInfo)
            } catch (_: Exception) {
                null
            }

            val compatibility = classifyCompatibility(pkg)
            val isEnabled = if (settings.monitorAllApps) {
                pkg !in settings.excludedPackages
            } else {
                pkg in settings.selectedPackages
            }

            results.add(
                MediaAppInfo(
                    packageName = pkg,
                    label = label,
                    uid = appInfo.uid,
                    isTvApp = pkg in tvPackages,
                    compatibility = compatibility,
                    icon = icon,
                    isEnabledForMonitoring = isEnabled
                )
            )
        }

        return results.sortedWith(
            compareByDescending<MediaAppInfo> { it.isTvApp }
                .thenBy { it.label.lowercase() }
        )
    }

    fun resolveUidsForPackages(context: Context, packages: Set<String>): Set<Int> {
        if (packages.isEmpty()) return emptySet()
        val pm = context.packageManager
        val uids = mutableSetOf<Int>()
        for (pkg in packages) {
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                uids.add(ai.uid)
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }
        return uids
    }

    private fun queryLauncherPackages(pm: PackageManager, category: String): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolved.mapNotNull { it.activityInfo?.packageName }.toSet()
    }

    private fun isMediaCandidate(
        appInfo: ApplicationInfo,
        pkg: String,
        tvPackages: Set<String>
    ): Boolean {
        if (pkg in knownDrmPackages) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (appInfo.category == ApplicationInfo.CATEGORY_VIDEO ||
                appInfo.category == ApplicationInfo.CATEGORY_AUDIO
            ) {
                return true
            }
        }
        if (looksLikeMediaPackage(appInfo)) return true
        // On TV, include user-installed non-system TV apps so players with unusual names appear
        val isUserApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0
        return pkg in tvPackages && isUserApp
    }

    private fun looksLikeMediaPackage(appInfo: ApplicationInfo): Boolean {
        val lower = appInfo.packageName.lowercase()
        return mediaKeywords.any { lower.contains(it) }
    }

    private fun classifyCompatibility(pkg: String): CaptureCompatibility {
        if (pkg in knownDrmPackages) return CaptureCompatibility.MAY_BLOCK_DRM
        val lower = pkg.lowercase()
        val friendly = listOf(
            "vlc", "kodi", "nova", "mpv", "smarttube", "jellyfin", "plex",
            "mxtech", "televizo", "tivimate", "chrome", "firefox", "browser",
            "newpipe", "libretube", "youtube"
        )
        return if (friendly.any { lower.contains(it) }) {
            CaptureCompatibility.LIKELY_ALLOWED
        } else {
            CaptureCompatibility.UNKNOWN
        }
    }
}
