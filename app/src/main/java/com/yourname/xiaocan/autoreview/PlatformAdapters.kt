package com.yourname.xiaocan.autoreview

import org.json.JSONArray
import org.json.JSONObject

/**
 * 外卖平台差异集中在这里。
 *
 * 依据（平台页面 DOM 结构与脚本契约）：
 * - 美团：dec_mt_mt_common.js（getAuthValue/getKV/getShopName/getOrderId）、
 *         dec_step_two_mt_auth.js（getInfo 先点 .order-info-item-spread；
 *         s = getHtmlContent() 页面 innerText）
 * - 饿了么：dec_step_two_ele_auth.js（getInfo 先调 expandedInfo()；
 *           s = JSON.stringify(getElmJson())）、dec_detail_elem.js
 *           （店铺信息在 [data-nav-info*="storeInfo"] 的 JSON 里）
 * - 京东：dec_step_two_jd_auth.js（s = JSON.stringify(getFoodJson())）、
 *         dec_detail_jd.js（店名 [class*="name___"]，店铺 id 在 venderId 里）
 *
 * 美团分支的行为必须与既有的、已跑通实现保持一致，改动只允许影响饿了么/京东。
 */
object PlatformAdapters {

    const val MT = 1
    const val ELE = 2
    const val JD = 3

    /** 订单列表页 URL，与官方 order_list_url.json 一致。 */
    fun orderListUrl(storePlatform: Int): String = when (storePlatform) {
        ELE -> "https://h5.ele.me/minisite/pages/order-list/index"
        JD -> "https://trade.m.jd.com/order/orderlist_jdm.shtml"
        else -> "https://h5.waimai.meituan.com/waimai/mindex/olist"
    }

    /** 平台名，用于日志与确认弹窗标题。 */
    fun name(storePlatform: Int): String = when (storePlatform) {
        ELE -> "饿了么"
        JD -> "京东"
        else -> "美团"
    }

    /** 详情页 URL 里可能出现的订单号参数名（官方 getOrderId / getParameterByName）。 */
    fun orderIdUrlKeys(storePlatform: Int): List<String> = when (storePlatform) {
        ELE -> listOf("order_id", "orderId", "orderid")
        JD -> listOf("orderId", "order_id", "orderid")
        else -> listOf("mtOrderViewId", "order_id", "orderId", "orderid")
    }

    /** 详情页 URL 判定用的关键字。 */
    fun detailUrlHints(storePlatform: Int): List<String> = when (storePlatform) {
        ELE -> listOf("order_id", "orderId", "orderid", "/order/")
        JD -> listOf("orderId", "order_id", "orderid", "orderdetail", "orderDetail")
        // 保持与改动前的三个 contains 判定逐字一致（带 '='），实现零差异
        else -> listOf("mtOrderViewId", "order_id=", "orderId=")
    }

    /**
     * 订单信息展开按钮选择器（官方 getInfo 的第一步）。
     * 美团是 .order-info-item-spread；饿了么走 expandedInfo()。
     * 饿了么的选择器在解密的 eleme auth 脚本里没有内联，这里按页面常见结构给保守候选。
     */
    fun expanderSelectors(storePlatform: Int): List<String> = when (storePlatform) {
        // 饿了么官方 getInfo 第一步是调 expandedInfo()（dec_step_two_ele_auth.js:1），
        // 那是个注入的全局函数；我们 WebView 里没有，所以先试调用、再退回 DOM 候选。
        ELE -> listOf("__xcCallExpandedInfo",)
        // 京东官方 getInfo 不展开（dec_step_two_jd_auth.js:1 直接轮询 getAuthValue），
        // 但官方靠注入环境的 getFoodJson() 取数，我们只能读 DOM——订单详情折叠着
        // 就拿不到订单号/下单时间/实付，所以必须自己展开。
        // "__xcText:文案"：在可见元素里找文本以该标记开头且长度接近的节点点按。
        // v399：data-exp-id 是京东「展开详细信息」按钮的稳定埋点 id（实测存在于
        // 上传的订单页 HTML，Taro 自定义元素），放最前面走 CSS 选择器点按，
        // 不依赖文案匹配；文案标记补上按钮全文「展开详细信息」
        JD -> listOf(
            "[data-exp-id=\"MOdCenter_OrderDetail_foldBtnExpo\"]",
            "[data-exp-id*=\"foldBtn\"]",
            "__xcText:配送骑手/支付方式",
            "__xcText:展开详细信息",
            "__xcText:展开更多",
            "__xcText:展开",
            "__xcText:查看更多",
            "__xcText:查看全部",
            "__xcText:订单信息",
            "__xcText:费用明细",
            "[class*=\"expand\"]",
            "[class*=\"unfold\"]",
        )
        else -> listOf(".order-info-item-spread")
    }

