package com.yourname.xiaocan.service

import com.yourname.xiaocan.data.api.XiaochanApi
import com.yourname.xiaocan.util.LogBuffer
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 权益抢券引擎 —— NAS 脚本 v4.9.x 抢券策略的 Kotlin 移植。
 *
 * 时序（对应脚本 wait_to_timestamp）：T-12s 唤醒 → NTP 校时 → RTT 采样 →
 * T-3.5s 两段式连接预热 → 各包按绝对时刻自旋定时齐射。
 *
 * 窗口（对应 fire_grab）：首轮 8 包 30ms 密排 [-30..+180]，追包 +300/+800/+1300
 * （500ms 间距防 50008 滑窗限流）；任一包 code=0/40024(重复) 即胜场停全部；
 * 降级模式（入场即过点）按序 110ms 错峰；场后按实测到达反推放券线。
 */
object VipGrabEngine {

    // ── 时序常量（与 NAS 脚本一致，改动前先看脚本变更记录）──
    val ARRIVAL_OFFSETS_MS_ARR = longArrayOf(-30, 0, 30, 60, 90, 120, 150, 180) // 首轮 8 包
    val REBATE_OFFSETS_MS_ARR = longArrayOf(-30, 40, 110)                       // 返利券：竞争小 3 包
    private val CATCHUP_OFFSETS_MS = longArrayOf(300, 800, 1300)                // 追包到达偏移
    private const val LATE_STAGGER_MS = 110L                                        // 降级错峰（>100ms 防连发窗口）
    private const val FIRE_TIMEOUT_MS = 2000L
    private const val WARM_AHEAD_MS = 3500L          // T-3.5s 预热
    private const val WAKE_AHEAD_MS = 12_000L        // T-12s 唤醒
    private const val MAX_TRUSTED_OFFSET_MS = 100.0  // Date 头截断噪声阈值

    /** 永久性拒绝码：再发包也不会成功，命中后立即停止本轮全部包 */
    private val TERMINAL_CODES = setOf(40017, 40030)  // 40017 vip等级不满足 / 40030 无剩余领取次数

    private val ntpServers = listOf(
        "ntp.aliyun.com", "ntp1.aliyun.com", "ntp.tencent.com", "cn.pool.ntp.org")

    /** 服务器时钟 - 本地时钟（毫秒），NTP 为主基准 */
    @Volatile
    private var serverOffsetMs: Long = 0L

    @Volatile
    private var timeSource: String? = null   // "ntp" / "date"

    fun serverNow(): Long = System.currentTimeMillis() + serverOffsetMs

    private fun log(msg: String) = LogBuffer.log(msg)

    // ── NTP 校时（对应 ntp_measure/ntp_refresh）──

    private data class NtpSample(val offsetMs: Double, val host: String)

    private fun ntpMeasure(timeoutMs: Int): List<NtpSample> {
        val out = CopyOnWriteArrayList<NtpSample>()
        val threads = ntpServers.map { host ->
            Thread {
                try {
                    val s = java.net.DatagramSocket()
                    s.soTimeout = timeoutMs
                    val buf = ByteArray(48)
                    buf[0] = 0x1b
                    val t0 = System.currentTimeMillis()
                    s.send(java.net.DatagramPacket(buf, buf.size, java.net.InetAddress.getByName(host), 123))
                    val recv = ByteArray(48)
                    val pkt = java.net.DatagramPacket(recv, recv.size)
                    s.receive(pkt)
                    val t3 = System.currentTimeMillis()
                    s.close()
                    if (recv.size < 48 || (recv[0].toInt() shr 6) == 3) return@Thread
                    fun tsAt(i: Int): Double {
                        val sec = ((recv[i].toLong() and 0xff) shl 24 or ((recv[i+1].toLong() and 0xff) shl 16)
                            or ((recv[i+2].toLong() and 0xff) shl 8) or (recv[i+3].toLong() and 0xff))
                        val frac = ((recv[i+4].toLong() and 0xff) shl 24 or ((recv[i+5].toLong() and 0xff) shl 16)
                            or ((recv[i+6].toLong() and 0xff) shl 8) or (recv[i+7].toLong() and 0xff)).toDouble()
                        return sec + frac / 4294967296.0 - 2208988800.0
                    }
                    val t1 = tsAt(32)
                    val t2 = tsAt(40)
                    // 标准 NTP 偏移公式 ((t1-t0)+(t2-t3))/2；本地时钟毫秒精度足够
                    val offSec = ((t1 - t0 / 1000.0) + (t2 - t3 / 1000.0)) / 2.0
                    out.add(NtpSample(offSec * 1000, host))
                } catch (_: Exception) {}
            }.also { it.isDaemon = true }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(timeoutMs + 300L) }
        return out
    }

