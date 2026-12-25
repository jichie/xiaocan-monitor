package com.yourname.xiaocan.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机自检：闹钟不随重启保留，开机后拉起服务（pending-only 模式）
 * 重新武装待抢任务闹钟，并顺带补执行已到点的任务。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val i = Intent(context, MonitorService::class.java)
            .putExtra(MonitorService.EXTRA_PENDING_ONLY, true)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.startForegroundService(i)
        } else {
            context.startService(i)
        }
    }
}