    /**
     * 读取平台店铺信息。
     * 美团：poiNameInner_*（官方 getShopName）
     * 饿了么：[data-nav-info*="storeInfo"] 的 JSON，storeInfo.name / address
     * 京东：[class*="name___"] 店名，venderId 作为店铺 id
     */
    fun extractStoreInfoJs(storePlatform: Int): String = when (storePlatform) {
        ELE -> """
            (function(){
              try{
                var node = document.querySelector('[data-nav-info*="storeInfo"]');
                var info = {};
                if (node) {
                  var raw = node.getAttribute('data-nav-info') || '';
                  var m = raw.match(/\{[\s\S]*\}/);
                  if (m) {
                    try { info = JSON.parse(m[0]) || {}; } catch(e) {}
                  }
                }
                var si = info.storeInfo || {};
                var name = si.name || si.storeName || '';
                var addr = si.address || si.storeAddress || si.shopAddress || si.addr || '';
                if (!name) {
                  var cached = window.__ELEME_DETAIL_LAST_STORE_INFO__;
                  if (cached) {
                    name = cached.store_name || cached.name || '';
                    addr = addr || cached.store_address || cached.address || '';
                  }
                }
                if (!name) {
                  var el = document.querySelector('.shop-name, [class*="shopName"]');
                  if (el) name = (el.textContent || '').trim();
                }
                var shopId = si.storeId || (node && node.getAttribute('data-shop-id')) || '';
                return JSON.stringify({name: String(name || '').trim(), address: String(addr || '').trim(), shopId: String(shopId)});
              }catch(e){ return '{}'; }
            })()
        """
        JD -> """
            (function(){
              try{
                // 官方 dec_detail_jd.js:120 的 getJdStoreInfoRoot() 用的是 id 选择器 #storeInfoFloor
                var root = document.querySelector('#storeInfoFloor')
                  || document.querySelector('[class*="storeInfo"], [class*="shopInfo"]')
                  || document.body;
                // #storeInfoFloor/[class*="name___"] 是「小时达店铺详情页」结构，
                // 订单详情页里通常没有；订单页常见的是 storeName/shopName 一族类名，
                // 取第一个可见且文本长度像店名的（2..40）
                var name = '';
                var nameCands = root.querySelectorAll('[class*="name___"], [class*="storeName"], [class*="shopName"], [class*="store-name"], [class*="shop-name"]');
                for (var i = 0; i < nameCands.length; i++) {
                  var el = nameCands[i];
                  var r = el.getBoundingClientRect();
                  if (r.width <= 0 || r.height <= 0) continue;
                  var t = (el.textContent || '').trim();
                  if (t.length >= 2 && t.length <= 40) { name = t; break; }
                }
                if (!name) {
                  var t = document.querySelector('[data-track*="venderId"], [data-track*="shopName"]');
                  if (t) {
                    var raw = t.getAttribute('data-track') || '';
                    var nm = raw.match(/"shopName"\s*:\s*"([^"]+)"/);
                    if (nm) name = nm[1];
                  }
                }
                var shopId = '';
                try {
                  var u = new URL(location.href);
                  // 官方 dec_detail_jd.js:340 候选：venderId/storeId/shopId/store_id
                  shopId = u.searchParams.get('venderId') || u.searchParams.get('storeId')
                    || u.searchParams.get('shopId') || u.searchParams.get('store_id') || '';
                } catch(e) {}
                if (!shopId) {
                  try {
                    // 官方 :349-354 的兜底：从 data-track 里取 venderId
                    var track = document.querySelector('[data-track*="venderId"]');
                    var raw = track ? (track.getAttribute('data-track') || '') : '';
                    var vm = raw.match(/"venderId"\s*:\s*"?([^",}]+)/);
                    if (vm) shopId = vm[1];
                  } catch(e) {}
                }
                return JSON.stringify({name: String(name || '').trim(), address: '', shopId: shopId});
              }catch(e){ return '{}'; }
            })()
        """
        else -> """
            (function(){
              try{
                var el = document.querySelector('div[class*="poiNameInner"]')
                  || document.querySelector('div[class*="poiName_"]');
                var name = el ? (el.textContent || '').trim() : '';
                return JSON.stringify({name: name, address: '', shopId: ''});
              }catch(e){ return '{}'; }
            })()
        """
    }

