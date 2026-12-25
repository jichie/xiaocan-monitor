package com.yourname.xiaocan.data.store

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.yourname.xiaocan.data.model.AppConfig
import com.yourname.xiaocan.data.model.ThemeMode
import com.yourname.xiaocan.data.model.VoucherReminderChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "app_config")

class AppConfigStore(private val context: Context) {
    private object Keys {
        val MAX_NET_PRICE = doublePreferencesKey("max_net_price")
        val MIN_NET_PRICE = doublePreferencesKey("min_net_price")
        val MAX_DISTANCE = intPreferencesKey("max_distance")
        val CHECK_INTERVAL = intPreferencesKey("check_interval")
        val WECOM_WEBHOOK = stringPreferencesKey("wecom_webhook")
        val BLACKLIST = stringPreferencesKey("blacklist")
        val FILTER_PLATFORMS = stringPreferencesKey("filter_platforms")
        val USE_LOCAL_NOTI = booleanPreferencesKey("use_local_noti")
        val USE_WECOM_PUSH = booleanPreferencesKey("use_wecom_push")
        val USE_ROOT_SWITCH = booleanPreferencesKey("use_root_switch")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_GRAB = booleanPreferencesKey("auto_grab")
        val MIN_GRAB_NET_PRICE = doublePreferencesKey("min_grab_net_price")
        val MAX_GRAB_NET_PRICE = doublePreferencesKey("max_grab_net_price")
        val GRAB_PLATFORMS = stringPreferencesKey("grab_platforms")
        val GRAB_WECOM_PUSH = booleanPreferencesKey("grab_wecom_push")
        val GRAB_KEYWORDS = stringPreferencesKey("grab_keywords")
        val VOUCHER_DEADLINE_REMINDER = booleanPreferencesKey("voucher_deadline_reminder")
        val VOUCHER_REMINDER_CHANNEL = stringPreferencesKey("voucher_reminder_channel")
        val ENABLE_FEED = booleanPreferencesKey("enable_feed")
        val DAILY_SIGN_IN = booleanPreferencesKey("daily_sign_in")
        val GRAB_BRAND_CARD = booleanPreferencesKey("grab_brand_card")
        val GRAB_MUSIC_MEMBER = booleanPreferencesKey("grab_music_member")
        val GRAB_FREE_ORDER = booleanPreferencesKey("grab_free_order")
        val GRAB_REBATE_CARD = booleanPreferencesKey("grab_rebate_card")
        val DAILY_LOTTERY = booleanPreferencesKey("daily_lottery")
        val LOTTERY_TARGET_COUNT = intPreferencesKey("lottery_target_count")
        val LOTTERY_HOUR = intPreferencesKey("lottery_hour")
        val LOTTERY_MINUTE = intPreferencesKey("lottery_minute")
        val DAILY_COLLECT_YUANBAO = booleanPreferencesKey("daily_collect_yuanbao")
        val COLLECT_HOUR = intPreferencesKey("collect_hour")
        val COLLECT_MINUTE = intPreferencesKey("collect_minute")
        val SIGN_IN_HOUR = intPreferencesKey("sign_in_hour")
        val SIGN_IN_MINUTE = intPreferencesKey("sign_in_minute")
        val TOKEN = stringPreferencesKey("token")
        val USER_ID = stringPreferencesKey("user_id")
        val SILK_ID = intPreferencesKey("silk_id")
    }