    private fun Double.pow32(): Double = 4294967296.0

    /** NTP 校时：≥3 台取中位（2 台须极差 ≤80ms）。成功更新 serverOffsetMs，失败保留旧基准。 */
    fun ntpRefresh(): Boolean {
        val got = ntpMeasure(1500)
        if (got.isEmpty()) { log("⚠️ NTP 全部无响应"); return false }
        val vals = got.map { it.offsetMs }.sorted()
        val med = vals[vals.size / 2]
        if (vals.size < 2 || (vals.size == 2 && vals.last() - vals.first() > 80)) {
            log("⚠️ NTP 采样不足/不一致（${vals.size}台），不采纳")
            return false
        }
        val old = serverOffsetMs
        val medMs = Math.round(med)
        serverOffsetMs = medMs
        timeSource = "ntp"
        val d = medMs - old
        val drift = if (abs(d) > 5) "，较原值${if (d >= 0) "+" else ""}${d}ms" else ""
        log("🛰 NTP 校时: 偏差${medMs}ms（${vals.size}台一致）$drift")
        return true
    }

    // ── RTT 采样与预热（对应 measure_rtt/warm_pool）──

    private fun headProbe(api: XiaochanApi, timeoutSec: Double): Pair<Long, Long?> {
        val t0 = System.currentTimeMillis()
        val off = XiaochanApi.headProbeServerDate(timeoutSec)
        val t1 = System.currentTimeMillis()
        val rtt = t1 - t0
        return rtt to off
    }

    /** 8 次 HEAD 采样，返回中位 RTT 的单向延迟；NTP 缺席时 Date 头兜底（阈值内才采纳） */
    private fun measureRtt(api: XiaochanApi, deadlineMs: Long): Long {
        val rtts = mutableListOf<Long>()
        val offs = mutableListOf<Long>()
        for (i in 0 until 8) {
            if (serverNow() > deadlineMs) break
            try {
                val (rtt, off) = headProbe(api, 0.6)
                rtts.add(rtt)
                off?.let { offs.add(it) }
            } catch (_: Exception) {}
            Thread.sleep(20)
        }
        if (offs.isNotEmpty()) {
            val est = offs.max() + 1000.0 / (offs.size + 1)
            if (timeSource == "ntp") {
                if (abs(est - serverOffsetMs) > 150) {
                    log("⚠️ NTP 与 Date 头分歧过大（NTP${serverOffsetMs}ms vs Date${est}ms），仍按 NTP 基准")
                }
            } else if (abs(est) <= MAX_TRUSTED_OFFSET_MS) {
                serverOffsetMs = Math.round(est)
                timeSource = "date"
                log("⏰ [rtt] Date 头偏差 ${est}ms 已采纳")
            } else {
                log("⚠️ [rtt] Date 头偏差 ${est}ms 超阈值，保持 ${serverOffsetMs}ms")
            }
        }
        if (rtts.isEmpty()) return 150
        rtts.sort()
        val oneWay = rtts[rtts.size / 2] / 2
        log("⏱ RTT=${rtts[rtts.size / 2]}ms 单向=${oneWay}ms 偏差${serverOffsetMs}ms（采样${rtts.size}次）")
        return oneWay
    }

    /** 两段式预热：一段并发握手，二段复测稳态；返回稳态单向 ms，失败返回 null（保持预测值照发） */
    private fun warmPool(api: XiaochanApi, n: Int, deadlineMs: Long): Long? {
        fun pass(k: Int): List<Long> {
            val out = CopyOnWriteArrayList<Long>()
            val ths = (0 until k).map {
                Thread {
                    try { out.add(headProbe(api, 0.8).first) } catch (_: Exception) {}
                }.also { t -> t.isDaemon = true; t.start() }
            }
            ths.forEach { t -> while (t.isAlive && serverNow() < deadlineMs) Thread.sleep(20) }
            return out.toList()
        }
        val hs = pass(n).sorted()
        if (hs.isEmpty()) {
            log("🔥 连接预热: 0/$n 条握手失败，保持预测提前量，冷连接照发")
            return null
        }
        val steady = pass(minOf(hs.size, n)).sorted()
        if (steady.isEmpty()) {
            log("🔥 连接预热: ${hs.size}/$n 条就绪，二段复测无样本，保持预测提前量")
            return null
        }
        val hsMed = hs[hs.size / 2]; val stMed = steady[steady.size / 2]
        log("🔥 连接预热: ${hs.size}/$n 条就绪，握手中位${hsMed}ms 稳态中位${stMed}ms → 单向${stMed / 2}ms")
        return stMed / 2
    }

