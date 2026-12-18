package com.example.georecorder.data

import android.content.Context
import com.example.georecorder.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.math.max

/**
 * A release version such as "1.3" or "1.3-beta1". A version with a suffix is a pre-release and sorts
 * below the same version without one (1.3-beta1 < 1.3-beta2 < 1.3).
 */
data class AppVersion(val core: List<Int>, val pre: String?) : Comparable<AppVersion> {

    val isPrerelease: Boolean get() = pre != null

    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until max(core.size, other.core.size)) {
            val a = core.getOrElse(i) { 0 }
            val b = other.core.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return when {
            pre == other.pre -> 0
            pre == null -> 1
            other.pre == null -> -1
            else -> comparePre(pre, other.pre)
        }
    }

    private fun comparePre(a: String, b: String): Int {
        val ra = PRE_PATTERN.matchEntire(a)
        val rb = PRE_PATTERN.matchEntire(b)
        if (ra == null || rb == null) return a.compareTo(b)
        val label = ra.groupValues[1].compareTo(rb.groupValues[1])
        if (label != 0) return label
        return (ra.groupValues[2].toIntOrNull() ?: 0).compareTo(rb.groupValues[2].toIntOrNull() ?: 0)
    }

    companion object {
        private val PRE_PATTERN = Regex("([a-z]*)[.]?(\\d*)")

        /** Accepts tags with or without a leading "v". Returns null if it does not look like a version. */
        fun parse(raw: String): AppVersion? {
            val text = raw.trim().removePrefix("v").removePrefix("V")
            if (text.isEmpty()) return null
            val dash = text.indexOf('-')
            val corePart = if (dash < 0) text else text.substring(0, dash)
            val core = corePart.split('.').map { it.toIntOrNull() ?: return null }
            val pre = if (dash < 0) null else text.substring(dash + 1).lowercase().ifEmpty { null }
            return AppVersion(core, pre)
        }
    }
}

data class UpdateInfo(
    val tag: String,
    val version: AppVersion,
    val apkUrl: String,
    val apkBytes: Long,
    val notes: String,
    val pageUrl: String
) {
    val isPrerelease: Boolean get() = version.isPrerelease
}

/** Looks for newer releases of this app on GitHub and downloads their APK. */
class UpdateChecker(private val context: Context) {

    // "luckycdev/GeoRecorder", derived from the one GitHub URL set in app/build.gradle.kts.
    private val repoPath: String =
        URI(BuildConfig.GITHUB_URL).path.trim('/').removeSuffix(".git")
    private val apiUrl = "https://api.github.com/repos/$repoPath/releases?per_page=30"
    private val downloadPrefix = "https://github.com/$repoPath/releases/download/"

    /**
     * Returns the newest release that is newer than the installed version, or null if up to date.
     * Stable installs only see stable releases; beta installs see newer betas and stable releases.
     * Throws on network or parsing errors.
     */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val current = AppVersion.parse(BuildConfig.VERSION_NAME) ?: return@withContext null
        val releases = JSONArray(httpGet(apiUrl))
        var best: UpdateInfo? = null
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val tag = release.optString("tag_name")
            val version = AppVersion.parse(tag) ?: continue
            val isPre = version.isPrerelease || release.optBoolean("prerelease")
            if (isPre && !current.isPrerelease) continue
            if (version <= current) continue
            val leader = best
            if (leader != null && version <= leader.version) continue
            val asset = pickApk(release.optJSONArray("assets")) ?: continue
            best = UpdateInfo(
                tag = tag,
                version = version,
                apkUrl = asset.getString("browser_download_url"),
                apkBytes = asset.optLong("size", -1L),
                notes = release.optString("body").trim(),
                pageUrl = release.optString("html_url")
            )
        }
        best
    }

    /** Picks the release's .apk, only accepting files hosted under this repo's release downloads. */
    private fun pickApk(assets: JSONArray?): JSONObject? {
        if (assets == null) return null
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter {
            it.optString("name").endsWith(".apk", ignoreCase = true) &&
                it.optString("browser_download_url").startsWith(downloadPrefix)
        }
        return apks.firstOrNull { it.optString("name").startsWith(BuildConfig.APP_NAME, ignoreCase = true) }
            ?: apks.firstOrNull()
    }

    /** Downloads the APK into the app cache and returns it. Reports progress as 0..1. */
    suspend fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "${BuildConfig.APP_NAME}-${info.tag}.apk")
        val part = File(dir, target.name + ".part")
        try {
            val connection = open(info.apkUrl)
            try {
                if (connection.responseCode != 200) throw IOException("Download failed (HTTP ${connection.responseCode})")
                val total = if (connection.contentLengthLong > 0) connection.contentLengthLong else info.apkBytes
                connection.inputStream.use { input ->
                    part.outputStream().buffered().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            ensureActive()
                            out.write(buffer, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            if (info.apkBytes > 0 && part.length() != info.apkBytes) throw IOException("Download was incomplete")

            @Suppress("DEPRECATION")
            val archive = context.packageManager.getPackageArchiveInfo(part.absolutePath, 0)
            if (archive?.packageName != context.packageName) {
                throw IOException("Downloaded file is not a ${BuildConfig.APP_NAME} update")
            }
            if (!part.renameTo(target)) throw IOException("Could not save the update file")
            target
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    private fun httpGet(url: String): String {
        val connection = open(url)
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val code = connection.responseCode
            if (code != 200) throw IOException(if (code == 403) "GitHub rate limit reached, try later" else "GitHub returned HTTP $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "${BuildConfig.APP_NAME}-update-check")
        }
}
