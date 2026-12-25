package com.yourname.xiaocan.autoreview

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 外卖平台网页账号（美团 / 饿了么 / 京东）。
 * Cookie 只存在 App 私有 SharedPreferences 里；换账号时整组恢复。
 *
 * v375：账号按平台隔离。历史实现是全局一份列表 + 一个全局 activeId，
 * 饿了么保存的账号会混进美团列表（SavedWebAccount 没有 platform 字段），
 * 在饿了么切账号还会把美团的全局 activeId 顶掉。现在：
 * - 账号统一仍存在同一个 "accounts" 数组里（迁移简单），但每条带 platform 字段，
 *   load/upsert 只在各自平台内匹配和过滤；
 * - activeId / stale 标记按平台分开存 key（active_id_mt / active_id_ele / active_id_jd）。
 */
data class SavedWebAccount(
    val id: String,
    val name: String,
    /** 平台：1=美团 2=饿了么 3=京东，取值 PlatformAdapters.MT/ELE/JD */
    val platform: Int,
    /** url -> Cookie 头，例如 https://h5.waimai.meituan.com/... -> "token=...; userId=..." */
    val cookies: Map<String, String>,
    val savedAt: Long,
)

object WebAccountStore {
    private const val PREFS = "web_accounts"
    private const val KEY_ACCOUNTS = "accounts"

    /**
     * activeId / stale 标记的存储 key 按平台加后缀。
     * 必须分平台：三个平台各自的「当前账号」「快照已过期」互不可见，
     * 否则在饿了么切一次账号，美团的 activeId 就被改写了。
     */
    private fun activeKey(platform: Int) = "active_id_" + platformSuffix(platform)
    private fun staleKey(platform: Int) = "stale_account_id_" + platformSuffix(platform)

    private fun platformSuffix(platform: Int) = when (platform) {
        PlatformAdapters.ELE -> "ele"
        PlatformAdapters.JD -> "jd"
        else -> "mt"
    }

    /**
     * 「快照已过期」标记：WebView 被服务端弹回登录页时写入对应平台+账号 id。
     * 关键在于持久化——用户跳去短信 App 看验证码时进程常被杀，回来 Activity 重建，
     * onCreate 只有靠这个标记才知道「不能再把旧快照回填进 Cookie」，
     * 否则会把刚登录成功的新会话冲掉，又回到未登录。
     * 快照被更新（updateCookies/upsert）或账号被删除时清除。
     */

    /** 读取某个平台的账号列表（按 platform 过滤）。 */
    fun load(context: Context, platform: Int): List<SavedWebAccount> =
        loadAll(context).filter { it.platform == platform }

    /**
     * 旧数据迁移：v375 之前保存的账号没有 platform 字段，按快照 Cookie 里
     * 出现的域推断归属平台——含 waimai.meituan.com → 美团；含 ele.me → 饿了么；
     * 含 jd.com → 京东；都判断不出（比如空快照）→ 归美团（历史账号绝大多数是美团）。
     * 推断结果随下一次 saveAll 落盘，只发生一次。
     */
    private fun inferPlatform(cookies: Map<String, String>): Int {
        val joined = cookies.keys.joinToString("\n").lowercase()
        return when {
            joined.contains("waimai.meituan.com") -> PlatformAdapters.MT
            joined.contains("ele.me") -> PlatformAdapters.ELE
            joined.contains("jd.com") -> PlatformAdapters.JD
            else -> PlatformAdapters.MT
        }
    }

