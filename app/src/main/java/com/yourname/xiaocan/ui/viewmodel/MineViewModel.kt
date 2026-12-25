package com.yourname.xiaocan.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yourname.xiaocan.data.api.AccountInfo
import com.yourname.xiaocan.data.api.CardNumberInfo
import com.yourname.xiaocan.data.api.RedPack
import com.yourname.xiaocan.data.api.UserCard
import com.yourname.xiaocan.data.api.WithdrawRecord
import com.yourname.xiaocan.data.repository.XiaochanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * 「我的」页聚合状态：账号 / 蚕豆余额 / 提现记录 / 卡券 / 红包各持独立 data 与 error，
 * 单个接口失败只影响自己的板块（显示错误条 + 重试），不拖垮整页。
 * data 为 null 且 error 为 null 表示尚未拉取到。
 * 蚕豆余额唯一来源：GetClientUserInfo 的 user_info.silk（分，即返现金额，1400 → 14.00）；
 * UserTaskV2 的 yb_point 是元宝/积分、不是返现，相关调用已整体删除。
 */
data class MineUiState(
    val loading: Boolean = true,
    /** 未配置 token/userId/silkId 时置位：所有板块都不发请求，避免必失败的调用 */
    val authMissing: Boolean = false,
    val account: AccountInfo? = null,
    val accountError: String? = null,
    /** 提现记录：折叠区懒加载，首次展开才拉取，收起不清缓存 */
    val withdraws: List<WithdrawRecord>? = null,
    val withdrawError: String? = null,
    /** 提现记录折叠区是否展开（默认折叠） */
    val withdrawExpanded: Boolean = false,
    /** 折叠区记录加载中 */
    val withdrawLoading: Boolean = false,
    /** 提现请求进行中（确认框/按钮置灰防重复提交） */
    val withdrawing: Boolean = false,
    val cards: List<UserCard>? = null,
    /** GetUserCardNumber 汇总（可用 / 即将过期），与明细列表互补校验 */
    val cardNumber: CardNumberInfo? = null,
    val cardsError: String? = null,
    val redPackNum: Int? = null,
    /** 未使用红包（GetAppRedPackList → unused_items，官方「我的红包-未使用」标签页同源，与 num 一致） */
    val redPacksUnused: List<RedPack>? = null,
    /** 已使用/已过期红包（GetAppRedPackList → used_items，官方「已使用/已过期」标签页同源） */
    val redPacksUsed: List<RedPack>? = null,
    val redPackError: String? = null,
    /** 轻提示计数：变化时弹 snackbarMessage（已刷新 / 提现成功 / 提现失败） */
    val snackbarTick: Int = 0,
    val snackbarMessage: String? = null,
)

/**
 * 「我的」页 ViewModel。与 MainViewModel 分离：资产查询是一次性并发拉取，
 * 与监控/抢单的生命周期无关，塞进 MainViewModel 只会越堆越大。
 */