    /** 解析 extractStoreInfoJs 的返回值。 */
    fun parseStoreInfo(json: String?): Triple<String, String, String> = try {
        val o = JSONObject(json ?: "{}")
        Triple(
            o.optString("name", "").trim(),
            o.optString("address", "").trim(),
            o.optString("shopId", "").trim(),
        )
    } catch (_: Exception) {
        Triple("", "", "")
    }

    /**
     * 页面滚动/截图容器选择器（按平台）。
     * 美团：#wm-container（官方 takeshot 的目标）。
     * 饿了么：订单详情页是 miniapp 形态，真正的滚动层在 .virtual-miniapp-shell
     * 一族里（容器高度=视口、内部靠虚拟列表滚动），列表期的 .ol-order-detail
     * 在详情页并不存在，保留作兜底；body 兜住「整页都在滚」的普通页面。
     * 注意属性选择器必须用双引号：注入 JS 时外层已包单引号，
     * 内层再用单引号会拼出非法脚本，整个赋值静默失败。
     */
    fun scrollContainerSelectors(storePlatform: Int): List<String> = when (storePlatform) {
        ELE -> listOf(
            ".virtual-miniapp-shell",
            ".virtual-miniapp-page-container",
            ".virtual-miniapp-page",
            "[class*=\"miniapp\"]",
            ".ol-order-detail",
            "[class*=\"orderDetail\"]",
            "[class*=\"order-detail\"]",
            "#root",
            "body",
        )
        JD -> listOf(
            "[class*=\"orderDetail\"]",
            "[class*=\"order-detail\"]",
            "[class*=\"index-module__container\"]",
            "#root",
        )
        else -> listOf("#wm-container")
    }

