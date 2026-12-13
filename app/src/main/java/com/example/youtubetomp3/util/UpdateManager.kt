package com.example.youtubetomp3.util

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import android.app.AlertDialog
import androidx.core.content.FileProvider
import com.example.youtubetomp3.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    companion object {
        private const val TAG = "UpdateManager"
        private const val APK_MIME = "application/vnd.android.package-archive"
        @Volatile var shouldRetryAfterPermission: Boolean = false
    }

    suspend fun checkAndInstallIfAvailable(
        activity: Activity,
        owner: String,
        repo: String
    ) {
        try {
            val latest = withContext(Dispatchers.IO) { fetchLatestRelease(owner, repo) } ?: return
            if (!isNewer(latest.tag, BuildConfig.VERSION_NAME)) {
                Log.d(TAG, "No update available: latest=${latest.tag} current=${BuildConfig.VERSION_NAME}")
                return
            }
            val apkUrl = latest.apkUrl ?: return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !activity.packageManager.canRequestPackageInstalls()) {
                withContext(Dispatchers.Main) { showInstallPermissionDialog(activity) }
                return
            }

            val apkFile = withContext(Dispatchers.IO) { downloadApk(apkUrl) } ?: return

            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Update ${latest.tag} downloaded. Starting installer…", Toast.LENGTH_SHORT).show()
                installApk(activity, apkFile)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Update check/install failed", e)
        }
    }

    private fun isNewer(latest: String, current: String): Boolean {
        // GitHub tags commonly use a leading "v" while BuildConfig.VERSION_NAME does not.
        // Compare their numeric components so v2.1.4 and 2.1.4 are treated as the same release.
        fun parse(v: String): List<Int>? {
            val match = Regex("^[vV]?(\\d+(?:\\.\\d+)*)(?:[-+][0-9A-Za-z.-]+)?$")
                .matchEntire(v.trim()) ?: return null
            return match.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
        }

        val l = parse(latest) ?: run {
            Log.w(TAG, "Cannot compare unrecognized latest release version: $latest")
            return false
        }
        val c = parse(current) ?: run {
            Log.w(TAG, "Cannot compare unrecognized installed version: $current")
            return false
        }
        for (i in 0 until maxOf(l.size, c.size)) {
            val li = l.getOrElse(i) { 0 }
            val ci = c.getOrElse(i) { 0 }
            if (li != ci) return li > ci
        }
        return false
    }

    private data class Release(val tag: String, val htmlUrl: String, val apkUrl: String?)
    private data class ApkAsset(val name: String, val contentType: String, val browserUrl: String)

    private fun fetchLatestRelease(owner: String, repo: String): Release? {
        val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "BeatFetcher/${BuildConfig.VERSION_NAME}")
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(TAG, "GitHub latest release failed: ${resp.code}")
                return null
            }
            val bodyStr = resp.body?.string() ?: return null
            val json = JSONObject(bodyStr)
            val tag = json.optString("tag_name")
            val htmlUrl = json.optString("html_url")
            val apkAssets = mutableListOf<ApkAsset>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    val contentType = a.optString("content_type")
                    val browserUrl = a.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) || contentType.contains("android.package-archive")) {
                        apkAssets.add(ApkAsset(name, contentType, browserUrl))
                    }
                }
            }
            return Release(tag = tag, htmlUrl = htmlUrl, apkUrl = pickBestApkForDevice(apkAssets))
        }
    }

    private fun pickBestApkForDevice(assets: List<ApkAsset>): String? {
        if (assets.isEmpty()) return null
        val supportedAbis = Build.SUPPORTED_ABIS.map { it.lowercase() }
        fun score(asset: ApkAsset): Int {
            val name = asset.name.lowercase()
            var value = 0
            if ("universal" in name) value += 1000
            if ("release" in name) value += 200
            if ("debug" in name) value -= 300
            if ("unsigned" in name) value -= 150
            if ("arm64-v8a" in name && supportedAbis.any { "arm64-v8a" in it }) value += 900
            if ("armeabi-v7a" in name && supportedAbis.any { "armeabi-v7a" in it }) value += 800
            if ("x86_64" in name && supportedAbis.any { "x86_64" in it }) value += 700
            if ("x86" in name && supportedAbis.any { it == "x86" || it.startsWith("x86_") }) value += 650
            if ("x86" in name && supportedAbis.none { it.startsWith("x86") }) value -= 500
            if ("arm64-v8a" in name && supportedAbis.none { "arm64-v8a" in it }) value -= 500
            if ("armeabi-v7a" in name && supportedAbis.none { "armeabi-v7a" in it }) value -= 500
            return value - name.length / 10
        }
        val best = assets.maxByOrNull(::score)
        if (best != null) Log.d(TAG, "Selected update APK ${best.name} for ABIs ${supportedAbis.joinToString()}")
        return best?.browserUrl
    }

    private fun downloadApk(apkUrl: String): File? {
        val req = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "BeatFetcher/${BuildConfig.VERSION_NAME}")
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(TAG, "APK download failed: ${resp.code}")
                return null
            }
            val dir = File(context.cacheDir, "apks").apply { mkdirs() }
            val outFile = File(dir, "update-latest.apk")
            resp.body?.byteStream()?.use { input ->
                FileOutputStream(outFile).use { fos ->
                    val buf = ByteArray(8 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                    }
                    fos.flush()
                }
            }
            return outFile
        }
    }

    private fun installApk(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val canInstall = activity.packageManager.canRequestPackageInstalls()
            if (!canInstall) {
                showInstallPermissionDialog(activity)
                return
            }
        }

        val authority = activity.packageName + ".fileProvider"
        val contentUri = try { FileProvider.getUriForFile(activity, authority, file) } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare update APK", e)
            Toast.makeText(activity, "Failed to prepare update", Toast.LENGTH_LONG).show()
            return
        }
        val install = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = contentUri
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            putExtra(Intent.EXTRA_RETURN_RESULT, false)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val viewFallback = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            val packageManager = activity.packageManager
            val chosenIntent = when {
                install.resolveActivity(packageManager) != null -> install
                viewFallback.resolveActivity(packageManager) != null -> viewFallback
                else -> null
            }
            if (chosenIntent == null) {
                Toast.makeText(activity, "No package installer found", Toast.LENGTH_LONG).show()
            } else {
                activity.startActivity(chosenIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start installer", e)
            Toast.makeText(activity, "Failed to open package installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showInstallPermissionDialog(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle("Allow BeatFetcher to install updates")
            .setMessage("Android requires permission for BeatFetcher to install its downloaded updates. Allow this once in Settings to continue.")
            .setPositiveButton("Open Settings") { _, _ ->
                val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
                }
                shouldRetryAfterPermission = true
                try {
                    activity.startActivity(settingsIntent)
                } catch (e: ActivityNotFoundException) {
                    shouldRetryAfterPermission = false
                    Log.w(TAG, "Per-app install settings unavailable", e)
                    try {
                        activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (fallback: Exception) {
                        Log.e(TAG, "Unable to open app install settings", fallback)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
