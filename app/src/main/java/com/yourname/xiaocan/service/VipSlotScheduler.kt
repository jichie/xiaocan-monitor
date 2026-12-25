package com.yourname.xiaocan.service

import android.content.Context
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.store.AppConfigStore
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * 权益场次定义（与 vipScheduler 共用，避免两处场次表漂移）。
 * 网易云固定 10/17/20 点（脚本 v4.9 风控修复方案：零场次接口调用）。
 */
object VipSlots {
    private const val DAY_MS = 24 * 3600_000L

    /** 给定时刻所在"日"的全部启用场次（epoch ms + kind），按时间升序 */
    fun build(cfg: AppConfig, refMs: Long): List<Pair<Long, String>> {
        val cal = Calendar.getInstance().apply { timeInMillis = refMs }
        fun slotAt(hh: Int, mm: Int): Long {
            val c = cal.clone() as Calendar
            c.set(Calendar.HOUR_OF_DAY, hh)
            c.set(Calendar.MINUTE, mm)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
            return c.timeInMillis
        }
        val slots = mutableListOf<Pair<Long, String>>()
        if (cfg.grabRebateCard) slots.add(slotAt(9, 0) to "rebate")
        if (cfg.grabBrandCard) slots.add(slotAt(9, 30) to "brand")
        if (cfg.grabMusicMember) for (h in listOf(10, 17, 20)) slots.add(slotAt(h, 0) to "tencent")
        if (cfg.grabFreeOrder) slots.add(slotAt(14, 0) to "free")
        return slots.sortedBy { it.first }
    }

    fun allOff(cfg: AppConfig): Boolean =
        !cfg.grabRebateCard && !cfg.grabBrandCard && !cfg.grabFreeOrder && !cfg.grabMusicMember

    /**
     * 下一个需要闹钟的场次执行点（epoch ms），跳过 skipWithinMs 内即将发生的场次
     * （那些视为正在被已拉起/运行中的服务处理），跨天自动取明天。
     */
    fun nextArmTarget(cfg: AppConfig, nowMs: Long, skipWithinMs: Long): Long? {
        val today = build(cfg, nowMs).firstOrNull { it.first > nowMs + skipWithinMs }
        if (today != null) return today.first
        return build(cfg, nowMs + DAY_MS).firstOrNull()?.first
    }
}

/**
 * 权益抢券场次闹钟：监控关闭时也能到点自动抢。
 *
 * 机制与待抢/每日任务一致：为最近场次提前 [LEAD_MS] 设精确闹钟 → AlarmReceiver 拉起
 * MonitorService（pending-only 模式）→ 服务识别临近场次、加载 DataStore 配置、跑一次
 * oneShot vipScheduler → 抢完自停。监控运行中时闹钟触发只是空跑（vipScheduler 已常驻）。
 */
object VipSlotScheduler {
    private const val LEAD_MS = 20_000L        // 提前 20s 拉起：vipScheduler 在 T-12s 唤醒，留 8s 余量
    private const val SKIP_WITHIN_MS = 60_000L // 60s 内的场次视为正在处理，不重复武装（防闹钟自触发循环）

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun ensureAndArmAsync(context: Context) {
        val app = context.applicationContext
        scope.launch {
            try {
                ensureAndArm(app)
            } catch (e: Exception) {
                LogBuffer.log("⚠️ 权益场次闹钟武装失败: ${e.message?.take(60)}")
            }
        }
    }

    suspend fun ensureAndArm(context: Context) {
        val app = context.applicationContext
        val cfg = try {
            AppConfigStore(app).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        if (VipSlots.allOff(cfg)) {
            AlarmReceiver.cancelVipAlarm(app)
            return
        }
        val now = System.currentTimeMillis()
        val target = VipSlots.nextArmTarget(cfg, now, SKIP_WITHIN_MS)
        if (target == null) {
            AlarmReceiver.cancelVipAlarm(app)
            return
        }
        // 闹钟失败只降级不外抛，场次准点性损失不能演变成进程崩溃
        runCatching { AlarmReceiver.scheduleVipAt(app, target - LEAD_MS) }
            .onFailure { LogBuffer.log("⏰ 闹钟设置失败[权益场次]: ${it.message?.take(60)}") }
    }

    /** 电路断保：返回下一场是否在窗口内（供 pending-only 服务判断是否执行 oneShot） */
    fun slotWithin(cfg: AppConfig, nowMs: Long, windowMs: Long): Boolean {
        val next = VipSlots.build(cfg, nowMs).firstOrNull() ?: return false
        return next.first - nowMs <= windowMs
    }
}