    /**
     * 抓取前注入的页面准备脚本：展开订单信息（官方 getInfo 的第一步）、
     * 收集平台 session 字段。返回 JSON。
     *
     * expander 里的特殊标记：
     *   "__xcCallExpandedInfo"  饿了么：调用注入环境的 expandedInfo()（dec_step_two_ele_auth.js:1）
     *   "__xcText:文案"         京东：在可见元素里找 textContent 与「文案」完全相等的节点点按。
     *                           官方京东不展开是靠注入环境取数，我们只能读 DOM，
     *                           折叠的订单详情里没有订单号/时间/金额，必须自己展开。
     */
    fun preparePageJs(storePlatform: Int, expanders: List<String>): String {
        val cssSelectors = expanders.filter { !it.startsWith("__xc") }
        val callExpanded = expanders.any { it == "__xcCallExpandedInfo" }
        val textMarks = expanders
            .filter { it.startsWith("__xcText:") }
            .map { it.removePrefix("__xcText:") }
        val sel = cssSelectors.joinToString(",") { "'$it'" }
        val marks = textMarks.joinToString(",") { "'" + it.replace("\\", "\\\\").replace("'", "\\'") + "'" }
        // v401：Taro/React 的 tap 由 touchstart/touchend 合成、onClick 走 React 合成
        // 事件，纯 el.click() 实测点不动「展开详细信息」（用户装 v399 折叠区依旧）。
        // 这两个 helper 只在京东时拼进模板，美团/饿了么生成的 JS 与 v400 保持一致。
        val jdTapHelpers = if (storePlatform == JD) """
                function tryReactClick(el){
                  try {
                    for (var k in el) {
                      if (k.indexOf('__reactProps') === 0 || k.indexOf('__reactEventHandlers') === 0) {
                        var p = el[k];
                        if (p && typeof p.onClick === 'function') {
                          p.onClick({preventDefault:function(){}, stopPropagation:function(){}, nativeEvent:{}});
                          return true;
                        }
                      }
                    }
                  } catch(e) {}
                  return false;
                }
                function xcTap(el){
                  try {
                    if (tryReactClick(el)) return;
                    var r = el.getBoundingClientRect();
                    var cx = Math.round(r.left + r.width/2);
                    var cy = Math.round(r.top + r.height/2);
                    var opts = {bubbles:true, cancelable:true, clientX:cx, clientY:cy, view:window};
                    // Pointer 事件（新版 Chrome / Taro 3 走这条）
                    try {
                      el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({pointerId:1, pointerType:'touch', isPrimary:true}, opts)));
                      el.dispatchEvent(new PointerEvent('pointerup', Object.assign({pointerId:1, pointerType:'touch', isPrimary:true}, opts)));
                    } catch(e1) {}
                    // Touch 事件（Taro H5 的 tap 检测主要靠这条）
                    try {
                      var t = new Touch({identifier:1, target:el, clientX:cx, clientY:cy, pageX:cx+(window.scrollX||0), pageY:cy+(window.scrollY||0)});
                      el.dispatchEvent(new TouchEvent('touchstart', {bubbles:true, cancelable:true, touches:[t], targetTouches:[t], changedTouches:[t], view:window}));
                      el.dispatchEvent(new TouchEvent('touchend', {bubbles:true, cancelable:true, touches:[], targetTouches:[], changedTouches:[t], view:window}));
                    } catch(e2) {}
                    // 鼠标事件兜底
                    try {
                      el.dispatchEvent(new MouseEvent('mousedown', opts));
                      el.dispatchEvent(new MouseEvent('mouseup', opts));
                      el.dispatchEvent(new MouseEvent('click', opts));
                    } catch(e3) {}
                    // 最后再显式 click 一次（覆盖走原生 onclick 的实现）
                    try { el.click(); } catch(e4) {}
                  } catch(e) {}
                }
        """ else ""
        // 京东每点完一个选择器就复查「收起」：展开了立即停（Taro 折叠按钮是 toggle，
        // 后面 [class*=expand] 这类宽匹配可能把刚展开的区点回去）；并给父容器补点
        // （Taro 合成事件常委托在父级）。美团/饿了么保持官方原路径 node.click()。
        val jdSelLoop = if (storePlatform == JD) """
                    if (document.body && (document.body.innerText || '').indexOf('收起') >= 0) { break; }
                    var node = document.querySelector(sels[i]);
                    if (node) {
                      xcTap(node);
                      clicked++;
                      if (node.parentElement) { try { xcTap(node.parentElement); } catch(pe) {} }
                    }
        """ else """
                    var node = document.querySelector(sels[i]);
                    if (node) { try { node.click(); clicked++; } catch(e) {} }
        """
        // marks（__xcText:）标记只有京东在用，但分支仍按平台拼：保证美团/饿了么
        // 生成的 JS 里根本不出现 xcTap
        val jdTextClick = if (storePlatform == JD)
            "try { xcTap(el); clicked++; textClicks++; clickedTexts.push(marks[mi]); } catch(ce) {}"
        else
            "try { el.click(); clicked++; textClicks++; clickedTexts.push(marks[mi]); } catch(ce) {}"
        return """
            (function(){
              try{
                var clicked = 0;
                var clickedTexts = [];
                ${if (callExpanded) """
                try { if (typeof expandedInfo === 'function') { expandedInfo(); clicked++; } } catch(e) {}
                """ else ""}
                // 1美团 2饿了么 3京东：三平台登录 cookie 名与展开守卫都按它分派
                var __xcPlat = $storePlatform;
                var sels = [$sel];
                // 京东按钮可能包含「配送骑手/支付方式等」或「展开详细信息」，
                // 不能仅靠全页「收起」跳过（商品区可能自带「收起」误拦截展开）
                var expanded = false;
$jdTapHelpers
                if (!expanded) {
                  for (var i = 0; i < sels.length; i++) {
                    // 官方美团只点第一个匹配节点（document.querySelector(...).click()）
$jdSelLoop
                  }
                }
                // 按文案点按：京东的按钮是 Taro 自定义元素（taro-view-core 等），
                // 不补进查询列表就永远选不到。每个标记最多点 1 个，总共最多点 3 个。
                var marks = [$marks];
                var textClicks = 0;
                if (!expanded) {
                  for (var mi = 0; mi < marks.length && textClicks < 3; mi++) {
                    var els = document.querySelectorAll('span,div,a,button,p,em,i,strong,taro-view-core,taro-text-core,taro-button-core');
                    for (var ei = 0; ei < els.length; ei++) {
                      var el = els[ei];
                      if (el.childElementCount > 4) continue;
                      var r = el.getBoundingClientRect();
                      if (r.width <= 0 || r.height <= 0 || r.height > 100) continue;
                      var t = (el.textContent || '').replace(/\s+/g, '').trim();
                      if (!t || t.length > 28) continue;
                      var hit = false;
                      if (__xcPlat === 3) {
                        hit = (t.indexOf('配送骑手') >= 0 && t.indexOf('支付方式') >= 0) ||
                          t === marks[mi] ||
                          (t.indexOf(marks[mi]) === 0 && t.length <= marks[mi].length + 14) ||
                          (marks[mi].length >= 4 && t.indexOf(marks[mi]) >= 0);
                      } else {
                        hit = t === marks[mi] || (t.indexOf(marks[mi]) === 0 && t.length <= marks[mi].length + 4);
                      }
                      if (!hit) continue;
                      try { el.scrollIntoView({block: 'center', behavior: 'instant'}); } catch(se) {}
                      $jdTextClick
                      break;
                    }
                  }
                }
                function ck(n){
                  var m = document.cookie.match(new RegExp('(?:^|; )' + n + '=([^;]*)'));
                  return m ? decodeURIComponent(m[1]) : '';
                }
                // 京东 pt_pin/pt_key 常是百分号编码；值里偶有裸 % 会让
                // decodeURIComponent 抛异常，不能因此丢掉整个会话采集，
                // 解码失败时退回原始值
                function ckDec(n){
                  var m = document.cookie.match(new RegExp('(?:^|; )' + n + '=([^;]*)'));
                  if (!m) return '';
                  try { return decodeURIComponent(m[1]); } catch(e) { return m[1]; }
                }
                // 1美团 2饿了么 3京东：三平台登录 cookie 名不同
                // 只回 cookie 名列表不回值（诊断用）：京东的 pt_pin 可能挂在 .jd.com
                // 域而订单页读不到，名字列表能自证「页面上到底有哪些 cookie」，
                // 避免下次 LOGIN skipped 还要盲猜
                var cookieNames = [];
                try {
                  var parts = (document.cookie || '').split(';');
                  for (var pi = 0; pi < parts.length; pi++) {
                    var nm = parts[pi].split('=')[0];
                    nm = (nm || '').replace(/^\\s+|\\s+$/g, '');
                    if (nm) cookieNames.push(nm);
                  }
                } catch(pe) {}
                return JSON.stringify({
                  clicked: clicked,
                  clickedTexts: clickedTexts,
                  textLen: (document.body && document.body.innerText ? document.body.innerText : '').length,
                  cookie: document.cookie,
                  cookieNames: cookieNames,
                  // 京东登录标识是 pt_pin/pt_key（m.jd.com 上 thor/pin 不一定有）；
                  // 美团/饿了么保持既有 cookie 名与顺序逐字不变（已跑通）
                  userId: __xcPlat === 3
                    ? (ckDec('pt_pin') || ck('pin'))
                    : (ck('userId') || ck('USERID') || ck('userid') || ck('pin')),
                  token: __xcPlat === 3
                    ? (ckDec('pt_key') || ck('thor'))
                    : (ck('token') || ck('oops') || ck('SID') || ck('sid') || ck('thor')),
                  uuid: ck('iuuid') || ck('uuid') || ck('UUID'),
                  cssVersion: ck('cssVersion') || ck('_m_h5_tk') || ''
                });
              }catch(e){ return '{"clicked":0}'; }
            })()
        """
    }

