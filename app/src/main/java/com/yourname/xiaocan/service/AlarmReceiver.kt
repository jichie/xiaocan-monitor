package com.yourname.xiaocan.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yourname.xiaocan.util.LogBuffer

/**
 * 待抢任务闹钟兜底 + 每日自动任务闹钟：进程被杀后由系统拉起服务补执行。
 * API 31 起 setAlarmClock 同样需要 SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM 权限
 * （targetSdk 33+ 在 Android 14 上新装默认拒绝，直接调用会抛 SecurityException），
 * 因此所有调度统一走 scheduleExactCompat：先探测能力，失败按层级降级，绝不外抛。
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val i = Intent(context, MonitorService::class.java)
            .putExtra(MonitorService.EXTRA_PENDING_ONLY, true)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.startForegroundService(i)
        } else {
            context.startService(i)
        }
    }

    companion object {
        private const val REQUEST_CODE = 3001
        private const val VIP_REQUEST_CODE = 5001
        private const val VOUCHER_REQUEST_CODE = 6001

        /**
         * 设置精确定时闹钟，按当前权限能力自动降级。
         *
         * API 31 起 setAlarmClock 需要 SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM；
         * targetSdk 33+ 在 Android 14 上新装时 SCHEDULE_EXACT_ALARM 默认拒绝，
         * 直接调用会抛 SecurityException 把进程带崩（v404 实测）。
         * 降级链：精确定时 → setAndAllowWhileIdle（Doze 下仍能唤醒，只是可能延迟
         * 几分钟）→ 普通 set。任何一层失败都不允许抛给调用方。
         *
         * @return true 表示用的是精确定时；false 表示已降级（调用方可在 UI 提示）
         */
        private fun scheduleExactCompat(
            context: Context,
            alarmManager: AlarmManager,
            triggerAtMs: Long,
            pendingIntent: PendingIntent,
        ): Boolean {
            // API 31+ 才有 canScheduleExactAlarms
            val canExact = if (android.os.Build.VERSION.SDK_INT >= 31) {
                try { alarmManager.canScheduleExactAlarms() } catch (_: Exception) { false }
            } else true
            if (canExact) {
                try {
                    alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, pendingIntent), pendingIntent)
                    return true
                } catch (_: SecurityException) {
                    // 权限状态与 canScheduleExactAlarms 不一致（个别 ROM），继续降级
                } catch (_: Exception) {
                    return false
                }
            }
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } catch (_: Exception) {
                try { alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent) } catch (_: Exception) {}
            }
            LogBuffer.log("⏰ 精确定时权限未授予，闹钟已降级（Doze 下可能晚几分钟触发）；可在设置页开启「精确定时（闹钟和提醒）」")
            return false
        }

        fun scheduleAt(context: Context, triggerAtMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            scheduleExactCompat(context, alarmManager, triggerAtMs, pendingIntent)
        }

        fun cancelAlarm(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }

        /** 每日自动任务闹钟（签到/抽奖/收元宝）：request code 按任务名区分，触发统一走 AlarmReceiver */
        fun scheduleDailyAt(context: Context, taskName: String, triggerAtMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val requestCode = 4000 + (taskName.hashCode() and 0xfff)
            val pendingIntent = PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            scheduleExactCompat(context, alarmManager, triggerAtMs, pendingIntent)
        }

        /** 权益场次闹钟：监控关闭时到点拉起服务执行抢券 */
        fun scheduleVipAt(context: Context, triggerAtMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, VIP_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            scheduleExactCompat(context, alarmManager, triggerAtMs, pendingIntent)
        }

        fun cancelVipAlarm(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, VIP_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }

        /** 凭证截止提醒闹钟：到「截止前 20 分钟」唤醒服务跑一次检查（进程被杀也能提醒） */
        fun scheduleVoucherReminderAt(context: Context, triggerAtMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, VOUCHER_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            scheduleExactCompat(context, alarmManager, triggerAtMs, pendingIntent)
        }

        fun cancelVoucherReminderAlarm(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context, VOUCHER_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }

        /** 撤销某个每日任务的闹钟（开关关闭时调用，避免无效唤起） */
        fun cancelDailyAt(context: Context, taskName: String) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlarmReceiver::class.java)
            val requestCode = 4000 + (taskName.hashCode() and 0xfff)
            val pendingIntent = PendingIntent.getBroadcast(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }
}