    /**
     * 等到最早一包应发送的时刻（对应脚本 wait_to_timestamp），返回实测单向延迟 ms。
     */
    fun waitToTimestamp(api: XiaochanApi, targetMs: Long, leadMs: Long, warmN: Int): Long {
        val wakeAt = targetMs - WAKE_AHEAD_MS
        while (true) {
            val rem = wakeAt - serverNow()
            if (rem <= 0) break
            if (rem > 5000) Thread.sleep(minOf(rem - 2000, 30_000))
            else Thread.sleep(minOf(rem, 200))
        }
        if (!ntpRefresh()) log("⚠️ 本场 NTP 失败，沿用既有基准（Date 头仅在基准缺失时兜底）")
        var latency = measureRtt(api, targetMs - 500)
        if (warmN > 0) {
            while (true) {
                val rem = (targetMs - WARM_AHEAD_MS) - serverNow()
                if (rem <= 0) break
                Thread.sleep(minOf(rem, 200))
            }
            if (serverNow() < targetMs - 600) {
                val w = warmPool(api, warmN, targetMs - 200)
                if (w != null) {
                    if (w > latency * 2 + 50) {
                        log("⚠️ 预热单向${w}ms 远超预测${latency}ms，判为污染，保持预测值")
                    } else {
                        latency = w
                    }
                }
            } else {
                log("⚠️ 距开抢过近，跳过连接预热")
            }
        }
        val fireAt = targetMs + leadMs - latency
        if (fireAt - serverNow() <= 0) {
            log("⚠️ 采样超时（单向${latency}ms），首发已过设计时刻，立即补救发包")
            return latency
        }
        while (serverNow() < fireAt) {
            val rem = fireAt - serverNow()
            if (rem > 50) Thread.sleep(rem - 20)
            else Thread.sleep(1)
        }
        return latency
    }

    // ── 多包齐射（对应 fire_grab）──

    data class Shot(val code: Int, val schedMs: Long, val realMs: Long, val catchup: Boolean)