    /**
     * 饿了么/京东的 `s`（platformInfo）。
     * 官方：饿了么 s = JSON.stringify(getElmJson())，京东 s = JSON.stringify(getFoodJson())。
     * 这两个函数由 WebView 注入环境提供、脚本里没有定义，所以这里按官方字段名
     * 从页面/登录态构造等价 JSON（保守实现，字段名对齐订单校验需要的项）。
     */
    /**
     * 饿了么/京东的 `s`。
     *
     * 依据（实地核实，不是推断）：
     * - 官方 `s` 的消费终点是 `getWMOrderInfo` 桥 → `WMOrderInfoV2$$serializer`
     *   （`analysis/smali/webauth/data/WMOrderInfoV2$$serializer.smali` 的 descriptor）。
     * - 三平台 `step_two_*_auth.js` 的 `getInfo()` 都调同一个 `getAuthValue()`，
     *   结果原样 `callHandler("getWMOrderInfo")`；`getElmJson`/`getFoodJson` 与其同构，
     *   所以两平台实际只需发同样这 8 个 key。
     * - 序列化器配置 ignoreUnknownKeys + lenient，多发的 key 会被忽略，缺失的为 null。
     *
     * 必发（官方 getAuthValue 的产物）：
     *   order     纯数字订单号
     *   date      下单时间 YYYY-MM-DD HH:mm（只到分钟）
     *   date_time 与 date 同值
     *   status    完成态白名单（订单已完成/订单已送达/订单已送到/商品已取出）
     *   money     纯数字，不带 ¥
     *   shop_name 平台页真实店名
     *   name      Int：店名清洗后 indexOf(活动店名)，>=0 视为匹配
     *   if_refund "true" / "false"
     * 提交门槛：饿了么要求 shop_name && date；京东要求 shop_name && status != null。
     *
     * 另外两个校验层字段（平台无关，完全匹配时给上，让服务端少一层人工兜底）：
     *   canDoNext=true, errorCount=0
     *
     * 官方 getElmJson 的订单对象还带以下成员（能取到才放，取不到不造假；
     * 服务端 ignoreUnknownKeys，多放无害，缺关键字段会被判「提交信息错误」）：
     *   dishes          菜品名字符串数组；空时整个 key 不放（放空数组等于
     *                   明说「没有商品」，比缺 key 更容易被拒）
     *   shop_id/store_id 平台店铺 id（抓取时从 storeInfo 带出，两个 key 都给）
     *   store_address   店铺地址；饿了么服务端对 report_type=0 的空地址敏感
     *   order_status    与 status 同值，官方订单对象两处都有
     *   platform        平台号（饿了么=2/京东=3），服务端靠它选 s 的解析路径
     */
    fun buildJsonS(
        storePlatform: Int,
        platformOrderId: String,
        storeName: String,
        activityStoreName: String,
        money: String,
        orderTime: String,
        status: String,
        text: String,
        dishes: List<String> = emptyList(),
        shopId: String = "",
        storeAddress: String = "",
    ): JSONObject = JSONObject().apply {
        val minuteTime = if (orderTime.count { it == ':' } >= 2) {
            orderTime.substringBeforeLast(":")
        } else {
            orderTime
        }
        put("order", platformOrderId)
        // 时间取不到就不发（官方取不到也不放进 map），不能拿当前时间冒充
        if (minuteTime.isNotBlank()) {
            put("date", minuteTime)
            put("date_time", minuteTime)
        }
        val st = normalizeStatus(status)
        put("status", st)
        // 官方 getElmJson 的订单对象里 order_status 与 status 同值并存；
        // 饿了么服务端校验 s 时会取 order_status，缺这个 key 会被判信息不完整
        put("order_status", st)
        put("money", money.filter { it.isDigit() || it == '.' })
        put("shop_name", storeName)
        val nameIdx = storeNameIndex(storeName, activityStoreName)
        put("name", nameIdx)
        // 官方口径是「页面出现退款详情/退款」；退款单文案常是「退款成功/已退款/申请退款」
        val refund = text.contains("退款")
        put("if_refund", if (refund) "true" else "false")
        // 官方 s 由平台页面脚本构造、自带平台号（饿了么=2/京东=3），
        // 服务端要靠它选择 s 的解析路径；纯 JSON 不带平台号会被当异常结构
        put("platform", storePlatform)
        // dishes：官方从页面 DOM/接口直出菜品；我们只能从 innerText 提名字，
        // 提不到就不放这个 key（放空数组等于明说「没有商品」，比缺 key 更容易被拒）
        if (dishes.isNotEmpty()) {
            put("dishes", JSONArray().apply { dishes.forEach { put(it) } })
        }
        // shop_id/store_id：抓取时从店铺信息里带出的平台店铺 id，两个 key 官方口径都出现过
        if (shopId.isNotBlank()) {
            put("shop_id", shopId)
            put("store_id", shopId)
        }
        // store_address：饿了么服务端对 report_type=0 的空地址敏感（疑似直接 code=3），
        // 有值才带，不造假
        if (storeAddress.isNotBlank()) {
            put("store_address", storeAddress)
        }
        // 官方 canDoNext = isOrderEqual && isComplete && !isDateEqualNew，
        // 只有完全匹配才为 true；不匹配时省略（缺省 null，服务端自行判断），
        // 不能无条件报「可继续」，否则会放过店名不匹配单。
        val statusOk = status.contains("已完成") || status.contains("已送达") ||
            status.contains("已送到") || status.contains("已取出")
        if (nameIdx >= 0 && statusOk && !refund) {
            put("canDoNext", true)
            put("errorCount", 0)
        }
    }

