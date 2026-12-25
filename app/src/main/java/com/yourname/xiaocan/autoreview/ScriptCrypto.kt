package com.yourname.xiaocan.autoreview

import android.util.Base64
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 与官方 NativeDecryption 等价的两套 AES/CTR：
 * - encryptHexData：随机 IV + 密文，整体 hex（自动审核上报用）
 * - decrypt(key, iv, data)：固定 IV，Base64 密文（官方 food_detective 脚本用）
 *
 * 密钥 = ("X5rMGMeXCYtm" + s) 取前 16 字节；s 来自 GetGlobalConfig。
 */
object ScriptCrypto {
    private const val KEY_PREFIX = "X5rMGMeXCYtm"
    private const val SCRIPT_IV = "Ag7W3vVA0wIPq59l"

    private fun buildKey(s: String): ByteArray =
        (KEY_PREFIX + s).toByteArray(Charsets.UTF_8).copyOf(16)

    /** 官方脚本解密：AES/CTR/NoPadding，固定 IV，Base64 输入。 */
    fun decryptScript(encryptedBase64: String, s: String): String {
        val data = Base64.decode(encryptedBase64.trim(), Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(buildKey(s), "AES"),
            IvParameterSpec(SCRIPT_IV.toByteArray(Charsets.UTF_8).copyOf(16))
        )
        return String(cipher.doFinal(data), Charsets.UTF_8)
    }

    /** 官方 encryptHexData：随机 IV，输出 IV+密文 的小写 hex。 */
    fun encryptHex(data: String, s: String): String {
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(buildKey(s), "AES"),
            IvParameterSpec(iv)
        )
        val encrypted = cipher.doFinal(data.toByteArray(Charsets.UTF_8))
        val out = iv + encrypted
        return out.joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}