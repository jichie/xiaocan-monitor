package com.yourname.xiaocan.data.api

import java.security.MessageDigest

/**
 * 小蚕 API 加密逻辑 —— 1:1 移植自脚本的 gen_nami / gen_ashe
 */
object EncryptionUtil {
    private val HEX = "0123456789abcdef".toCharArray()

    fun genNami(): String = (1..15).map { HEX.random() }.joinToString("")

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun genAshe(timeMillis: Long, serverName: String, methodName: String, nami: String): String {
        val a = md5("$serverName.$methodName".lowercase())
        return md5("$a$timeMillis$nami")
    }
}