    /**
     * 多包并发齐射。grabOne: 单包请求（返回原始 JSONObject）；
     * label/title 用于日志与企微推送；webhook 为空则只记日志。
     */
    fun fireGrab(
        grabOne: suspend () -> org.json.JSONObject,
        label: String,
        title: String,
        latencyMs: Long,
        offsets: LongArray = ARRIVAL_OFFSETS_MS_ARR,
        targetMs: Long,
        enableCatchup: Boolean = true,
        webhook: String?,
    ) {
        val results = ConcurrentHashMap<Int, Shot>()
        val lastMsgText = java.util.concurrent.atomic.AtomicReference("无响应")
        val stopFlag = AtomicBoolean(false)
        val won = AtomicBoolean(false)
        val oneWay = latencyMs

        val specs = mutableListOf<Triple<Int, Long, Boolean>>() // (包号, 到达偏移ms, 是否追包)
        offsets.forEachIndexed { i, off -> specs.add(Triple(i, off, false)) }
        if (enableCatchup) {
            CATCHUP_OFFSETS_MS.forEachIndexed { k, off -> specs.add(Triple(100 + k, off, true)) }
        }

        // 降级模式：入场时首包发送时刻已过 → 全部包按序 110ms 错峰（防 <10ms 连发触发 50008）
        val degradedEntry = serverNow()
        val degraded = (targetMs + offsets[0] - oneWay) < degradedEntry - 5

        runBlocking {
            val jobs = specs.map { (idx, relOff, isCatchup) ->
                launch(Dispatchers.Default + CoroutineName("grab-$idx")) {
                    if (stopFlag.get()) return@launch
                    var sendAt = targetMs + relOff - oneWay
                    if (degraded) {
                        sendAt = maxOf(sendAt, degradedEntry + idx * LATE_STAGGER_MS)
                    }
                    var rem = sendAt - serverNow()
                    if (rem > 5) {
                        if (rem > 8) Thread.sleep(rem - 3)
                        while (serverNow() < sendAt && !stopFlag.get()) Thread.sleep(1)
                    } else if (idx > 0) {
                        // 发送时刻已过：按序错峰再发
                        val staggerEnd = System.currentTimeMillis() + idx * LATE_STAGGER_MS
                        while (System.currentTimeMillis() < staggerEnd && !stopFlag.get()) Thread.sleep(10)
                    }
                    if (stopFlag.get()) return@launch
                    val sentLocal = System.currentTimeMillis()
                    val sentStr = java.text.SimpleDateFormat("HH:mm:ss.SSS").format(java.util.Date(serverNow()))
                    val tag = if (isCatchup) "#追包${idx - 99}" else "#包${idx + 1}"
                    val resp = try { grabOne() } catch (e: Exception) {
                        org.json.JSONObject().put("status", org.json.JSONObject().put("code", -999).put("msg", e.message ?: ""))
                    }
                    val cost = System.currentTimeMillis() - sentLocal
                    val code = resp.optJSONObject("status")?.optInt("code", -1) ?: -1
                    // 实测到达 = 发帧 + RTT/2（服务器时钟）；-999 挂起包不可信
                    val realArr = (sentLocal + cost / 2 + serverOffsetMs - targetMs)
                    results[idx] = Shot(code, relOff, realArr, isCatchup)
                    val msg = if (resp.toString().length > 90) resp.toString().take(90) else resp.toString()
                    val arrTxt = if (code != -999) "实到${realArr}ms" else "实到?(挂起)"
                    lastMsgText.set(msg)
                    log("$label [发$sentStr 耗时${cost}ms] $tag 计划${relOff}ms $arrTxt: $msg")

                    if (code == 0) {
                        stopFlag.set(true)
                        if (won.compareAndSet(false, true)) {
                            log("🎉 $label $tag 命中（实到${realArr}ms）")
                            VipGrabHooks.pushWecom(webhook, "$title\n结果：已抢到! $tag 实到${realArr}ms")
                        }
                    } else if (code == 40024) {
                        stopFlag.set(true)
                        val mtext = resp.optJSONObject("status")?.optString("msg", "") ?: ""
                        if ("重复" in mtext) {
                            if (won.compareAndSet(false, true)) {
                                VipGrabHooks.pushWecom(webhook, "$title\n结果：已抢到! $tag（服务器提示重复领取）")
                            }
                        } else if (won.compareAndSet(false, true)) {
                            VipGrabHooks.pushWecom(webhook, "$title\n结果：今日已领过")
                        }
                    } else if (code in TERMINAL_CODES) {
                        // 永久性拒绝（vip 等级不满足/当日无剩余次数）：继续发包无意义，立即停发
                        stopFlag.set(true)
                    }
                    // 40021/40026/50008/-999 → 继续（其余包仍按预排执行）
                }
            }
            jobs.forEach { it.join() }
        }

        val summary = inferReleaseLine(results.values.toList())
        log("📊 $label 场后分析: $summary")
        if (!won.get()) {
            VipGrabHooks.pushWecom(webhook, "$title\n结果：未抢到（${lastMsgText.get()}）\n$summary")
        }
    }

    /** 场后放券线反推（对应脚本 infer_release_line）：末条 40026 与首条 40021/0 之间 */
    fun inferReleaseLine(shots: List<Shot>): String {
        val pts = shots.filter { it.code != -999 }.map { it.realMs to it.code }.sortedBy { it.first }
        if (pts.isEmpty()) return "无有效响应，无法推断放券线"
        val notYet = pts.filter { it.second == 40026 }.map { it.first }
        val gone = pts.filter { it.second == 40021 }.map { it.first }
        val wins = pts.filter { it.second == 0 || it.second == 40024 }.map { it.first }
        val parts = mutableListOf<String>()
        if (notYet.isNotEmpty() && (gone.isNotEmpty() || wins.isNotEmpty())) {
            val lo = notYet.max(); val hi = (gone + wins).min()
            if (lo < hi) parts.add("放券线∈($lo,$hi)ms")
            else parts.add("包间时延噪声大(未开始@$lo 晚于已抢完@$hi)")
        } else if (notYet.isNotEmpty()) {
            parts.add("放券线>${notYet.max()}ms（本轮全部太早）")
        } else if (gone.isNotEmpty() || wins.isNotEmpty()) {
            parts.add("放券线<${(gone + wins).min()}ms（放得早，本轮全部迟到）")
        }
        if (wins.isNotEmpty()) parts.add("命中@${wins.min()}ms")
        val errs = shots.filter { it.code != -999 && !it.catchup }.map { it.realMs - it.schedMs }
        if (errs.size >= 3) {
            val m = errs.average()
            val sd = sqrt(errs.map { (it - m) * (it - m) }.average())
            parts.add("到达误差均值${m}ms σ${sd}ms")
        }
        return parts.joinToString("，")
    }
}

/** 引擎对外钩子（推送），由 MonitorService 注入实现，避免引擎直接依赖 NotificationHelper */
object VipGrabHooks {
    @Volatile
    var pushWecom: (url: String?, content: String) -> Unit = { _, _ -> }
}