    /**
     * 读出全部平台的账号（含迁移）。旧条目 platform 缺失时补推断并立即写回，
     * 这样迁移只做一次，后续读写都拿到带 platform 的完整数据。
     */
    private fun loadAll(context: Context): MutableList<SavedWebAccount> {
        val raw = prefs(context).getString(KEY_ACCOUNTS, null)
            ?: return mutableListOf()
        val list = mutableListOf<SavedWebAccount>()
        var migrated = false
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cookieObj = o.optJSONObject("cookies") ?: JSONObject()
                val cookies = buildMap {
                    cookieObj.keys().forEach { k ->
                        val v = cookieObj.optString(k)
                        if (v.isNotBlank()) put(k, v)
                    }
                }
                // 旧数据没有 platform 字段（optInt 默认 0），按 Cookie 域推断补齐
                var platform = o.optInt("platform", 0)
                if (platform != PlatformAdapters.MT &&
                    platform != PlatformAdapters.ELE &&
                    platform != PlatformAdapters.JD
                ) {
                    platform = inferPlatform(cookies)
                    migrated = true
                }
                val account = SavedWebAccount(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    platform = platform,
                    cookies = cookies,
                    savedAt = o.optLong("savedAt"),
                )
                if (account.id.isNotBlank() && account.name.isNotBlank()) list.add(account)
            }
        } catch (_: Exception) {
            return mutableListOf()
        }
        if (migrated) saveAll(context, list)
        return list
    }

    /**
     * 按 name 匹配的保存/更新（手动「保存当前账号」用），只在同一平台内匹配——
     * 美团和饿了么各存一个「账号1」互不覆盖。
     * 注意：自动刷新快照不要走这里——重名账号会互相覆盖，导致快照一直是旧会话；
     * 自动路径请用 [updateCookies]（按 id 匹配）。
     */
    fun upsert(
        context: Context,
        platform: Int,
        name: String,
        cookies: Map<String, String>,
    ): SavedWebAccount {
        val list = loadAll(context)
        val trimmed = name.trim().ifEmpty { "未命名账号" }
        val existing = list.firstOrNull { it.platform == platform && it.name == trimmed }
        val account = SavedWebAccount(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = trimmed,
            platform = platform,
            cookies = cookies,
            savedAt = System.currentTimeMillis(),
        )
        if (existing != null) {
            list[list.indexOf(existing)] = account
        } else {
            list.add(account)
        }
        saveAll(context, list)
        setActiveId(context, platform, account.id)
        // 手动保存说明用户认定这组 Cookie 可用，快照不再是「过期」状态
        clearStale(context, platform, account.id)
        return account
    }

    /**
     * 按 id 更新账号 Cookie（登录成功后自动落库用）。
     * 旧实现按 name upsert：两个账号重名时会把 A 的新会话写进 B 的快照（或反之），
     * 快照永远是旧的。这里按「平台 + 唯一 id」定位，不改变名字，也不动 activeId。
     * 快照更新即视为「不再过期」，顺带清掉该平台的 stale 标记。
     * @return 更新后的账号；id 不存在（已被删除）返回 null。
     */
    fun updateCookies(
        context: Context,
        platform: Int,
        id: String,
        cookies: Map<String, String>,
    ): SavedWebAccount? {
        val list = loadAll(context)
        val index = list.indexOfFirst { it.platform == platform && it.id == id }
        if (index < 0) return null
        val updated = list[index].copy(
            cookies = cookies,
            savedAt = System.currentTimeMillis(),
        )
        list[index] = updated
        saveAll(context, list)
        clearStale(context, platform, id)
        return updated
    }

    fun delete(context: Context, platform: Int, id: String) {
        val list = loadAll(context).filterNot { it.platform == platform && it.id == id }
        saveAll(context, list)
        if (activeId(context, platform) == id) setActiveId(context, platform, null)
        clearStale(context, platform, id)
    }

    fun markStale(context: Context, platform: Int, id: String) {
        prefs(context).edit().putString(staleKey(platform), id).apply()
    }

    fun staleAccountId(context: Context, platform: Int): String? =
        prefs(context).getString(staleKey(platform), null)?.takeIf { it.isNotBlank() }

    fun clearStale(context: Context, platform: Int, id: String?) {
        val current = staleAccountId(context, platform) ?: return
        if (id == null || current == id) {
            prefs(context).edit().remove(staleKey(platform)).apply()
        }
    }

    fun activeId(context: Context, platform: Int): String? =
        prefs(context).getString(activeKey(platform), null)?.takeIf { it.isNotBlank() }

    fun setActiveId(context: Context, platform: Int, id: String?) {
        prefs(context).edit().putString(activeKey(platform), id).apply()
    }

    private fun saveAll(context: Context, list: List<SavedWebAccount>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("name", a.name)
                put("platform", a.platform)
                put("savedAt", a.savedAt)
                put("cookies", JSONObject().apply {
                    a.cookies.forEach { (k, v) -> put(k, v) }
                })
            })
        }
        prefs(context).edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
