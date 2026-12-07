package com.boltsync.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {

    data class ReleaseInfo(
        val tagName: String,
        val releaseName: String,
        val notes: String,
        val apkUrl: String,
        val assetApiUrl: String,
        val apkFileName: String
    )

    suspend fun fetchLatestRelease(ownerRepo: String, token: String? = null): ReleaseInfo =
        withContext(Dispatchers.IO) {
            val cleanRepo = ownerRepo.trim().removePrefix("https://github.com/").trim('/')
            val url = URL("https://api.github.com/repos/$cleanRepo/releases/latest")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer ${token.trim()}")
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub API returned HTTP $code (check repo name or token if private)")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val assets = json.optJSONArray("assets")
            var apkUrl = ""
            var assetApiUrl = ""
            var apkName = "BoltSync-update.apk"
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkName = name
                        apkUrl = a.optString("browser_download_url")
                        assetApiUrl = a.optString("url")
                        break
                    }
                }
            }
            if (apkUrl.isEmpty() && assetApiUrl.isEmpty()) {
                throw IllegalStateException("No .apk asset found in latest release")
            }
            ReleaseInfo(
                tagName = json.optString("tag_name"),
                releaseName = json.optString("name", json.optString("tag_name")),
                notes = json.optString("body", ""),
                apkUrl = apkUrl,
                assetApiUrl = assetApiUrl,
                apkFileName = apkName
            )
        }

    suspend fun downloadApk(
        release: ReleaseInfo,
        destFile: File,
        token: String? = null,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val useApi = !token.isNullOrBlank() && release.assetApiUrl.isNotEmpty()
        var currentUrl = if (useApi) release.assetApiUrl else release.apkUrl
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                if (useApi && redirects == 0) {
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("Authorization", "Bearer ${token!!.trim()}")
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: break
                currentUrl = loc
                redirects++
                if (redirects > 5) throw IllegalStateException("Too many redirects")
            } else {
                break
            }
        }
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Download failed: HTTP ${conn.responseCode}")
        }
        val total = conn.contentLengthLong.coerceAtLeast(1L)
        conn.inputStream.use { input ->
            FileOutputStream(destFile).use { out ->
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    downloaded += read
                    onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
        destFile
    }
}