    /**
     * 官方完成态白名单（step_two_common 的 isComplete 判定）。
     * 注意：识别不出完成态时**不能**谎报「订单已完成」——上游已经用 OCR 的
     * if_check_order_completed_ok 确认过完成，这里只需如实映射；
     * 认不出就返回「正在配送」，由服务端自行判断（与官方 JS 兜底一致）。
     */
    private fun normalizeStatus(status: String): String = when {
        status.contains("已完成") -> "订单已完成"
        status.contains("已送达") -> "订单已送达"
        status.contains("已送到") -> "订单已送到"
        status.contains("已取出") -> "商品已取出"
        status.isBlank() -> "正在配送"
        else -> status
    }

    /**
     * 官方 getAuthValue 的 `name`：把两边店名去掉括号/空格后，
     * 用 indexOf 判断活动店名是否出现在平台店名里，返回下标（-1 表示不在）。
     * 序列化器里它是 Integer，不是字符串。
     */
    private fun storeNameIndex(platformName: String, activityName: String): Int {
        fun strip(v: String) = v.replace("(", "").replace(")", "")
            .replace("（", "").replace("）", "").replace(" ", "")
        val a = strip(platformName)
        val b = strip(activityName)
        if (a.isEmpty() || b.isEmpty()) return -1
        return a.indexOf(b)
    }

