package io.github.brunohp89.portfolio.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.github.brunohp89.portfolio.BuildConfig
import io.github.brunohp89.portfolio.data.AppJson
import io.github.brunohp89.portfolio.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Request
import java.io.File
import java.io.IOException

/** A published build of the app on GitHub Releases. */
data class Release(val versionCode: Int, val name: String, val apkUrl: String, val pageUrl: String, val sizeBytes: Long)

/**
 * In-app updates from the repository's GitHub Releases (public API, no token). The APK is
 * downloaded into the app's cache and handed to Android's package installer, which always asks
 * the user to confirm; Android also refuses an APK signed with a different key.
 */
object Updater {
    private const val RELEASES = "https://api.github.com/repos/brunohp89/portfolio-tracker/releases?per_page=15"
    private val TAG = Regex("""^android-v(\d+)$""")

    @Serializable
    private data class GhRelease(val tag_name: String = "", val name: String? = null, val html_url: String = "", val draft: Boolean = false, val prerelease: Boolean = false, val assets: List<GhAsset> = emptyList())

    @Serializable
    private data class GhAsset(val name: String = "", val browser_download_url: String = "", val size: Long = 0)

    private const val REPO = "https://github.com/brunohp89/portfolio-tracker"
    private val noRedirects by lazy { Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    /**
     * The newest release when newer than this build, else null. Asks github.com's "latest release"
     * page, which redirects to the newest tag and has no rate limit; GitHub's public API allows only
     * 60 calls an hour per IP address, which a mobile network's shared address uses up. The API is
     * the fallback.
     */
    suspend fun newer(): Release? = withContext(Dispatchers.IO) {
        val viaPage = runCatching { latestFromPage() }.getOrNull()
        val best = viaPage ?: latestFromApi()
        if (best == null || best.versionCode <= BuildConfig.VERSION_CODE) null else best
    }

    private fun latestFromPage(): Release? {
        noRedirects.newCall(Request.Builder().url("$REPO/releases/latest").build()).execute().use { res ->
            val location = res.header("Location") ?: throw IOException("GitHub ha risposto ${res.code}")
            val tag = location.substringAfterLast("/tag/", "")
            val code = TAG.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            // The workflow names every APK portfolio-0.1.<run number>.apk
            return Release(code, "Portfolio Android 0.1.$code", "$REPO/releases/download/$tag/portfolio-0.1.$code.apk", "$REPO/releases/tag/$tag", 0)
        }
    }

    /** The highest-numbered release (by its android-v<N> tag) from GitHub's API. */
    private fun latestFromApi(): Release? {
        val req = Request.Builder().url(RELEASES).header("Accept", "application/vnd.github+json").build()
        Http.client.newCall(req).execute().use { res ->
            if (res.code == 403 || res.code == 429) throw IOException("GitHub limita i controlli per ora: riprova tra un'ora")
            if (!res.isSuccessful) throw IOException("GitHub ha risposto ${res.code}")
            return AppJson.decodeFromString<List<GhRelease>>(res.body.string())
                .filter { !it.draft && !it.prerelease }
                .mapNotNull { r ->
                    val code = TAG.find(r.tag_name)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
                    val apk = r.assets.firstOrNull { it.name.endsWith(".apk") } ?: return@mapNotNull null
                    Release(code, r.name ?: r.tag_name, apk.browser_download_url, r.html_url, apk.size)
                }
                .maxByOrNull { it.versionCode }
        }
    }

    suspend fun download(context: Context, release: Release, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "portfolio-${release.versionCode}.apk")
        Http.client.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Download non riuscito (${res.code})")
            val total = res.body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
            res.body.byteStream().use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        target
    }

    /** True when the user has allowed this app to install packages (asked once, in the system settings). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun askInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
