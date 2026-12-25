package com.yourname.xiaocan.service

import android.content.Context
import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.store.AppConfigStore
import com.yourname.xiaocan.data.model.Location
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * 每日自动任务调度器（NAS 脚本三线程定时的移植，执行时间可在设置页自定义）：
 *   元宝乐园抽奖（默认 8:00，当日累计目标次数，间隔 2.5s 防连击风控）
 *  签到（默认 12:00，当日已签则跳过）
 *  元宝乐园收取待领奖励（默认 20:05，自定义时注意避让网易云 20:00 场）
 *
 * 独立于监控开关：闹钟到点拉起服务（pending-only 模式也处理本调度器）；
 * 任务以"当日已执行"标记去重，进程重启/重复触发都不会重跑。
 */
object DailyTasksScheduler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val done = ConcurrentHashMap<String, Boolean>()

    // 每日任务定义：action → 显示名（执行时刻从配置实时读取）
    private val taskNames = mapOf("lottery" to "元宝乐园抽奖", "signin" to "每日签到", "collect" to "元宝乐园收取")

    private fun taskTime(cfg: AppConfig, action: String): Pair<Int, Int> = when (action) {
        "lottery" -> cfg.lotteryHour to cfg.lotteryMinute
        "signin" -> cfg.signInHour to cfg.signInMinute
        else -> cfg.collectHour to cfg.collectMinute
    }

    /**
     * 服务拉起时调用：补跑当日已到点但未执行的任务，然后为每个任务武装闹钟。
     * 幂等：同一任务同一天只执行一次。
     */
    fun ensureAndArm(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runDailyOnce(app, force = false)
            armAlarms(app)
        }
    }

    /** 配置保存后调用：按新时刻重新武装三个任务的闹钟 */
    fun rearm(context: Context) {
        val app = context.applicationContext
        scope.launch {
            armAlarms(app)
            LogBuffer.log("⏰ 自动任务时刻已更新，闹钟重新武装")
        }
    }

    /** 为三个任务分别设置闹钟（按当前配置时刻）， AlarmReceiver 统一拉起服务 */
    private suspend fun armAlarms(app: Context) {
        val cfg = try {
            AppConfigStore(app).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        val now = System.currentTimeMillis()
        for ((action, name) in taskNames) {
            val enabled = when (action) {
                "lottery" -> cfg.dailyLottery
                "signin" -> cfg.dailySignIn
                "collect" -> cfg.dailyCollectYuanbao
                else -> false
            }
            if (!enabled) {
                // 关闭的任务不必留闹钟（否则白唤起一次服务）
                AlarmReceiver.cancelDailyAt(app, action)
                continue
            }
            val (h, m) = taskTime(cfg, action)
            val target = nextOccurrence(h, m)
            if (target > now) {
                // 闹钟只是兜底手段，失败不能带崩协程（v404 曾因精确定时权限异常整进程崩溃）
                runCatching { AlarmReceiver.scheduleDailyAt(app, action, target) }
                    .onFailure { LogBuffer.log("⏰ 闹钟设置失败[$name]: ${it.message?.take(60)}") }
            }
        }
    }

    private fun nextOccurrence(h: Int, m: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    /** 闹钟触发/服务启动入口：补跑到点任务 */
    fun runDueNow(context: Context) {
        val app = context.applicationContext
        scope.launch { runDailyOnce(app, force = false) }
    }

    private suspend fun runDailyOnce(app: Context, force: Boolean) {
        val cfg = try {
            AppConfigStore(app).configFlow.first()
        } catch (_: Exception) {
            AppConfig()
        }
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault())
            .format(java.util.Date())
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        for (action in taskNames.keys) {
            val key = "$today-$action"
            if (done[key] == true) continue
            val (th, tm) = taskTime(cfg, action)
            val taskMin = th * 60 + tm
            val enabled = when (action) {
                "lottery" -> cfg.dailyLottery
                "signin" -> cfg.dailySignIn
                "collect" -> cfg.dailyCollectYuanbao
                else -> false
            }
            if (!enabled) continue
            if (!force && nowMin < taskMin) continue   // 未到点（闹钟会再拉起）

            done[key] = true
            try {
                when (action) {
                    "lottery" -> runLottery(app, cfg)
                    "signin" -> runSignIn(app, cfg)
                    "collect" -> runCollect(app, cfg)
                }
            } catch (e: Exception) {
                LogBuffer.log("⚠️ 自动任务[$action]异常: ${e.message?.take(60)}")
            }
        }
    }

    private suspend fun configOf(app: Context): AppConfig = try {
        AppConfigStore(app).configFlow.first()
    } catch (_: Exception) { AppConfig() }

    // ── 任务实现（与 NAS 脚本逻辑一致）──

    private suspend fun runSignIn(app: Context, cfg: AppConfig) {
        if (cfg.token.isBlank()) { LogBuffer.log("⚠️ 签到跳过：未配置 Token"); return }
        val api = apiFor(cfg)
        try {
            val st = api.getSignInStatus()
            if (st.optInt("is_today_signed", 0) == 1 || st.optBoolean("is_today_signed", false)) {
                LogBuffer.log("✅ 签到：今日已签过，连续 ${st.optInt("days", -1)} 天，跳过")
                return
            }
            val r = api.signInLottery()
            val code = r.optJSONObject("status")?.optInt("code", -1) ?: -1
            if (code == 0) {
                val prizes = r.optJSONArray("prizes")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        val p = arr.optJSONObject(i) ?: return@mapNotNull null
                        "${p.optString("name")}(${p.optString("prize_value")})"
                    }.joinToString("、")
                } ?: "无奖品"
                // 服务端字段缺失时显示 "-"，不要误报为 +0
                val ptxt = if (r.has("point")) r.optInt("point").toString() else "-"
                val stxt = if (r.has("score")) r.optInt("score").toString() else "-"
                val msg = "奖品: $prizes | 积分: +$ptxt 成长值: +$stxt"
                LogBuffer.log("✅ 签到成功: $prizes 积分+$ptxt 成长值+$stxt")
                notify(app, cfg, "✅ 小蚕签到成功", msg)
            } else {
                val m = r.optJSONObject("status")?.optString("msg", "未知") ?: "未知"
                LogBuffer.log("⚠️ 签到失败 code=$code: $m")
                notify(app, cfg, "⚠️ 小蚕签到失败", "code=$code $m")
            }
        } catch (e: Exception) {
            LogBuffer.log("⚠️ 签到异常: ${e.message?.take(40)}")
            notify(app, cfg, "⚠️ 小蚕签到异常", e.message ?: "")
        }
    }

    private suspend fun runLottery(app: Context, cfg: AppConfig) {
        if (cfg.token.isBlank()) { LogBuffer.log("⚠️ 抽奖跳过：未配置 Token"); return }
        val api = apiFor(cfg)
        try {
            val li = api.yuanbaoLotteryInfo().optJSONObject("lottery_info") ?: org.json.JSONObject()
            val doneCount = li.optInt("lottery_times", 0)
            val cost = li.optInt("cost", 200)
            val limit = li.optInt("daily_limit", 30)
            val target = cfg.lotteryTargetCount.coerceIn(1, limit)
            val need = target - doneCount
            if (need <= 0) {
                LogBuffer.log("🎰 抽奖：当日已抽 $doneCount 次（目标 $target），跳过")
                return
            }
            val bal = api.yuanbaoBalance()
            val afford = if (cost > 0) bal / cost else 0
            val room = (limit - doneCount).coerceAtLeast(0)
            val n = minOf(need, afford.toInt(), room)
            if (n <= 0) {
                val why = if (afford <= 0) "元宝不足" else "当日次数近上限($doneCount/$limit)"
                LogBuffer.log("🎰 抽奖：$why（余额$bal，单次$cost，已抽$doneCount/$limit），放弃")
                notify(app, cfg, "🎰 元宝乐园抽奖未执行", "$why\n余额 $bal 元宝，单次消耗 $cost，当日已抽 $doneCount/$limit")
                return
            }
            LogBuffer.log("🎰 抽奖开始：当日已抽${doneCount}次，本轮抽${n}次（余额$bal，单价$cost，日限$limit）")
            val aids = li.optJSONArray("activity_ids")?.let { arr ->
                (0 until arr.length()).map { arr.optLong(it) }.filter { it > 0 }
            } ?: listOf(173L)
            val (nameByFile, nameByHash) = loadRewardMap(api, aids)

            val wins = mutableListOf<String>()
            var okDraws = 0
            var err: String? = null
            for (i in 0 until n) {
                val r = api.yuanbaoLotteryOnce()
                val code = r.optJSONObject("status")?.optInt("code", -1) ?: -1
                if (code != 0) {
                    err = "code=$code ${r.optJSONObject("status")?.optString("msg", "未知") ?: "未知"}"
                    LogBuffer.log("🎰 抽奖第${i + 1}次失败 $err，停止本轮（避免继续空耗）")
                    break
                }
                okDraws++
                val prizes = r.optJSONArray("prizes") ?: org.json.JSONArray()
                for (j in 0 until prizes.length()) {
                    val pic = prizes.optJSONObject(j)?.optString("pic", "") ?: ""
                    if (pic.isEmpty()) continue
                    val fn = pic.substringAfterLast('/')
                    wins.add(resolvePrizeName(fn, nameByFile, nameByHash))
                }
                if (i < n - 1) kotlinx.coroutines.delay(2500)  // 2.5s 间隔防连击风控（与脚本一致）
            }
            val spent = okDraws * cost
            val attempts = okDraws + (if (err != null) 1 else 0)
            LogBuffer.log("🎰 抽奖完成：成功$okDraws/$attempts 次，消耗${spent}元宝" + (err?.let { "，中断原因 $it" } ?: ""))
            val detail = buildString {
                append("成功 $okDraws/$attempts 次，消耗 $spent 元宝")
                err?.let { append("\n中断：$it") }
                if (wins.isNotEmpty()) {
                    append("\n奖品：")
                    append(wins.groupingBy { it }.eachCount().entries
                        .sortedByDescending { it.value }
                        .joinToString("、") { (k, v) -> if (v > 1) "$k×$v" else k })
                }
            }
            notify(app, cfg, "🎰 元宝乐园抽奖", detail)
        } catch (e: Exception) {
            LogBuffer.log("⚠️ 抽奖异常: ${e.message?.take(60)}")
            notify(app, cfg, "⚠️ 元宝乐园抽奖异常", e.message ?: "")
        }
    }

    /** 奖池映射：全名 + 32 位哈希两级（与脚本三级查找的前两级对应；池外变体人工表 App 端不建，记完整文件名） */
    private suspend fun loadRewardMap(
        api: XiaochanApi,
        aids: List<Long>,
    ): Pair<Map<String, String>, Map<String, String>> {
        val full = mutableMapOf<String, String>()
        val tailTmp = mutableMapOf<String, MutableSet<String>>()
        val pairs = api.rewardPools(aids)
        for ((fn, nm) in pairs) {
            full[fn] = nm
            val base = fn.substringBefore('.')
            if (base.length > 13 && base.take(13).all { it.isDigit() }) {
                tailTmp.getOrPut(base.drop(13)) { mutableSetOf() }.add(nm)
            }
        }
        val tail = tailTmp.mapValues { it.value.first() }.filterValues { it.isNotEmpty() }
        if (full.isNotEmpty()) {
            LogBuffer.log("🎁 奖池映射已加载：${full.values.toSet().size} 种奖品、${full.size} 张图、${tail.size} 个哈希")
        } else {
            LogBuffer.log("⚠️ 奖池映射为空，本轮奖品将记录原始图片名")
        }
        return full to tail
    }

    // 奖品图人工补录表：奖池登记的是旧图，实发常是新设计（哈希不同）。
    // 查找顺序 = 奖池全名 → 奖池哈希 → 本表（与 NAS 脚本 EXTRA_REWARD_BY_HASH 保持同步）。
    private val EXTRA_REWARD_BY_HASH = mapOf(
        "f9b8a082e0636ddd16e0db10996f7075" to "30成长值",        // S级奖角标新图
        "dd5cbb95a87310caba102d71674fa4e3" to "400元宝",         // A级奖角标新图
        "441c58f8a016f64f4a05deb1c4df8e7d" to "50元宝",          // 2026-10-18 新图
        "af6bc141dd60e841055ac217f5716736" to "超前抢单券72小时", // 2026-10-18 A级奖新图
    )

    /** 奖品名三级查找：奖池全名 → 奖池哈希 → 人工补录表；都未命中记完整文件名（不丢线索） */
    private fun resolvePrizeName(
        fn: String,
        nameByFile: Map<String, String>,
        nameByHash: Map<String, String>,
    ): String {
        nameByFile[fn]?.let { return it }
        val base = fn.substringBefore('.')
        if (base.length > 13 && base.take(13).all { it.isDigit() }) {
            val hash = base.drop(13)
            if (hash.length == 32) {
                nameByHash[hash]?.let { return it }
                EXTRA_REWARD_BY_HASH[hash]?.let { return it }
            }
        }
        return "未映射($fn)"
    }

    private suspend fun runCollect(app: Context, cfg: AppConfig) {
        if (cfg.token.isBlank()) { LogBuffer.log("⚠️ 收元宝跳过：未配置 Token"); return }
        val api = apiFor(cfg)
        try {
            val q = api.yuanbaoPendingRecords()
            if (q.optJSONObject("status")?.optInt("code", -1) != 0) {
                LogBuffer.log("⚠️ 元宝乐园：待收查询失败 ${q.toString().take(120)}")
                return
            }
            val pend = q.optJSONObject("point") ?: org.json.JSONObject()
            val nPending = pend.optInt("count", 0)
            val ptsPending = pend.optInt("points", 0)
            val names = pend.optJSONArray("items")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("task_name") }
                    .joinToString("、")
            } ?: ""
            if (nPending <= 0) {
                LogBuffer.log("💰 元宝乐园：待收 0 笔，跳过收取（不推送）")
                return
            }
            val r = api.yuanbaoCollect()
            val code = r.optJSONObject("status")?.optInt("code", -1) ?: -1
            if (code == 0) {
                val got = r.optInt("point", 0)
                LogBuffer.log("✅ 元宝乐园收取成功：${nPending}笔（$names）本次 +$got 积分（待收合计 $ptsPending）")
                notify(app, cfg, "✅ 元宝乐园收取成功",
                    "待收 $nPending 笔：$names\n本次收取 +$got 积分（待收合计 $ptsPending）")
            } else {
                val m = r.optJSONObject("status")?.optString("msg", "未知") ?: "未知"
                LogBuffer.log("⚠️ 元宝乐园收取失败 code=$code: $m")
                notify(app, cfg, "⚠️ 元宝乐园收取失败", "code=$code $m")
            }
        } catch (e: Exception) {
            LogBuffer.log("⚠️ 元宝乐园收取异常: ${e.message?.take(40)}")
            notify(app, cfg, "⚠️ 元宝乐园收取异常", e.message ?: "")
        }
    }

    private fun apiFor(cfg: AppConfig): XiaochanApi =
        XiaochanApi(Location(0, "daily", "0", "0", 110101), cfg)

    /** 任务结果通知：本地通知 + 企微推送，复用监控的通知渠道与推送配置 */
    private fun notify(app: Context, cfg: AppConfig, title: String, body: String) {
        val helper = NotificationHelper(app)
        if (cfg.useLocalNotification) helper.pushGeneric(title, body)
        if (cfg.useWecomPush && cfg.wecomWebhookUrl.isNotBlank()) {
            helper.pushWecom(cfg.wecomWebhookUrl, "$title\n$body")
        }
    }
}