    /** 饿了么/京东订单文本里的费用/汇总关键词：这些行即使带价格也不是菜品。 */
    val eleFeeWords = listOf(
        "配送费", "打包费", "餐盒费", "合计", "实付", "优惠", "红包", "满减",
        "小计", "总计", "起送", "会员", "首单", "抵扣", "服务费", "准时宝",
    )

    /**
     * 判断一行是否菜名的「辅助行」：空行、数量行（x1/×2/x 1）、纯数字/纯价格行，
     * 以及常见规格行（数字+计量单位收尾、纯大小份、短口味组合）。
     * 饿了么 miniapp 的 innerText 常把「菜名/规格/x1/¥价格」拆成多行，
     * 从价格行向上找菜名时必须跳过这些，否则会把规格当菜名提给服务端。
     */
    fun isDishAuxLine(line: String): Boolean {
        val s = line.trim()
        if (s.isEmpty()) return true
        if (Regex("^[×xX]\\s*[0-9]+$").matches(s)) return true
        if (Regex("^¥?\\s*[0-9]+(?:\\.[0-9]{1,2})?$").matches(s)) return true
        // 规格行启发式：以「数字+计量单位」收尾（约300g/2人份），或纯「大/中/小份」，
        // 或 8 字内带 / 的口味组合（微辣/少辣）——是修饰不是菜名
        if (s.length <= 12 &&
            Regex("[0-9]+\\s*(?:g|G|mL|ml|ML|克|千克|公斤|斤|升|毫升|人份)$").containsMatchIn(s)
        ) return true
        if (Regex("^[（(]?(?:大|中|小)份?[）)]?$").matches(s)) return true
        if (s.length <= 8 && s.contains("/")) return true
        return false
    }

