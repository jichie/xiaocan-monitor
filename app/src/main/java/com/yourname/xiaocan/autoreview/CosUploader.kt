package com.yourname.xiaocan.autoreview

import com.yourname.xiaocan.data.api.XiaochanApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 官方图片/HTML 上传：/g/toss 拿临时密钥，再按腾讯 COS v5 签名直传。
 * 上传成功返回 CDN 地址，可直接写进 Suo 的 url / upos 字段。
 */
class CosUploader(private val api: XiaochanApi) {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    suspend fun upload(bytes: ByteArray, filename: String, contentType: String): String {
        val tokenRes = api.getTosToken()
        val t = tokenRes.optJSONObject("data") ?: tokenRes
        val secretId = t.optString("oss_tmp_secret_id")
        val secretKey = t.optString("oss_tmp_secret_key")
        val sessionToken = t.optString("oss_session_token")
        val region = t.optString("oss_region")
        val bucket = t.optString("oss_bucket")
        val basePath = t.optString("oss_path").trim('/')
        if (secretId.isBlank() || secretKey.isBlank() || region.isBlank() || bucket.isBlank()) {
            throw IllegalStateException("COS 凭证缺失: ${t.toString().take(200)}")
        }

        val key = if (basePath.isEmpty()) filename else "$basePath/$filename"
        val host = "$bucket.cos.$region.myqcloud.com"
        val objectUrl = "https://$host/$key"
        val start = System.currentTimeMillis() / 1000
        val end = start + 3600
        val keyTime = "$start;$end"
        val signKey = hmacSha1Hex(secretKey, keyTime)
        val httpString = "put\n/$key\n\nhost=$host\n"
        val stringToSign = "sha1\n$keyTime\n${sha1Hex(httpString.toByteArray(Charsets.UTF_8))}\n"
        val signature = hmacSha1Hex(signKey, stringToSign)
        val authorization =
            "q-sign-algorithm=sha1&q-ak=$secretId&q-sign-time=$keyTime&q-key-time=$keyTime" +
                "&q-header-list=host&q-url-param-list=&q-signature=$signature"

        val body = bytes.toRequestBody(contentType.toMediaType())
        val request = Request.Builder()
            .url(objectUrl)
            .put(body)
            .addHeader("Authorization", authorization)
            .addHeader("x-cos-security-token", sessionToken)
            .addHeader("Content-Type", contentType)
            .build()

        withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string()?.take(300) ?: ""
                    throw IllegalStateException("COS 上传失败 HTTP ${resp.code}: $err")
                }
            }
        }

        val cdn = t.optString("oss_cdn_domain").trimEnd('/').ifBlank {
            t.optString("oss_upload_domain").trimEnd('/')
        }
        val publicBase = when {
            cdn.startsWith("http://") || cdn.startsWith("https://") -> cdn
            cdn.isNotEmpty() -> "https://$cdn"
            else -> "https://$host"
        }
        return "$publicBase/$key"
    }

    /**
     * 上传后用 Range 请求确认 CDN 上确实是图片文件，而不是错误页/纯文本。
     * 返回 null 表示正常，否则返回问题描述。
     */
    suspend fun verifyPublicUrl(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-4095")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext "HTTP ${resp.code}"
                val ct = resp.header("Content-Type") ?: ""
                val body = resp.body?.bytes() ?: ByteArray(0)
                if (ct.startsWith("text/") || ct.contains("html")) {
                    return@withContext "Content-Type=$ct body=${body.toString(Charsets.UTF_8).take(60)}"
                }
                if (body.size < 200) {
                    return@withContext "body too small: ${body.toString(Charsets.UTF_8).take(60)}"
                }
                val png = body.size >= 8 && body[0] == 0x89.toByte() && body[1] == 0x50.toByte() &&
                    body[2] == 0x4E.toByte() && body[3] == 0x47.toByte()
                val jpg = body.size >= 3 && body[0] == 0xFF.toByte() && body[1] == 0xD8.toByte() &&
                    body[2] == 0xFF.toByte()
                if (!png && !jpg) {
                    return@withContext "not an image: ${body.toString(Charsets.UTF_8).take(60)}"
                }
                null
            }
        } catch (e: Exception) {
            "verify failed: ${e.message}"
        }
    }

    private fun sha1Hex(data: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(data).joinToString("") { String.format(Locale.US, "%02x", it) }
    }

    private fun hmacSha1Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}