class MineViewModel(
    private val repository: XiaochanRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(MineUiState())
    val uiState: StateFlow<MineUiState> = _uiState.asStateFlow()

    // 刷新标志独立于 UiState：PullToRefreshBox 只认它，任何异常路径都由
    // refresh() 的 finally 归位，避免指示器悬停
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    init {
        // 仅 App 启动（Activity 创建本 ViewModel）时自动刷新这一次；
        // viewModels 是 Activity 级单例，之后切 tab 不会再触发，只靠下拉手动刷新
        refresh()
    }

    private fun toast(msg: String) {
        _uiState.value = _uiState.value.copy(
            snackbarTick = _uiState.value.snackbarTick + 1,
            snackbarMessage = msg,
        )
    }

    /**
     * 并发拉取各板块。每个调用独立 safeCatching，单个失败只写自己的 error，
     * 不会让 coroutineScope 提前崩掉；try/finally 保证 isRefreshing 必归位
     * （此前悬停根因：任一板块抛出未捕获异常会中断整个 flow，finally 缺失）。
     */
    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val cfg = repository.currentConfig()
                if (cfg.token.isBlank() || cfg.userId.isBlank() || cfg.silkId == 0) {
                    _uiState.value = _uiState.value.copy(loading = false, authMissing = true)
                    return@launch
                }
                val api = repository.accountApi()
                coroutineScope {
                    val acc = async { safeCatching { api.fetchAccountInfo() } }
                    // 卡券明细与数量汇总同服务，合并成一个任务：要么都有要么都错
                    val cards = async { safeCatching { api.fetchUserCards() to api.fetchCardNumber() } }
                    // 红包数量与明细同属 RedPackService，合并成一个任务：要么都有要么都错。
                    // 明细用官方「我的红包」页接口 GetAppRedPackList（unused/used 两组）
                    val red = async { safeCatching { api.fetchRedPackNum() to api.fetchAppRedPacks() } }
                    // 提现记录懒加载：折叠区展开时才随整页刷新；收起时保留已缓存数据
                    val wd = if (_uiState.value.withdrawExpanded) {
                        async { safeCatching { api.fetchWithdrawList() } }
                    } else null

                    val accR = acc.await()
                    val cardsR = cards.await()
                    val redR = red.await()
                    val wdR = wd?.await()
                    var next = _uiState.value.copy(
                        loading = false,
                        authMissing = false,
                        account = accR.getOrNull(),
                        accountError = accR.exceptionOrNull()?.let { "账号信息拉取失败：${msgOf(it)}" },
                        cards = cardsR.getOrNull()?.first,
                        cardNumber = cardsR.getOrNull()?.second,
                        cardsError = cardsR.exceptionOrNull()?.let { "卡券拉取失败：${msgOf(it)}" },
                        redPackNum = redR.getOrNull()?.first,
                        redPacksUnused = redR.getOrNull()?.second?.unused,
                        redPacksUsed = redR.getOrNull()?.second?.used,
                        redPackError = redR.exceptionOrNull()?.let { "红包拉取失败：${msgOf(it)}" },
                    )
                    if (wdR != null) {
                        next = next.copy(
                            // 拉回后只保留最近两天的记录（用户只关心近期到账）
                            withdraws = wdR.getOrNull()?.let(::filterRecentWithdraws),
                            withdrawError = wdR.exceptionOrNull()?.let { "提现记录拉取失败：${msgOf(it)}" },
                        )
                    }
                    _uiState.value = next
                }
                toast("已刷新")
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    /**
     * 折叠区开关：首次展开触发懒加载；收起只翻转标志、不清缓存，
     * 再展开不重复请求。凭证缺失时不发请求（authMissing 横幅已提示）。
     */
    fun toggleWithdrawSection() {
        val s = _uiState.value
        val expanding = !s.withdrawExpanded
        _uiState.value = s.copy(withdrawExpanded = expanding)
        if (expanding && s.withdraws == null && s.withdrawError == null && !s.authMissing) {
            loadWithdraws()
        }
    }

    private fun loadWithdraws() {
        if (_uiState.value.withdrawLoading) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(withdrawLoading = true)
            try {
                val api = repository.accountApi()
                val r = safeCatching { api.fetchWithdrawList() }
                _uiState.value = _uiState.value.copy(
                    // 失败保留旧缓存，避免一次抖动把已展示的记录清掉；
                    // 成功时同样只保留最近两天
                    withdraws = r.getOrNull()?.let(::filterRecentWithdraws) ?: _uiState.value.withdraws,
                    withdrawError = r.exceptionOrNull()?.let { "提现记录拉取失败：${msgOf(it)}" },
                )
            } finally {
                _uiState.value = _uiState.value.copy(withdrawLoading = false)
            }
        }
    }

    /**
     * 提现记录只保留最近两天（今天 + 昨天）：createTime >= 昨天 0 点。
     * 用户只关心近期到账记录，历史旧提现不再展示。
     * createTime 已由 AccountApi.toMillis 归一化为毫秒。
     */
    private fun filterRecentWithdraws(list: List<WithdrawRecord>): List<WithdrawRecord> {
        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        // 今天 0 点往前推一天 = 昨天 0 点，早于它的记录全部丢弃
        return list.filter { it.createTime >= todayStart - 24L * 60 * 60 * 1000 }
    }

    /**
     * 发起提现。silk 参数取 user_info.silk 的原始分值（蚕豆=返现金额口径，
     * 官方接口要求整数分，不做任何换算）。
     * 成功后补拉账号信息（最新余额在其中）+ 提现记录，并 toast 提示；
     * 失败原因走 toast 与折叠区错误条。
     */
    fun withdraw() {
        val s = _uiState.value
        if (s.withdrawing || s.authMissing) return
        val silkFen = s.account?.silk ?: 0L
        if (silkFen <= 0L) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(withdrawing = true)
            try {
                val api = repository.accountApi()
                api.clientWithdraw(silkFen.toInt())
                // 提现只影响资产与记录，卡券/红包不必整页刷
                val accR = safeCatching { api.fetchAccountInfo() }
                val wdR = safeCatching { api.fetchWithdrawList() }
                _uiState.value = _uiState.value.copy(
                    account = accR.getOrNull() ?: _uiState.value.account,
                    withdraws = wdR.getOrNull()?.let(::filterRecentWithdraws) ?: _uiState.value.withdraws,
                )
                toast("提现成功")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("提现失败：${msgOf(e)}")
                _uiState.value = _uiState.value.copy(
                    withdrawError = "提现失败：${msgOf(e)}",
                )
            } finally {
                _uiState.value = _uiState.value.copy(withdrawing = false)
            }
        }
    }

    private fun msgOf(e: Throwable): String = (e.message ?: e.javaClass.simpleName).take(80)

    class Factory(
        private val repository: XiaochanRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MineViewModel::class.java)) {
                return MineViewModel(repository) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}

/**
 * suspend 版 runCatching：取消异常必须透传，否则停止刷新时挂起中的请求会
 * 被「吞成失败」污染错误条。
 */
private suspend fun <T> safeCatching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
