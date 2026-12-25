package com.yourname.xiaocan.service

import android.util.Log
import kotlinx.coroutines.delay

/**
 * Root 网络切换管理器。
 *
 * 通过 svc/settings 命令切换移动数据/Wi-Fi，并提供结果反馈与状态追踪。
 */
object RootNetworkManager {
    private const val TAG = "RootNet"

    private var wifiDisabled = false
    private var dataEnabled = true

    data class ExecResult(
        val success: Boolean,
        val output: String = "",
        val exitCode: Int = -1,
    )

    private fun exec(cmd: String, timeoutSec: Int = 10): ExecResult = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val ok = p.waitFor(timeoutSec.toLong() * 1000, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!ok) {
            p.destroyForcibly()
            ExecResult(success = false, exitCode = -1)
        } else {
            val out = p.inputStream.bufferedReader().readText().trim()
            ExecResult(success = p.exitValue() == 0, output = out, exitCode = p.exitValue())
        }
    } catch (e: Exception) {
        Log.e(TAG, "su: $cmd — ${e.message}")
        ExecResult(success = false)
    }

    private fun execSimple(cmd: String, timeoutSec: Int = 10): Boolean = exec(cmd, timeoutSec).success

    suspend fun switchToMobile() {
        val wifiOn = exec("/system/bin/settings get global wifi_on", 3).output == "1"
        if (wifiOn) {
            execSimple("/system/bin/svc wifi disable", 5)
            execSimple("/system/bin/svc data enable", 5)
            wifiDisabled = true
            dataEnabled = true
            delay(5000)
        } else if (!dataEnabled) {
            execSimple("/system/bin/svc data enable", 5)
            dataEnabled = true
            delay(2000)
        }
    }

    suspend fun switchToWifi() {
        if (wifiDisabled) {
            execSimple("/system/bin/svc wifi enable", 5)
            wifiDisabled = false
        }
    }

    suspend fun forceCleanup() {
        switchToWifi()
        execSimple("settings put global multi_sim_data_call 0", 3)
        execSimple("/system/bin/svc data disable", 3)
        delay(2000)
        execSimple("/system/bin/svc data enable", 3)
        dataEnabled = true
    }

    suspend fun resetDataConnection() {
        execSimple("/system/bin/svc data disable", 3)
        delay(2000)
        execSimple("/system/bin/svc data enable", 3)
        dataEnabled = true
    }
}