    /**
     * 商品名提取。美团走 foodName_*（HTML），这里只处理页面文本的兜底。
     * 饿了么/京东只认「行内带 ¥」会漏掉「菜名 / x1 / ¥价格」的分行版式
     * （实测 UPO 的 dishes 恒为空），所以按两种模式提：
     *   1) 「菜名 ¥价格」同行直接取前半段；
     *   2) 价格独占一行时，向上 1~4 行找第一条非辅助行作菜名。
     * 美团保持既有口径，逐字不变。
     */
    fun extractDishNames(storePlatform: Int, text: String): List<String> {
        if (storePlatform == MT) {
            val bad = setOf("配送费", "打包费", "合计", "实付", "优惠", "红包", "小计", "总计", "起送")
            return text.lineSequence()
                .map { it.trim() }
                .filter { it.length in 2..40 && (it.contains("¥") || it.contains("￥")) }
                .map { it.substringBefore("¥").substringBefore("￥").trim().removeSuffix("x1").trim() }
                .filter { it.isNotEmpty() && bad.none { b -> it.contains(b) } }
                .distinct()
                .take(30)
                .toList()
        }
        val bad = eleFeeWords
        val lines = text.lines().map { it.trim() }
        val sameLine = Regex("(.+?)\\s*[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
        val priceOnly = Regex("^¥?\\s*[0-9]+(?:\\.[0-9]{1,2})?$")
        val out = mutableListOf<String>()
        for (i in lines.indices) {
            val line = lines[i]
            var name = ""
            val m = sameLine.find(line)
            if (m != null) {
                name = m.groupValues[1].trim()
            } else if (priceOnly.matches(line)) {
                // 分行版式：价格行向上 1~4 行找第一条非辅助行作菜名
                var j = i - 1
                while (j >= 0 && j >= i - 4) {
                    if (!isDishAuxLine(lines[j])) {
                        name = lines[j].trim()
                        break
                    }
                    j--
                }
            }
            if (name.isEmpty()) continue
            // 行内混排时菜名前后可能带数量（「x2 宫保鸡丁」/「宫保鸡丁 x1」），去掉再判
            name = name.replace(Regex("^[×xX]\\s*[0-9]+\\s*"), "")
                .replace(Regex("\\s*[×xX]\\s*[0-9]+$"), "").trim()
            if (name.length !in 2..40) continue
            if (name.contains("¥") || name.contains("￥")) continue
            if (Regex("^[0-9.\\s]+$").matches(name)) continue
            if (bad.any { name.contains(it) }) continue
            out.add(name)
        }
        return out.distinct().take(30)
    }
}