    val configFlow: Flow<AppConfig> = context.dataStore.data.map { prefs ->
        AppConfig(
            maxNetPrice = prefs[Keys.MAX_NET_PRICE] ?: 6.0,
            minNetPrice = prefs[Keys.MIN_NET_PRICE] ?: 0.01,
            maxDistance = prefs[Keys.MAX_DISTANCE] ?: 5000,
            checkInterval = prefs[Keys.CHECK_INTERVAL] ?: 480,
            wecomWebhookUrl = prefs[Keys.WECOM_WEBHOOK] ?: "",
            blacklist = (prefs[Keys.BLACKLIST] ?: "威视康,美瞳,成人用品,情趣").split(",").filter { it.isNotBlank() },
            filterPlatforms = (prefs[Keys.FILTER_PLATFORMS] ?: "美团,饿了么,京东").split(",").filter { it.isNotBlank() },
            useLocalNotification = prefs[Keys.USE_LOCAL_NOTI] ?: true,
            useWecomPush = prefs[Keys.USE_WECOM_PUSH] ?: true,
            useRootNetworkSwitch = prefs[Keys.USE_ROOT_SWITCH] ?: false,
            // 脏值（如手工改库/版本残留）不让配置流崩溃
            themeMode = prefs[Keys.THEME_MODE]?.let { m -> runCatching { ThemeMode.valueOf(m) }.getOrNull() } ?: ThemeMode.SYSTEM,
            autoGrab = prefs[Keys.AUTO_GRAB] ?: false,
            minGrabNetPrice = prefs[Keys.MIN_GRAB_NET_PRICE] ?: 0.01,
            maxGrabNetPrice = prefs[Keys.MAX_GRAB_NET_PRICE] ?: 6.0,
            grabPlatforms = (prefs[Keys.GRAB_PLATFORMS] ?: "美团,饿了么,京东").split(",").filter { it.isNotBlank() },
            grabWecomPush = prefs[Keys.GRAB_WECOM_PUSH] ?: true,
            grabKeywords = (prefs[Keys.GRAB_KEYWORDS] ?: "").split(",").filter { it.isNotBlank() },
            voucherDeadlineReminder = prefs[Keys.VOUCHER_DEADLINE_REMINDER] ?: true,
            voucherReminderChannel = prefs[Keys.VOUCHER_REMINDER_CHANNEL]?.let { runCatching { VoucherReminderChannel.valueOf(it) }.getOrNull() } ?: VoucherReminderChannel.WECOM,
            enableFeedFetch = prefs[Keys.ENABLE_FEED] ?: true,
            dailySignIn = prefs[Keys.DAILY_SIGN_IN] ?: true,
            grabBrandCard = prefs[Keys.GRAB_BRAND_CARD] ?: true,
            grabMusicMember = prefs[Keys.GRAB_MUSIC_MEMBER] ?: true,
            grabFreeOrder = prefs[Keys.GRAB_FREE_ORDER] ?: true,
            grabRebateCard = prefs[Keys.GRAB_REBATE_CARD] ?: true,
            dailyLottery = prefs[Keys.DAILY_LOTTERY] ?: true,
            lotteryTargetCount = (prefs[Keys.LOTTERY_TARGET_COUNT] ?: 10).coerceIn(1, 30),
            lotteryHour = (prefs[Keys.LOTTERY_HOUR] ?: 8).coerceIn(0, 23),
            lotteryMinute = (prefs[Keys.LOTTERY_MINUTE] ?: 0).coerceIn(0, 59),
            dailyCollectYuanbao = prefs[Keys.DAILY_COLLECT_YUANBAO] ?: true,
            collectHour = (prefs[Keys.COLLECT_HOUR] ?: 20).coerceIn(0, 23),
            collectMinute = (prefs[Keys.COLLECT_MINUTE] ?: 5).coerceIn(0, 59),
            signInHour = (prefs[Keys.SIGN_IN_HOUR] ?: 12).coerceIn(0, 23),
            signInMinute = (prefs[Keys.SIGN_IN_MINUTE] ?: 0).coerceIn(0, 59),
            token = prefs[Keys.TOKEN] ?: "",
            userId = prefs[Keys.USER_ID] ?: "",
            silkId = prefs[Keys.SILK_ID] ?: 0,
        )
    }

    suspend fun saveConfig(config: AppConfig) {
        context.dataStore.edit {
            it[Keys.MAX_NET_PRICE] = config.maxNetPrice
            it[Keys.MIN_NET_PRICE] = config.minNetPrice
            it[Keys.MAX_DISTANCE] = config.maxDistance
            it[Keys.CHECK_INTERVAL] = config.checkInterval
            it[Keys.WECOM_WEBHOOK] = config.wecomWebhookUrl
            it[Keys.BLACKLIST] = config.blacklist.joinToString(",")
            it[Keys.FILTER_PLATFORMS] = config.filterPlatforms.joinToString(",")
            it[Keys.USE_LOCAL_NOTI] = config.useLocalNotification
            it[Keys.USE_WECOM_PUSH] = config.useWecomPush
            it[Keys.USE_ROOT_SWITCH] = config.useRootNetworkSwitch
            it[Keys.THEME_MODE] = config.themeMode.name
            it[Keys.AUTO_GRAB] = config.autoGrab
            it[Keys.MIN_GRAB_NET_PRICE] = config.minGrabNetPrice
            it[Keys.MAX_GRAB_NET_PRICE] = config.maxGrabNetPrice
            it[Keys.GRAB_PLATFORMS] = config.grabPlatforms.joinToString(",")
            it[Keys.GRAB_WECOM_PUSH] = config.grabWecomPush
            it[Keys.GRAB_KEYWORDS] = config.grabKeywords.joinToString(",")
            it[Keys.VOUCHER_DEADLINE_REMINDER] = config.voucherDeadlineReminder
            it[Keys.VOUCHER_REMINDER_CHANNEL] = config.voucherReminderChannel.name
            it[Keys.ENABLE_FEED] = config.enableFeedFetch
            it[Keys.DAILY_SIGN_IN] = config.dailySignIn
            it[Keys.GRAB_BRAND_CARD] = config.grabBrandCard
            it[Keys.GRAB_MUSIC_MEMBER] = config.grabMusicMember
            it[Keys.GRAB_FREE_ORDER] = config.grabFreeOrder
            it[Keys.GRAB_REBATE_CARD] = config.grabRebateCard
            it[Keys.DAILY_LOTTERY] = config.dailyLottery
            it[Keys.LOTTERY_TARGET_COUNT] = config.lotteryTargetCount
            it[Keys.LOTTERY_HOUR] = config.lotteryHour
            it[Keys.LOTTERY_MINUTE] = config.lotteryMinute
            it[Keys.DAILY_COLLECT_YUANBAO] = config.dailyCollectYuanbao
            it[Keys.COLLECT_HOUR] = config.collectHour
            it[Keys.COLLECT_MINUTE] = config.collectMinute
            it[Keys.SIGN_IN_HOUR] = config.signInHour
            it[Keys.SIGN_IN_MINUTE] = config.signInMinute
            it[Keys.TOKEN] = config.token
            it[Keys.USER_ID] = config.userId
            it[Keys.SILK_ID] = config.silkId
        }
    }
}
