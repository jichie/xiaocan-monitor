package com.yourname.xiaocan.util

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val releaseUrl: String,
    val downloadUrl: String,
    val assetName: String,
    val matchedAbi: String,
    val assetSizeBytes: Long,
) {
    val sizeText: String
        get() = if (assetSizeBytes <= 0L) ""
        else String.format("%.1f MB", assetSizeBytes / (1024.0 * 1024.0))
}

sealed class UpdateCheckResult {
    data class Available(val info: AppUpdateInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * GitHub Releases 更新检查器（仓库：jichie/xiaocan-monitor）。
 * - 自动匹配本机最优 CPU 架构（Build.SUPPORTED_ABIS → arm64-v8a / armeabi-v7a / x86_64 → universal）；
 * - 启动静默检查内置 12 小时冷却与「忽略此版本」记录，避免消耗 GitHub API 频率配额。
 */
object AppUpdateChecker {
    private const val REPO = "jichie/xiaocan-monitor"
    private const val LATEST_API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS_NAME = "app_update_prefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_IGNORED_TAG = "ignored_tag"
    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60 * 60 * 1000

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun getInstalledVersionName(context: Context): String = try {
        val pkgInfo = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        pkgInfo.versionName?.trim().orEmpty().ifBlank { "0.0" }
    } catch (_: Exception) {
        "0.0"
    }

    fun shouldAutoCheck(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun isVersionIgnored(context: Context, tagName: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_IGNORED_TAG, null) == tagName
    }

    fun ignoreVersion(context: Context, tagName: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IGNORED_TAG, tagName)
            .apply()
    }

    fun markCheckedNow(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
            .apply()
    }

    suspend fun checkLatest(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentVersion = getInstalledVersionName(context)
        try {
            val req = Request.Builder()
                .url(LATEST_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "XiaochanMonitor/$currentVersion")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        403, 429 -> "GitHub API 访问频繁，请稍后再试"
                        404 -> "暂未找到已发布的 Release"
                        else -> "HTTP ${resp.code}"
                    }
                    return@withContext UpdateCheckResult.Error(hint)
                }
                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) {
                    return@withContext UpdateCheckResult.Error("响应为空")
                }
                val json = JSONObject(bodyStr)
                val tagName = json.optString("tag_name", "").trim()
                if (tagName.isBlank()) {
                    return@withContext UpdateCheckResult.Error("未解析到版本号")
                }
                val remoteVersion = normalizeVersion(tagName)
                markCheckedNow(context)

                if (compareVersions(remoteVersion, normalizeVersion(currentVersion)) <= 0) {
                    return@withContext UpdateCheckResult.UpToDate(
                        currentVersion = normalizeVersion(currentVersion),
                        latestVersion = remoteVersion,
                    )
                }

                val releaseUrl = json.optString("html_url", "https://github.com/$REPO/releases/latest")
                val title = json.optString("name", "").trim().ifBlank { "发现新版本 $tagName" }
                val rawNotes = json.optString("body", "").trim()
                val cleanNotes = cleanMarkdownForDialog(rawNotes)

                val (downloadUrl, assetName, matchedAbi, assetSize) = pickBestApkAsset(
                    json = json,
                    fallbackUrl = releaseUrl,
                )

                UpdateCheckResult.Available(
                    AppUpdateInfo(
                        tagName = tagName,
                        versionName = remoteVersion,
                        title = title,
                        notes = cleanNotes,
                        releaseUrl = releaseUrl,
                        downloadUrl = downloadUrl,
                        assetName = assetName,
                        matchedAbi = matchedAbi,
                        assetSizeBytes = assetSize,
                    )
                )
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message?.take(60) ?: "网络连接失败")
        }
    }

    private data class PickedAsset(
        val downloadUrl: String,
        val assetName: String,
        val matchedAbi: String,
        val sizeBytes: Long,
    )

    private fun pickBestApkAsset(json: JSONObject, fallbackUrl: String): PickedAsset {
        val assets = json.optJSONArray("assets") ?: return PickedAsset(fallbackUrl, "", "", 0L)
        data class Candidate(val name: String, val url: String, val size: Long)
        val apks = mutableListOf<Candidate>()
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            val url = item.optString("browser_download_url", "")
            val size = item.optLong("size", 0L)
            if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                apks.add(Candidate(name, url, size))
            }
        }
        if (apks.isEmpty()) return PickedAsset(fallbackUrl, "", "", 0L)

        val deviceAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        for (abi in deviceAbis) {
            val match = apks.firstOrNull { it.name.contains(abi, ignoreCase = true) }
            if (match != null) {
                return PickedAsset(match.url, match.name, abi, match.size)
            }
        }
        val universal = apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
        if (universal != null) {
            return PickedAsset(universal.url, universal.name, "universal", universal.size)
        }
        val first = apks.first()
        return PickedAsset(first.url, first.name, "", first.size)
    }

    private fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").trim()

    /** 逐段数字比较版本号（如 4.34 > 4.33，4.100 > 4.99）。 */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun cleanMarkdownForDialog(md: String): String {
        if (md.isBlank()) return "已发布新版本，点击下方按钮下载更新。"
        val lines = md.lines()
            .filterNot { it.trim().startsWith("|") } // 去掉 Markdown 表格，弹窗更清爽
            .map { line ->
                line.trim()
                    .replace(Regex("^#{1,6}\\s*"), "")
                    .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                    .replace(Regex("`([^`]+)`"), "$1")
                    .replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1")
                    .replace(Regex("^>\\s*"), "")
            }
            .filter { it.isNotBlank() }
        val joined = lines.joinToString("\n").trim()
        return if (joined.length > 600) joined.take(600).trimEnd() + "…" else joined
    }
}
