package com.yourname.xiaocan.autoreview

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ScrollView
import com.yourname.xiaocan.data.db.AppDatabase
import com.yourname.xiaocan.util.LogBuffer
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 自动审核 WebView：用户登录外卖平台 → 打开订单详情 → 抓取当前页。
 * 原生负责 HTML/长截图上传、Suo 上报、OCR 和凭证提交。
 */
class OrderWebActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PROMOTION_ORDER_ID = "promotion_order_id"
        const val EXTRA_STORE_NAME = "store_name"
        const val EXTRA_PLATFORM = "platform"          // 1=美团 2=饿了么 3=京东
        const val EXTRA_PLATFORM_NAME = "platform_name"
        const val EXTRA_ORDER_ID = "platform_order_id"
        const val EXTRA_ORDER_AMOUNT = "order_amount"
        const val EXTRA_CASHBACK = "cashback"
        const val EXTRA_REBATE_CONDITION = "rebate_condition"
        const val EXTRA_XC_STORE_ID = "xc_store_id"

        private const val MT_ORDER_LIST = "https://h5.waimai.meituan.com/waimai/mindex/olist"
        private const val ELE_ORDER_LIST = "https://h5.ele.me/minisite/pages/order-list/index"
        private const val JD_ORDER_LIST = "https://trade.m.jd.com/order/orderlist_jdm.shtml"

        /**
         * v375：Cookie 域按平台拆分。旧的单一 COOKIE_URLS 混着三家平台的域，
         * captureCookies 不分平台全量抓——饿了么账号的快照里混着美团 Cookie，
         * applyCookies 又会把它们写回去，切一次账号等于把三家平台的会话搅在一起。
         * 现在采集/写回/失效都只碰当前平台的域。
         */
        private val COOKIE_URLS_BY_PLATFORM: Map<Int, List<String>> = mapOf(
            PlatformAdapters.MT to listOf(
                // 根域置顶：用于识别并还原 Domain=.meituan.com / .waimai.meituan.com 共享登录 Cookie
                "https://meituan.com/",
                "https://waimai.meituan.com/",
                MT_ORDER_LIST,
                "https://i.waimai.meituan.com/",
                "https://wx.waimai.meituan.com/",
                "https://apimobile.meituan.com/",
                "https://passport.meituan.com/account/unitivelogin",
                "https://account.meituan.com/",
                "https://i.meituan.com/",
                "https://www.meituan.com/",
                "https://m.meituan.com/",
                "https://e.waimai.meituan.com/",
            ),
            PlatformAdapters.ELE to listOf(
                // 根域置顶：覆盖所有 *.ele.me 子域（含 h5api / restapi）
                "https://ele.me/",
                "https://h5.ele.me/",
                ELE_ORDER_LIST,
                "https://h5api.m.ele.me/",
                "https://restapi.ele.me/",
                "https://passport.ele.me/",
                "https://www.ele.me/",
            ),
            PlatformAdapters.JD to listOf(
                // 根域置顶：覆盖 *.jd.com 与 *.m.jd.com（含 api.m.jd.com / wq.jd.com）
                "https://jd.com/",
                "https://m.jd.com/",
                JD_ORDER_LIST,
                "https://trade.m.jd.com/",
                "https://api.m.jd.com/",
                "https://wq.jd.com/",
                "https://home.m.jd.com/",
                "https://passport.jd.com/",
                "https://www.jd.com/",
            ),
        )

        private val EXTRA_EXPIRE_URLS_BY_PLATFORM: Map<Int, List<String>> = mapOf(
            PlatformAdapters.ELE to listOf(
                "https://taobao.com/",
                "https://m.taobao.com/",
                "https://login.m.taobao.com/",
                "https://h5.m.taobao.com/",
                "https://h5api.m.taobao.com/",
                "https://acs.m.taobao.com/",
                "https://tmall.com/",
                "https://login.tmall.com/",
            ),
            PlatformAdapters.JD to listOf(
                "https://plogin.m.jd.com/",
                "https://passport.jd.com/",
            ),
        )

        private val EXPIRE_DOMAIN_MATRIX_BY_PLATFORM: Map<Int, List<String?>> = mapOf(
            PlatformAdapters.MT to listOf(
                null, "meituan.com", ".meituan.com",
                "waimai.meituan.com", ".waimai.meituan.com",
                "h5.waimai.meituan.com", "passport.meituan.com",
            ),
            PlatformAdapters.ELE to listOf(
                null, "ele.me", ".ele.me", "h5.ele.me", ".h5.ele.me", "m.ele.me", ".m.ele.me",
                "taobao.com", ".taobao.com", "m.taobao.com", ".m.taobao.com",
                "login.m.taobao.com", "h5api.m.taobao.com", "acs.m.taobao.com",
                "tmall.com", ".tmall.com",
            ),
            PlatformAdapters.JD to listOf(
                null, "jd.com", ".jd.com", "m.jd.com", ".m.jd.com",
                "trade.m.jd.com", "plogin.m.jd.com", "api.m.jd.com", "wq.jd.com",
            ),
        )

        private val AUTH_CAPTURE_URLS_BY_PLATFORM: Map<Int, List<String>> = mapOf(
            PlatformAdapters.ELE to listOf(
                "https://taobao.com/",
                "https://m.taobao.com/",
                "https://login.m.taobao.com/",
                "https://h5.m.taobao.com/",
                "https://h5api.m.taobao.com/",
                "https://acs.m.taobao.com/",
                "https://tmall.com/",
                "https://login.tmall.com/",
            ),
            PlatformAdapters.JD to listOf(
                "https://plogin.m.jd.com/",
            ),
        )

        /** 根域/共享父域表（用于写回时按 Domain=.xxx 还原，让所有 API 子域共享同一份登录态） */
        private val SHARED_DOMAIN_BY_HOST: Map<String, String> = mapOf(
            "meituan.com" to ".meituan.com",
            "waimai.meituan.com" to ".waimai.meituan.com",
            "ele.me" to ".ele.me",
            "taobao.com" to ".taobao.com",
            "m.taobao.com" to ".m.taobao.com",
            "tmall.com" to ".tmall.com",
            "jd.com" to ".jd.com",
            "m.jd.com" to ".m.jd.com",
        )

        /** 兼容老快照（未采根域时）自动提升到父根域写回的核心登录 Cookie 名 */
        private val PROMOTE_TO_ROOT_COOKIE_NAMES: Set<String> = setOf(
            "token", "oops", "userid", "mt_c_token", "waimai_token",
            "unb", "cookie2", "sg", "_tb_token_", "csg", "lgc", "cookie1",
            "sgcookie", "tracknick", "sid", "munb", "sn",
            "pt_key", "pt_pin", "pt_creds", "wssecret", "thor", "pin", "pwdt_id",
        )

        /**
         * 清 Web 存储（localStorage/IndexedDB/Service Worker）时需要逐个「开到」的页面。
         * 存储按 origin 隔离，Android 没有跨 origin 清存储的 API，必须让 WebView 真的
         * 加载一个该 origin 的文档再注入脚本。只挑登录态最可能所在的 2~3 个域：
         * 全部 9 个域串门一遍太慢（每个最多等 5s），收益却几乎为零。
         */
        private val STORAGE_CLEAR_URLS_BY_PLATFORM: Map<Int, List<String>> = mapOf(
            PlatformAdapters.MT to listOf(
                MT_ORDER_LIST,
                "https://passport.meituan.com/account/unitivelogin",
            ),
            PlatformAdapters.ELE to listOf(
                ELE_ORDER_LIST,
                "https://passport.ele.me/",
                "https://login.m.taobao.com/",
            ),
            PlatformAdapters.JD to emptyList(),
            // 京东清空登录已由 clearCurrentPlatformWebStorageInstant() 通过 WebStorage.deleteOrigin
            // 瞬时清除全部 *.jd.com 存储；若再逐页打开裸 https://plogin.m.jd.com/（缺少 appid/returnurl），
            // 京东会先展示「当前访问人数过多，稍后再来看看吧」并卡住 5 秒直到超时才跳去真正登录页。
        )

        /** 判断 URL 是否属于某个平台的域（用于过滤快照里的混平台条目）。 */
        fun urlBelongsToPlatform(url: String, platform: Int): Boolean {
            val marker = when (platform) {
                PlatformAdapters.ELE -> "ele.me"
                PlatformAdapters.JD -> "jd.com"
                else -> "meituan.com"
            }
            return url.contains(marker, ignoreCase = true)
        }

        /**
         * 饿了么（阿里系 H5）的登录态 Cookie 名，任一非空即视为已登录。
         * 注意：cna / xlly_s / _m_h5_tk 刻意不在名单里——这三个是阿里 CDN/mtop 给
         * 「未登录访客」也会种的跟踪/防 CSRF Cookie。若计入，清空登录后我们自己
         * 重新加载页面时 CDN 会立刻重种它们，App 会在登录页上误报「已登录」、
         * 「清空验证」永远失败，等于把「按钮无效」换一种形式请回来。
         */
        private val ELE_LOGIN_COOKIE_NAMES = setOf(
            "unb", "cookie2", "sg", "_tb_token_", "csg",
            "lgc", "cookie1", "sgcookie", "tracknick",
            "sid", "userid", "munb", "sn",
        )

        /** 京东 H5 的登录态 Cookie 名（pt_key/pt_pin/thor/pin 是京东登录下发的标志）。 */
        private val JD_LOGIN_COOKIE_NAMES = setOf(
            "pt_key", "pt_pin", "pt_creds", "wssecret", "ept", "puuid",
            "thor", "pin", "pwdt_id",
        )

        private val VALUE_CHECK_COOKIE_NAMES_BY_PLATFORM: Map<Int, Set<String>> = mapOf(
            PlatformAdapters.MT to setOf("token", "oops", "mt_c_token", "waimai_token"),
            PlatformAdapters.ELE to setOf(
                "unb", "cookie2", "_tb_token_", "sg", "csg", "cookie1", "sgcookie", "sid",
            ),
            PlatformAdapters.JD to setOf("pt_key", "pt_pin", "thor", "pin"),
        )

        /**
         * 美团订单页很多时候不是 body 在滚，而是 #wm-container / 某个 overflow div 在滚。
         * 先找到实际滚动容器，长截图时滚它而不是滚 WebView。
         * v372：
         *  1. elementFromPoint(视口中心) 往上遍历祖先，优先取真实可见的滚动层；
         *  2. 候选必须与视口相交且宽度 > 200，排除隐藏的旧列表容器；
         *  3. scrollTo 依次尝试 scrollTop 赋值 / scrollBy / window.scrollTo / scrollIntoView；
         *  4. __xcScrollTop 全容器扫描取最大 scrollTop，滚动容器找错时不至于永远读到 0。
         * 饿了么补充：详情页是 miniapp 形态（.virtual-miniapp-shell 内部虚拟列表），
         *  5. .virtual-miniapp-shell 及其内部内容超高的节点单独纳入候选——容器常被
         *     transform 缩放，getBoundingClientRect 宽度失真，不能用「宽 >200」过滤；
         *  6. canScroll 对 overflow:hidden 但 scrollHeight 超高的容器也做 scrollTop
         *     试探（miniapp 用 JS 改 scrollTop，样式是 hidden 照样能滚），赋值不动再试 scrollBy。
         */
        private const val JS_SCROLL_HELPERS = """
            (function(){
              // 美团订单页的滚动容器经常是 overflow:hidden + 虚拟列表（靠 JS 改 scrollTop），
              // 所以不能只看 computedStyle，要真的试着滚一下看 scrollTop 会不会变。
              function canScroll(e){
                try {
                  if (!e || e.scrollHeight <= e.clientHeight + 40) return false;
                  var before = e.scrollTop;
                  e.scrollTop = before + 80;
                  var moved = Math.abs(e.scrollTop - before) > 1;
                  if (!moved) {
                    // 直接赋值被拒时再试 scrollBy：部分框架只处理增量滚动
                    try {
                      e.scrollBy(0, 80);
                      moved = Math.abs(e.scrollTop - before) > 1;
                    } catch (sb) {}
                  }
                  e.scrollTop = before;
                  return moved;
                } catch (err) { return false; }
              }
              function visible(e){
                try {
                  var r = e.getBoundingClientRect();
                  if (r.width < 200) return false;
                  var vh = window.innerHeight || 0;
                  if (r.bottom <= 0 || r.top >= vh) return false;
                  return true;
                } catch (err) { return false; }
              }
              // miniapp 容器专用：被 transform 缩放后 rect 宽度不再可信，
              // 只要求宽度可辨认且与视口相交，不套「宽 >200」的严格线
              function visibleLoose(e){
                try {
                  var r = e.getBoundingClientRect();
                  if (r.width < 40) return false;
                  var vh = window.innerHeight || 0;
                  if (r.bottom <= 0 || r.top >= vh) return false;
                  return true;
                } catch (err) { return false; }
              }
              function metrics(e){
                return {h: e.scrollHeight, v: e.clientHeight, top: e.scrollTop};
              }
              // 平台屏幕容器候选（注入时由 native 传入，饿了么/京东与美团不同）
              window.__xcScrollSelectors = window.__xcScrollSelectors || [];
              window.__xcFindScroll = function(){
                var se = document.scrollingElement || document.documentElement;
                if (window.__xcScrollEl &&
                    canScroll(window.__xcScrollEl) &&
                    (window.__xcScrollEl === se || visible(window.__xcScrollEl))) {
                  return metrics(window.__xcScrollEl);
                }
                // 1) 从视口中心元素往上找第一个能滚的祖先——虚拟列表真正的滚动层
                try {
                  var center = document.elementFromPoint(
                    Math.floor((window.innerWidth || 0) / 2),
                    Math.floor((window.innerHeight || 0) / 2));
                  var p = center;
                  while (p && p !== document.body && p !== document.documentElement) {
                    if (canScroll(p) && visible(p)) {
                      window.__xcScrollEl = p;
                      return metrics(p);
                    }
                    p = p.parentElement ||
                      (p.parentNode instanceof Element ? p.parentNode : null);
                  }
                } catch (err) {}
                // 2) 常规候选：#wm-container + 所有内容超高的容器 + scrollingElement，
                //    只留与视口相交且够宽的（隐藏的旧列表容器 scrollHeight 也会虚高）
                var cands = [];
                var wm = document.getElementById('wm-container');
                if (wm) cands.push(wm);
                try {
                  (window.__xcScrollSelectors || []).forEach(function(s){
                    document.querySelectorAll(s).forEach(function(n){ cands.push(n); });
                  });
                } catch (e) {}
                var all = document.querySelectorAll('div,section,main,article,form');
                for (var i = 0; i < all.length; i++) {
                  var e = all[i];
                  if (e.scrollHeight > e.clientHeight + 40) cands.push(e);
                }
                cands.push(se);
                // 3) miniapp 容器（饿了么详情页）：.virtual-miniapp-shell 一族及其内部
                //    内容超高的节点单独收集，等下用放宽的可见性参与竞争
                var loose = [];
                try {
                  var shells = document.querySelectorAll(
                    '.virtual-miniapp-shell,.virtual-miniapp-page-container,.virtual-miniapp-page');
                  for (var si = 0; si < shells.length; si++) {
                    var shell = shells[si];
                    if (shell.scrollHeight > shell.clientHeight + 40) loose.push(shell);
                    var subs = shell.querySelectorAll('div,section,main');
                    for (var sj = 0; sj < subs.length; sj++) {
                      var n = subs[sj];
                      if (n.scrollHeight > n.clientHeight + 40) loose.push(n);
                    }
                  }
                } catch (e5) {}
                var best = null, bestArea = 0;
                for (var j = 0; j < cands.length; j++) {
                  var c = cands[j];
                  if (!canScroll(c)) continue;
                  if (c !== se && !visible(c)) continue;
                  var area = c.clientWidth * c.clientHeight;
                  if (area > bestArea) { best = c; bestArea = area; }
                }
                // miniapp 候选：能否滚动由 canScroll 实测决定，可见性放宽到宽 ≥40
                for (var lj = 0; lj < loose.length; lj++) {
                  var lc = loose[lj];
                  if (!canScroll(lc)) continue;
                  if (!visibleLoose(lc)) continue;
                  var la = lc.clientWidth * lc.clientHeight;
                  if (la > bestArea) { best = lc; bestArea = la; }
                }
                window.__xcScrollEl = best;
                if (best) {
                  return metrics(best);
                }
                var docH = Math.max(se.scrollHeight,
                  document.body ? document.body.scrollHeight : 0);
                return {h: docH, v: window.innerHeight || se.clientHeight || 0,
                        top: window.scrollY || se.scrollTop || 0};
              };
              window.__xcScrollTo = function(y){
                var el = window.__xcScrollEl;
                var se = document.scrollingElement || document.documentElement;
                if (el) {
                  try {
                    el.scrollTop = y;
                    if (Math.abs(el.scrollTop - y) <= 2) return Math.round(el.scrollTop);
                    // 已被夹在容器底部：目标超出可滚范围，直接接受
                    if (el.scrollTop + el.clientHeight >= el.scrollHeight - 2) {
                      return Math.round(el.scrollTop);
                    }
                  } catch (e0) {}
                  try {
                    el.scrollBy(0, y - el.scrollTop);
                    if (Math.abs(el.scrollTop - y) <= 2) return Math.round(el.scrollTop);
                  } catch (e1) {}
                }
                try {
                  window.scrollTo(0, y);
                  var wtop = window.scrollY || se.scrollTop || 0;
                  if (Math.abs(wtop - y) <= 2) return Math.round(wtop);
                } catch (e2) {}
                // 兜底：把视口底部的元素滚到顶部，等效于把页面往下推一段
                try {
                  var anchor = document.elementFromPoint(
                    Math.floor((window.innerWidth || 0) / 2),
                    (window.innerHeight || 0) - 8);
                  if (anchor && anchor.scrollIntoView) {
                    anchor.scrollIntoView({block: 'start', behavior: 'instant'});
                    return Math.round(el ? el.scrollTop : (window.scrollY || se.scrollTop || 0));
                  }
                } catch (e3) {}
                return Math.round(el ? el.scrollTop : (window.scrollY || se.scrollTop || 0));
              };
              // 当前实际滚动位置：优先问滚动容器；容器找错时全页扫描取最大 scrollTop，
              // 避免虚拟列表把真实滚动位置藏在别的容器里、这里永远读到 0
              window.__xcScrollTop = function(){
                var se = document.scrollingElement || document.documentElement;
                var top = window.scrollY || se.scrollTop || 0;
                var el = window.__xcScrollEl;
                if (el) top = Math.max(top, el.scrollTop);
                try {
                  var all = document.querySelectorAll('div,section,main');
                  for (var i = 0; i < all.length; i++) {
                    var e = all[i];
                    if (e.scrollTop > top && e.scrollHeight > e.clientHeight + 40) {
                      top = e.scrollTop;
                    }
                  }
                } catch (err) {}
                return Math.round(top);
              };
            })();
        """

        /**
         * 官方截图桥接：官方 takeshot.js 通过 flutter_inappwebview.callHandler('getLongScreen', dataUrl)
         * 回传 base64 PNG。这里把它转成 XCAndroid 分块回传，避免 Binder 1MB 限制。
         */
        private const val JS_OFFICIAL_SHOT_SHIM = """
            (function(){
              window.flutter_inappwebview = {
                callHandler: function() {
                  try {
                    var args = Array.prototype.slice.call(arguments);
                    var name = args[0];
                    if (name === 'getLongScreen' && args.length > 1 && args[1]) {
                      sendShot(String(args[1]));
                    }
                  } catch (e) {
                    try { XCAndroid.onLongScreenError(String(e)); } catch (e2) {}
                  }
                  return Promise.resolve();
                }
              };

              function sendShot(result) {
                var CH = 150000;
                for (var i = 0; i < result.length; i += CH) {
                  XCAndroid.onLongScreenChunk(result.substring(i, i + CH));
                }
                XCAndroid.onLongScreenDone(result.length);
              }

              function pickTarget() {
                try { if (window.__xcFindScroll) window.__xcFindScroll(); } catch (e) {}
                var el = window.__xcScrollEl;
                if (!el || !(el.scrollHeight > el.clientHeight + 40)) {
                  el = document.getElementById('wm-container')
                    || document.querySelector('div')
                    || document.body;
                }
                return el;
              }

              // 与官方 takeshot 完全一致：不传 width/height，让 html2canvas 用元素自身尺寸。
              // 自己传 scrollHeight 会把容器撑成整页高度（实测 11340px），服务端 OCR 认不出来。
              function shoot(target) {
                return html2canvas(target, {
                  useCORS: true,
                  allowTaint: false,
                  scale: 1,
                  backgroundColor: '#f1f1f2'
                });
              }

              window.__xcOfficialCapture = function() {
                try {
                  var el = document.getElementById('wm-container');
                  var mini = document.querySelector('.virtual-miniapp-shell');
                  if (!el && !mini) {
                    XCAndroid.onLongScreenError('页面没有订单容器（#wm-container）');
                    return;
                  }
                  if (el && el.scrollHeight > 20000) {
                    XCAndroid.onLongScreenError('订单容器高度异常: ' + el.scrollHeight);
                    return;
                  }
                  if (typeof takeLongScreen !== 'function') {
                    XCAndroid.onLongScreenError('官方 takeshot.js 未加载');
                    return;
                  }
                  takeLongScreen();
                } catch (e) {
                  XCAndroid.onLongScreenError(String(e));
                }
              };

                          // 官方方案失败时的备用：真实滚动容器，参数与官方一致
              window.__xcCaptureTarget = function() {
                try {
                  var target = pickTarget();
                  if (!target || typeof html2canvas !== 'function') {
                    XCAndroid.onLongScreenError('备用截图目标不可用');
                    return;
                  }
                  shoot(target).then(function(canvas) {
                    sendShot(canvas.toDataURL('image/png'));
                  }).catch(function(e) {
                    XCAndroid.onLongScreenError(String(e));
                  });
                } catch (e) {
                  XCAndroid.onLongScreenError(String(e));
                }
              };

              window.__xcCaptureForeign = function() {
                window.__xcCaptureTarget();
              };
            })();
        """

        /**
         * 读取页面 HTML/文本的注入脚本（按平台选容器）。
         * 美团：官方 getHtml() 口径（#root → #wm-container → 首个 div），逐字不变。
         * 饿了么：.virtual-miniapp-page-container 分支不变。
         * 京东：Taro SPA 没有 #root/#wm-container，原来的兜底 document.querySelector('div')
         *       会选中边缘空壳节点，页面 HTML 里没有订单信息——按实测页面根节点
         *       .taro_page_show 一族选容器（滚动诊断 target=DIV.taro_page... 实证）。
         *
         * textAll 是官方 getAuthValue 的取字段口径：document.querySelector("div").textContent。
         * textContent 会把 display:none/折叠区块里的文字也算进去，innerText 只算渲染出来的——
         * 京东折叠的订单编号/下单时间/实付款因此读不到（官方不点展开也照样取到，靠的就是它）。
         * 平台根节点的 textContent 与全页首 div 的 textContent 拼在一起（换行分隔），
         * 字段提取靠正则、不怕重复；s 字段仍然只用 innerText（官方 getHtmlContent 口径）。
         */
        private fun jsReadPage(platform: Int): String {
            // querySelector 只取文档顺序的第一个匹配，Taro SPA 里可能残留隐藏的旧页面，
            // 所以在同类名节点里挑第一个可见的，全不可见再退回第一个
            val jdPick = """
                  function pickVisible(sel) {
                    var list = document.querySelectorAll(sel);
                    for (var i = 0; i < list.length; i++) {
                      var r = list[i].getBoundingClientRect();
                      if (r.width > 0 && r.height > 0) return list[i];
                    }
                    return list.length > 0 ? list[0] : null;
                  }
                  var node = pickVisible('.taro_page_show')
                    || pickVisible('.taro_page')
                    || document.getElementById('app')
                    || document.body;
                  container = node ? node.outerHTML : '';
                  text = node ? (node.innerText || '') : '';
            """
            val defaultPick = """
                  // 官方上传的 HTML 是 #root（内部包含 #wm-container），优先取它，
                  // 避免只取首个 div 时漏掉金额/时间等下半部分
                  var node = document.getElementById('root')
                    || document.getElementById('wm-container')
                    || document.querySelector('div');
                  container = node ? node.outerHTML : (document.body ? document.body.outerHTML : '');
                  text = node ? node.innerText : (document.body ? document.body.innerText : '');
            """
            val pick = if (platform == PlatformAdapters.JD) jdPick else defaultPick
            return """
            (function(){
              try {
                // 与官方 getHtml() 一致：只取订单容器，外层包最小 HTML，避免整页脚本/样式
                var container = null;
                var text = '';
                var mini = document.querySelector('.virtual-miniapp-page-container');
                if (mini) {
                  if (mini.shadowRoot) {
                    var p = mini.shadowRoot.querySelector('.p-page-container');
                    container = p ? p.outerHTML : mini.shadowRoot.innerHTML;
                    text = p ? p.innerText : mini.shadowRoot.textContent || '';
                  } else if (mini.contentWindow && mini.contentWindow.document) {
                    var b = mini.contentWindow.document.body;
                    container = b ? b.outerHTML : '';
                    text = b ? b.innerText : '';
                  }
                } else {
                $pick
                }
                if (!container || container.indexOf('努力加载中') >= 0) {
                  XCAndroid.onHtmlError('页面仍在加载（努力加载中），请稍后重试');
                  return;
                }
                // 官方 getAuthValue 口径的取字段文本：querySelector('div').textContent。
                // querySelector 取的是文档顺序首个 div（平台壳 div），textContent 连
                // 折叠/隐藏区块一起带上；再拼一份平台根节点的 textContent 兜住
                // 壳 div 之外的内容（如 Taro 的兄弟节点）。字段提取用正则，重复无害。
                var textAll = '';
                try {
                  var firstDiv = document.querySelector('div');
                  if (firstDiv) textAll = firstDiv.textContent || '';
                } catch (e0) {}
                var rootNode = document.querySelector('.taro_page_show')
                  || document.querySelector('.taro_page')
                  || document.querySelector('.virtual-miniapp-page-container')
                  || document.getElementById('root')
                  || document.getElementById('wm-container');
                if (rootNode) {
                  var rt = rootNode.textContent || '';
                  if (rt && textAll.indexOf(rt.substring(0, 200)) < 0) {
                    textAll = textAll + '\n' + rt;
                  } else if (rt && textAll === '') {
                    textAll = rt;
                  }
                }
                var h = '<!DOCTYPE html><html lang="en"><head><meta charset="UTF-8">' +
                  '<meta name="viewport" content="width=device-width, initial-scale=1.0">' +
                  '<title>Document</title></head><body>' + container + '</body></html>';
                var sc = window.__xcFindScroll ? window.__xcFindScroll() : null;
                // 优先用订单容器自身高度，避免把 SPA 外层（几万 px）当成整页高度
                var wm = document.getElementById('wm-container');
                var wmH = wm ? Math.max(wm.scrollHeight, wm.offsetHeight || 0) : 0;
                var sh;
                if (wmH >= 300 && wmH <= 20000) {
                  sh = wmH;
                } else if (sc && sc.h) {
                  sh = sc.h;
                } else {
                  sh = Math.max(
                    document.body ? document.body.scrollHeight : 0,
                    document.documentElement ? document.documentElement.scrollHeight : 0,
                    window.innerHeight || 0
                  );
                }
                var CH = 180000;
                for (var i = 0; i < h.length; i += CH) {
                  XCAndroid.onHtmlChunk(h.substring(i, i + CH));
                }
                function ck(n) {
                  var m = document.cookie.match(new RegExp('(?:^|; )' + n + '=([^;]*)'));
                  return m ? decodeURIComponent(m[1]) : '';
                }
                XCAndroid.onPageInfo(JSON.stringify({
                  url: location.href,
                  title: document.title,
                  text: text.substring(0, 120000),
                  textAll: textAll.substring(0, 200000),
                  scrollHeight: sh,
                  scrollViewport: sc ? sc.v : (window.innerHeight || 0),
                  scrollTop: sc ? sc.top : (window.scrollY || 0),
                  cssWidth: window.innerWidth || document.documentElement.clientWidth || 0,
                  cookie: document.cookie,
                  userId: ck('userId'),
                  token: ck('token') || ck('oops'),
                  uuid: ck('iuuid'),
                  cssVersion: ck('cssVersion')
                }));
                XCAndroid.onHtmlDone(h.length);
              } catch (e) {
                XCAndroid.onHtmlError(String(e));
              }
            })()
        """
        }

        /**
         * 京东长截图判停的视口锚点探测（仅用于京东，不影响美团/饿了么）：
         * 1) 用 TreeWalker(SHOW_TEXT) 遍历全部可见文本节点，无视 Taro 自定义标签与多层嵌套；
         * 2) 推荐/广告区三路识别：标题文案（含「您/你」变体）+ 属性/图片 alt + 双列商品瀑布流网格
         *    （即使推荐标题是纯图片 banner 也能 100% 精准定位并顺带切掉标题图）；
         * 3) 实付/合计金额识别严格排除推荐区以下内容与顶部「支付方式」行。
         * 只报位置不报内容，不含敏感信息。
         */
        private val JS_JD_ANCHOR_PROBE = """
            (function(){
              try {
                window.__xcJdProbe = function(){
                  var vh = window.innerHeight || 0;
                  var vw = window.innerWidth || document.documentElement.clientWidth || 380;
                  var st = window.__xcScrollTop ? window.__xcScrollTop() : (window.scrollY || 0);
                  function vis(r){ return r && r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < vh; }
                  function isFoldBtnText(t){
                    return (t.indexOf('配送骑手') >= 0 && t.indexOf('支付方式') >= 0) ||
                      t.indexOf('展开详细信息') >= 0 || t.indexOf('展开更多') >= 0;
                  }
                  // 收集当前视口内所有可见叶子文本节点（递归进 shadowRoot）
                  var tNodes = [];
                  function collectText(root){
                    try {
                      var w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
                      var n;
                      while ((n = w.nextNode())) {
                        var raw = n.nodeValue;
                        if (!raw) continue;
                        var t = raw.replace(/\s+/g, '');
                        if (!t) continue;
                        var p = n.parentElement;
                        if (!p) continue;
                        var r = p.getBoundingClientRect();
                        if (!vis(r)) continue;
                        if (r.height > 120) {
                          try {
                            var rg = document.createRange();
                            rg.selectNodeContents(n);
                            var rr = rg.getBoundingClientRect();
                            if (vis(rr)) r = rr;
                          } catch(e1) {}
                        }
                        tNodes.push({
                          t: t,
                          pt: (p.textContent || '').replace(/\s+/g, '').substring(0, 60),
                          top: Math.round(r.top),
                          bottom: Math.round(r.bottom),
                          left: Math.round(r.left),
                          w: Math.round(r.width),
                          h: Math.round(r.height)
                        });
                      }
                    } catch(e0) {}
                  }
                  collectText(document.body || document.documentElement);
                  try {
                    var allShadow = document.querySelectorAll('*');
                    for (var si = 0; si < allShadow.length; si++) {
                      if (allShadow[si].shadowRoot) collectText(allShadow[si].shadowRoot);
                    }
                  } catch(eS) {}

                  // ===== 推荐/广告区探测（三路：文案标题 / 容器属性与图alt / 双列商品卡片网格） =====
                  var recTop = -1, recKind = '';
                  function noteRec(y, kind){
                    if (y < 0) return;
                    if (recTop < 0 || y < recTop) { recTop = y; recKind = kind; }
                  }
                  // 1) 文案标题（同时覆盖「您/你」两种写法）
                  var recWords = [
                    '为您推荐','猜您喜欢','为您精选','猜您想吃','猜您需要','为您挑选','猜您爱买',
                    '为你推荐','猜你喜欢','为你精选','猜你想吃','猜你需要','为你挑选','猜你爱买',
                    '推荐商品','商品推荐','精选商品','好物推荐','精选推荐','热门推荐','相似推荐',
                    '更多推荐','看了又看','大家都在买','附近好店','周边推荐','精选好店','附近美食',
                    '外卖推荐','附近好味','推荐好店','好店推荐','发现好店','更多好店','逛逛好店',
                    '热门好店','专属推荐','超值好物','发现好物','精选好物','热卖好物','更多美食',
                    '继续逛逛','秒送好店','精选商家','外卖热销','附近推荐','更多商家','更多商品',
                    '京东优选','好物优选','逛逛更多','可能还想买','可能喜欢'
                  ];
                  for (var ri = 0; ri < tNodes.length; ri++) {
                    var tn = tNodes[ri];
                    if (tn.t.length > 18) continue;
                    for (var rw = 0; rw < recWords.length; rw++) {
                      if (tn.t.indexOf(recWords[rw]) >= 0) {
                        noteRec(tn.top, 'text');
                        break;
                      }
                    }
                  }
                  // 2) 容器属性 / class / id / data-exp-id / img[alt]（兼容图片 banner 标题）
                  var attrRe = /recommend|youlike|guess[-_]?like|rec[-_]?floor|rec[-_]?list|rec[-_]?wrap|rec[-_]?box|rec[-_]?title|rec[-_]?head|feeds?[-_]?list|waterfall|ad[-_]?floor|similar[-_]?goods|more[-_]?goods|jd[-_]?rec|recm|为您推荐|为你推荐|猜您喜欢|猜你喜欢/i;
                  var allEls = document.querySelectorAll('div,section,ul,img,taro-view-core,taro-image-core');
                  var leftCards = [], rightCards = [];
                  for (var ei = 0; ei < allEls.length; ei++) {
                    var el = allEls[ei];
                    var r = el.getBoundingClientRect();
                    if (!vis(r)) continue;
                    var docTop = st + r.top;
                    // 属性匹配仅看订单信息卡下方（docTop >= 920），且排除包住订单内容的外层大容器
                    if (docTop >= 920 && r.width >= vw * 0.22 && r.height >= 14) {
                      var meta = (el.id || '') + ' ' +
                        (typeof el.className === 'string' ? el.className : '') + ' ' +
                        (el.getAttribute('data-exp-id') || '') + ' ' +
                        (el.getAttribute('data-floor') || '') + ' ' +
                        (el.getAttribute('data-module') || '') + ' ' +
                        (el.getAttribute('aria-label') || '') + ' ' +
                        (el.getAttribute('alt') || '');
                      if (meta.length > 3 && attrRe.test(meta)) {
                        var et = (el.textContent || '');
                        if (et.indexOf('订单编号') < 0 && et.indexOf('下单时间') < 0 && et.indexOf('配送地址') < 0) {
                          noteRec(Math.round(r.top), 'attr');
                        }
                      }
                    }
                    // 3) 双列商品卡片候选：宽占视口 34%~52%，高 >= 140，且在订单信息卡下方
                    if (docTop >= 920 &&
                        r.width >= vw * 0.34 && r.width <= vw * 0.52 &&
                        r.height >= 140 && r.height <= vh * 0.98) {
                      var ct = (el.textContent || '');
                      if (ct.indexOf('订单编号') < 0 && ct.indexOf('下单时间') < 0 && ct.indexOf('配送地址') < 0) {
                        var hasPicOrPrice = (ct.indexOf('¥') >= 0 || ct.indexOf('￥') >= 0);
                        if (!hasPicOrPrice) {
                          var img = el.querySelector('img,taro-image-core');
                          if (img) {
                            var ir = img.getBoundingClientRect();
                            if (ir.width >= 70 && ir.height >= 70) hasPicOrPrice = true;
                          }
                        }
                        if (hasPicOrPrice) {
                          var item = { top: Math.round(r.top), left: Math.round(r.left), w: Math.round(r.width), h: Math.round(r.height) };
                          if (r.left < vw * 0.22) leftCards.push(item);
                          else if (r.left > vw * 0.42) rightCards.push(item);
                        }
                      }
                    }
                  }
                  var gridTop = -1;
                  for (var li = 0; li < leftCards.length; li++) {
                    var L = leftCards[li];
                    for (var rj = 0; rj < rightCards.length; rj++) {
                      var R = rightCards[rj];
                      if (Math.abs(L.top - R.top) < 120 && Math.abs(L.w - R.w) < 40) {
                        var gt = Math.min(L.top, R.top);
                        if (gridTop < 0 || gt < gridTop) gridTop = gt;
                      }
                    }
                  }
                  // 若命中双列商品网格，顺带检查紧贴网格上方 0..76px 的装饰性图片/标题横幅并一并切掉
                  if (gridTop >= 0) {
                    var bannerTop = gridTop;
                    for (var bi = 0; bi < allEls.length; bi++) {
                      var be = allEls[bi];
                      var br = be.getBoundingClientRect();
                      if (!vis(br)) continue;
                      if (br.bottom >= gridTop - 16 && br.bottom <= gridTop + 8 &&
                          br.top >= gridTop - 76 && br.height >= 14 && br.height <= 72 &&
                          br.width >= vw * 0.20) {
                        var bt = (be.textContent || '').replace(/\s+/g, '');
                        if (bt.indexOf('实付') < 0 && bt.indexOf('合计') < 0 && bt.indexOf('小计') < 0 &&
                            bt.indexOf('优惠') < 0 && bt.indexOf('订单') < 0 && bt.indexOf('商家') < 0 &&
                            bt.indexOf('¥') < 0 && bt.indexOf('￥') < 0) {
                          if (Math.round(br.top) < bannerTop) bannerTop = Math.round(br.top);
                        }
                      }
                    }
                    noteRec(bannerTop, 'grid');
                  }

                  // ===== 订单字段 & 实付金额探测（严格忽略推荐区 recTop 以下的文本） =====
                  function findTextRange(words, excludeFold, excludeParentWords, maxLen, belowRecSkip){
                    var minTop = -1, maxBottom = -1;
                    for (var i = 0; i < tNodes.length; i++){
                      var tn = tNodes[i];
                      if (belowRecSkip && recTop >= 0 && tn.top >= recTop) continue;
                      if (tn.t.length > maxLen) continue;
                      if (excludeFold && isFoldBtnText(tn.pt)) continue;
                      var skip = false;
                      if (excludeParentWords) {
                        for (var x = 0; x < excludeParentWords.length; x++) {
                          if (tn.pt.indexOf(excludeParentWords[x]) >= 0) { skip = true; break; }
                        }
                      }
                      if (skip) continue;
                      for (var j = 0; j < words.length; j++){
                        if (tn.t.indexOf(words[j]) >= 0){
                          if (minTop < 0 || tn.top < minTop) minTop = tn.top;
                          if (tn.bottom > maxBottom) maxBottom = tn.bottom;
                          break;
                        }
                      }
                    }
                    return [minTop, maxBottom];
                  }
                  var oid = findTextRange(['订单编号','订单号码','订单号'], false, null, 36, true);
                  var tm  = findTextRange(['下单时间','订单时间','支付时间','送达时间'], false, null, 36, true);
                  var mon = findTextRange(
                    ['实付款','实付金额','实付合计','实际支付','合计实付','应付总额','应付款','总计实付','付款金额','实际付款','共实付','已付款','实付'],
                    false, ['支付方式','配送骑手'], 40, true
                  );
                  var wmon = findTextRange(
                    ['合计','小计','已优惠','共优惠'],
                    false, ['商品合计','商品小计','餐盒','包装','配送费','订单信息'], 30, true
                  );
                  var ext = findTextRange(['支付方式','配送方式','配送骑手','配送服务','骑手','发票信息','订单备注','餐具数量'], true, null, 36, true);
                  return JSON.stringify({
                    orderId: oid[0],   orderIdB: oid[1],
                    time: tm[0],       timeB: tm[1],
                    money: mon[0],     moneyB: mon[1],
                    weakMoney: wmon[0], weakMoneyB: wmon[1],
                    extra: ext[0],     extraB: ext[1],
                    rec: recTop,       recKind: recKind,
                    vh: vh
                  });
                };
                return window.__xcJdProbe();
              } catch (e) { return ''; }
            })()
        """

        /**
         * 京东订单容器的文档底边定位（官方「只截订单容器」语义的近似）：
         * 找含「订单编号/订单号码」的最内层元素，向上找同时包含「下单时间/实付款」
         * 且高度在 200..4000 的祖先作订单卡片；找不到退回 .taro_page_show 底边。
         * 返回文档 CSS 坐标的 bottom；top/bottom 均 <0 表示定位失败。
         * 祖先判定不放「合计」：京东订单卡片里「商品合计」在商品区（¥35.80 那行），
         * 命中它会把盒子收到商品总额就结束，与订单编号同行并排的实付金额行会被裁掉。
         */
        private val JS_JD_ORDER_BOX = """
            (function(){
              try {
                function textOf(el){ return (el.textContent||'').replace(/\s+/g,''); }
                function hasAny(t, words){
                  for (var j=0;j<words.length;j++) if (t.indexOf(words[j])>=0) return true;
                  return false;
                }
                // 同锚点探测：补 Taro 自定义元素，否则京东页面上可能找不到
                // 「订单编号」种子节点
                var els=document.querySelectorAll('span,div,p,dt,dd,label,em,i,strong,taro-view-core,taro-text-core');
                var seed=null;
                for (var i=0;i<els.length;i++){
                  var el=els[i];
                  if (el.childElementCount>2) continue;
                  var r=el.getBoundingClientRect();
                  if (r.width<=0||r.height<=0) continue;
                  var t=textOf(el);
                  if (!t||t.length>40) continue;
                  if (t.indexOf('订单编号')>=0||t.indexOf('订单号码')>=0||t.indexOf('订单号')>=0){ seed=el; break; }
                }
                var box=null;
                if (seed){
                  var node=seed;
                  while (node && node!==document.body){
                    var r=node.getBoundingClientRect();
                    if (r.height>=200 && r.height<=4000){
                      var t=textOf(node);
                      // 只认订单级字段：「合计」是商品合计，会把祖先收小、裁掉实付金额行
                      if (hasAny(t,['下单时间','订单时间','支付时间'])||
                          hasAny(t,['实付款','实付金额','应付总额','实付'])){
                        box=node; break;
                      }
                    }
                    node=node.parentElement;
                  }
                  if (!box){
                    var sr=seed.getBoundingClientRect();
                    if (sr.height>=200 && sr.height<=4000) box=seed.parentElement||seed;
                  }
                }
                if (!box){
                  var pages=document.querySelectorAll('.taro_page_show,.taro_page');
                  for (var k=0;k<pages.length;k++){
                    var pr=pages[k].getBoundingClientRect();
                    if (pr.width>0&&pr.height>0){ box=pages[k]; break; }
                  }
                }
                if (!box) return JSON.stringify({top:-1,bottom:-1});
                var br=box.getBoundingClientRect();
                return JSON.stringify({
                  top: Math.round(br.top + (window.scrollY||0)),
                  bottom: Math.round(br.bottom + (window.scrollY||0))
                });
              } catch (e) { return JSON.stringify({top:-1,bottom:-1}); }
            })()
        """

        /**
         * 清 Web 存储的注入脚本：localStorage/sessionStorage/IndexedDB/
         * Service Worker 注册/CacheStorage。按 origin 隔离，必须对每个相关
         * origin 的页面各执行一次（见 clearWebStorageThen）。
         * 只清 Cookie 不清这些是不够的：饿了么/美团 H5 会把登录态、用户标识缓存在
         * localStorage / Service Worker / CacheStorage 里，Service Worker 还能用旧缓存
         * 把带旧会话的页面直接顶回来——页面进了订单列表，看起来就像「清空登录无效」。
         * framework 的 ServiceWorkerController 只能设置 client/WebSettings，
         * 没有「枚举/注销全部注册」的 API，注销只能靠这里的 JS。
         */
        private const val JS_CLEAR_WEB_STORAGE = """
            (function(){
              try { localStorage.clear(); } catch(e) {}
              try { sessionStorage.clear(); } catch(e) {}
              try {
                if (indexedDB && indexedDB.databases) {
                  indexedDB.databases().then(function(dbs){
                    dbs.forEach(function(d){
                      try { indexedDB.deleteDatabase(d.name); } catch(e) {}
                    });
                  }).catch(function(){});
                }
              } catch(e) {}
              try {
                if (navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
                  navigator.serviceWorker.getRegistrations().then(function(rs){
                    rs.forEach(function(r){
                      try { r.unregister(); } catch(e) {}
                    });
                  }).catch(function(){});
                }
              } catch(e) {}
              try {
                if (window.caches && window.caches.keys) {
                  window.caches.keys().then(function(ks){
                    ks.forEach(function(k){
                      try { caches.delete(k); } catch(e) {}
                    });
                  }).catch(function(){});
                }
              } catch(e) {}
            })();
        """

        /**
         * v394：登录状态的 DOM 探测（isLoginPageUrl 的补充，返回位掩码）。
         * 背景：饿了么被弹回登录时 URL 仍是 h5.ele.me 的订单页（登录表单内嵌在页内），
         * 只看 URL 完全探测不到；而 cookie 名字（unb/cookie2/_tb_token_ 等）登录页自己
         * 也会下发——两者都判不出「停在登录表单」。所以注入本脚本看真实 DOM：
         *  bit0（=1）：页面上有登录表单——可见的手机号输入框 + 验证码/密码输入框，
         *    或「获取验证码/请输入手机号/同意协议并登录/立即登录」等强文案命中两条以上，
         *    或 id/class 含 login/sso/passport 的可见容器 + 至少一条强文案
         *    （排除 ucenter/user-center/usercenter/logged 等「已登录用户中心」类名防误判）；
         *  bit1（=2）：页面上有登录后才会出现的内容——订单操作（再买一单/申请售后/
         *    查看订单等）或订单空态（暂无订单）。
         * 文案用 innerText（display:none 的元素不会出现），输入框/容器都要求真实可见。
         * 饿了么详情页是 miniapp 形态（可能是 iframe），主文档探测不到就再扫同源 iframe；
         * 跨域 iframe 读不到 contentDocument，只能跳过（由 URL/cookie 判定兜底）。
         */
        private const val JS_PROBE_LOGIN_STATE = """
            (function(){
              function scanDoc(doc) {
                var form = 0, content = 0;
                try {
                  var bodyText = (doc.body ? doc.body.innerText : '') || '';
                  function hasText(t) { return bodyText.indexOf(t) >= 0; }

                  var phoneInput = 0, codeInput = 0, pwInput = 0;
                  try {
                    var inputs = doc.querySelectorAll('input');
                    for (var i = 0; i < inputs.length; i++) {
                      var el = inputs[i];
                      try {
                        if (el.getClientRects().length === 0) continue;
                        var rc = el.getBoundingClientRect();
                        if (rc.width <= 0 || rc.height <= 0) continue;
                      } catch (e0) { continue; }
                      var ty = (el.type || '').toLowerCase();
                      var ph = (el.getAttribute('placeholder') || '') + ' ' +
                               (el.getAttribute('aria-label') || '');
                      if (ty === 'password') pwInput = 1;
                      if (ph.indexOf('手机') >= 0 || ph.indexOf('电话') >= 0) phoneInput = 1;
                      if (ph.indexOf('验证码') >= 0 || ph.indexOf('校验码') >= 0 ||
                          ph.indexOf('密码') >= 0) codeInput = 1;
                    }
                  } catch (e1) {}

                  var kw = 0;
                  var strongKws = ['获取验证码', '发送验证码', '请输入手机号',
                                   '同意协议并登录', '验证码登录', '短信验证码', '立即登录'];
                  for (var k = 0; k < strongKws.length; k++) if (hasText(strongKws[k])) kw++;

                  var loginBox = 0;
                  try {
                    var boxes = doc.querySelectorAll(
                      '[id*="login" i],[class*="login" i],[id*="sso" i],' +
                      '[class*="sso" i],[id*="passport" i],[class*="passport" i]');
                    var view = doc.defaultView || window;
                    for (var b = 0; b < boxes.length && !loginBox; b++) {
                      var idAttr = (boxes[b].id || '') + ' ' + (boxes[b].className || '');
                      var idLow = String(idAttr).toLowerCase();
                      // 排除「已登录用户中心」一类容器，避免把用户中心误判成登录框
                      if (idLow.indexOf('ucenter') >= 0 || idLow.indexOf('user-center') >= 0 ||
                          idLow.indexOf('usercenter') >= 0 || idLow.indexOf('logged') >= 0) continue;
                      var cs;
                      try { cs = view.getComputedStyle(boxes[b]); } catch (e2) { continue; }
                      if (cs.display === 'none' || cs.visibility === 'hidden') continue;
                      var rb;
                      try { rb = boxes[b].getBoundingClientRect(); } catch (e3) { continue; }
                      if (rb.width > 100 && rb.height > 60) loginBox = 1;
                    }
                  } catch (e4) {}

                  if ((phoneInput && (codeInput || pwInput)) || kw >= 2 ||
                      (loginBox && kw >= 1)) form = 1;

                  var cKws = ['再买一单', '再来一单', '再次购买', '申请售后', '申请退款',
                              '查看发票', '联系商家', '待收货', '等待收货', '配送中',
                              '订单已完成', '查看订单', '暂无订单', '暂无相关订单'];
                  for (var c = 0; c < cKws.length; c++) {
                    if (hasText(cKws[c])) { content = 1; break; }
                  }
                } catch (err) {}
                return { form: form, content: content };
              }
              var main = scanDoc(document);
              var form = main.form, content = main.content;
              try {
                var frames = document.querySelectorAll('iframe');
                for (var f = 0; f < frames.length && !(form && content); f++) {
                  var fd = null;
                  try { fd = frames[f].contentDocument; } catch (ef) { fd = null; }
                  if (!fd) continue;
                  var fr = scanDoc(fd);
                  if (fr.form) form = 1;
                  if (fr.content) content = 1;
                }
              } catch (eg) {}
              return (form ? 1 : 0) | (content ? 2 : 0);
            })()
        """
    }

    /** JS bridge：HTML 分块回传，避开 evaluateJavascript 的单次 Binder 上限。 */
    private inner class HtmlBridge {
        @JavascriptInterface
        fun onHtmlChunk(chunk: String) {
            synchronized(htmlBuffer) { htmlBuffer.append(chunk) }
        }

        @JavascriptInterface
        fun onPageInfo(json: String) {
            pageInfoJson = json
        }

        @JavascriptInterface
        fun onHtmlDone(total: Int) {
            completePage()
        }

        @JavascriptInterface
        fun onHtmlError(message: String) {
            pageDeferred?.completeExceptionally(IllegalStateException("JS 抓取失败: $message"))
        }

        @JavascriptInterface
        fun onLongScreenChunk(chunk: String) {
            synchronized(longScreenBuffer) { longScreenBuffer.append(chunk) }
        }

        @JavascriptInterface
        fun onLongScreenDone(total: Int) {
            val data = synchronized(longScreenBuffer) { longScreenBuffer.toString() }
            val bytes = decodeDataUrl(data)
            val deferred = longScreenDeferred
            if (bytes != null && bytes.isNotEmpty()) {
                deferred?.complete(bytes)
            } else {
                deferred?.completeExceptionally(IllegalStateException("官方长截图数据为空"))
            }
        }

        @JavascriptInterface
        fun onLongScreenError(message: String) {
            longScreenDeferred?.completeExceptionally(IllegalStateException(message))
        }
    }

    /** 本次订单截图实际走的方案，写进结果弹窗方便排障。 */
    private var captureMethod: String = ""

    /** 每个截图方案的尝试结果（尺寸/内容占比），用于排障。 */
    private var captureLog: String = ""

    private val longScreenBuffer = StringBuilder()
    @Volatile private var longScreenDeferred: CompletableDeferred<ByteArray>? = null

    private val htmlBuffer = StringBuilder()
    @Volatile private var pageInfoJson: String = ""
    @Volatile private var pageDeferred: CompletableDeferred<PageInfo>? = null
    @Volatile private var pageLoadedDeferred: CompletableDeferred<Boolean>? = null

    private lateinit var webView: WebView
    private lateinit var statusText: TextView
    private lateinit var captureButton: Button
    private lateinit var accountButton: Button
    private var capturing = false
    private var activeAccount: SavedWebAccount? = null
    private var accountDialog: AlertDialog? = null

    /** 「清空登录」全流程进行中：期间 onPageFinished 不覆盖状态文案（见 setupWebView）。 */
    @Volatile private var clearingSession = false

    /** 本次加载走了 LOAD_NO_CACHE，下一次 onPageFinished 时恢复默认缓存模式。 */
    @Volatile private var pendingNoCache = false

    /** 清空登录后的重载完成后，校验是否真的落到了登录页（见 verifyClearedSession）。 */
    @Volatile private var verifyClearAfterLoad = false

    /**
     * 快照可能已过期 / 用户正在重新登录。
     * WebView 被弹回登录页时置位（同时持久化到 WebAccountStore 的 stale 标记），
     * 有效登录态落库后清除；onCreate 时由持久化标记初始化。
     * 置位期间绝不把旧快照回填进 Cookie。
     */
    @Volatile private var sessionDirty = false

    /** v394：最近一次 DOM 探测——页面上是否渲染了登录表单（饿了么订单页内嵌登录框等）。 */
    @Volatile private var domShowsLoginForm = false

    /** v394：最近一次 DOM 探测——页面上是否有登录后才会出现的内容（订单列表/订单操作）。 */
    @Volatile private var domShowsLoggedInContent = false

    /** v394：最近一次 DOM 探测是否成功（失败时保持缓存，判定按「未知」保守处理）。 */
    @Volatile private var domProbeOk = false

    /**
     * v395：最近一次切换账号的快照写回是否通过「读回验证」。
     * applyCookies(force=true) 写完会读回确认关键 Cookie 真的落进 CookieManager，
     * 失败自动重写一次；仍失败时置 false——decidePostLoadState 据此不把
     * 「Cookie 没写进去」误判成「账号已过期」（绝不 markStale，提示重试切换即可）。
     */
    @Volatile private var switchCookieWriteVerified = true

    /**
     * v394：落地后延迟判定的「代号」。新一轮加载/路由变化会 +1 作废上一轮还没执行的
     * 判定，避免旧页面的结论覆盖新页面的状态文案。
     */
    @Volatile private var postLoadCheckGen = 0

    /**
     * v394：switchAccount 后等待落地页校验的目标账号。切换不再是「写完 cookie 就算成功」，
     * 要等 onPageFinished + DOM 探测确认页面真的进业务页才算；判定完成（成功/失效）即消费。
     */
    @Volatile private var pendingSwitchVerify: SavedWebAccount? = null

    /** 手动选择的评价截图（图文反馈订单才需要）。 */
    private var evaluationBytes: ByteArray? = null
    private var evaluationStatusUpdater: ((String) -> Unit)? = null

    /** 手动选择的店铺地址截图（官方 store_address_pic：店铺名 OCR 不匹配时需要补传）。 */
    private var storeAddressBytes: ByteArray? = null
    private var storeAddressStatusUpdater: ((String) -> Unit)? = null

    private val pickEvaluation = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } catch (_: Exception) {
                    null
                }
            }
            evaluationBytes = bytes
            evaluationStatusUpdater?.invoke(
                if (bytes != null) "已选择评价截图（${bytes.size / 1024} KB）" else "读取图片失败"
            )
        }
    }

    private val pickStoreAddress = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } catch (_: Exception) {
                    null
                }
            }
            storeAddressBytes = bytes
            storeAddressStatusUpdater?.invoke(
                if (bytes != null) "已选择店铺地址截图（${bytes.size / 1024} KB）" else "读取图片失败"
            )
        }
    }

    private val order: AutoReviewOrder by lazy {
        val platform = intent.getIntExtra(EXTRA_PLATFORM, 1)
        AutoReviewOrder(
            promotionOrderId = intent.getLongExtra(EXTRA_PROMOTION_ORDER_ID, 0L),
            storePlatform = platform,
            platformName = intent.getStringExtra(EXTRA_PLATFORM_NAME)
                ?: when (platform) { 1 -> "美团"; 2 -> "饿了么"; 3 -> "京东"; else -> "未知" },
            storeName = intent.getStringExtra(EXTRA_STORE_NAME) ?: "",
            platformOrderId = intent.getStringExtra(EXTRA_ORDER_ID) ?: "",
            orderAmount = intent.getDoubleExtra(EXTRA_ORDER_AMOUNT, 0.0),
            cashbackAmount = intent.getDoubleExtra(EXTRA_CASHBACK, 0.0),
            rebateConditionStr = intent.getStringExtra(EXTRA_REBATE_CONDITION) ?: "",
            xcStoreId = intent.getLongExtra(EXTRA_XC_STORE_ID, 0L),
        )
    }

    /** 当前平台的 Cookie 采集/写回/失效域列表（v375：不再混用三家平台的域）。 */
    private fun cookieUrls(): List<String> =
        COOKIE_URLS_BY_PLATFORM[order.storePlatform]
            ?: COOKIE_URLS_BY_PLATFORM.getValue(PlatformAdapters.MT)

    /**
     * v395：快照采集域 = 平台采集域 + 授权兄弟域。授权域上的登录 Cookie
     * 不进快照的话，切换账号时会被 expirePlatformCookies 清掉且永远写不回来。
     */
    private fun captureUrls(): List<String> =
        (cookieUrls() + (AUTH_CAPTURE_URLS_BY_PLATFORM[order.storePlatform] ?: emptyList()))
            .distinct()

    /**
     * v395：快照条目写回白名单 = 本平台域 + 本平台的授权兄弟域。
     * 过滤历史混平台快照的语义不变：饿了么快照可以带淘宝授权域，
     * 但美团快照里的淘宝/京东条目照样会被拒之门外。
     */
    private fun urlAllowedInSnapshot(url: String): Boolean {
        if (urlBelongsToPlatform(url, order.storePlatform)) return true
        if ((AUTH_CAPTURE_URLS_BY_PLATFORM[order.storePlatform] ?: emptyList()).contains(url)) return true
        if (order.storePlatform == PlatformAdapters.ELE) {
            val low = url.lowercase()
            if (low.contains("taobao.com") || low.contains("tmall.com")) return true
        }
        return false
    }

    /**
     * 「有没有登录态」的探测地址 = 当前平台的订单列表页。
     * 旧代码写死 MT_ORDER_LIST，饿了么/京东页面也去读美团的 Cookie，
     * 永远判成「未登录」，是饿了么切账号「看似没生效」的帮凶之一。
     */
    private fun loginCheckUrl(): String = PlatformAdapters.orderListUrl(order.storePlatform)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        setupWebView()

        // v375：账号、activeId、stale 标记都按当前平台取——饿了么页面只认饿了么账号，
        // 不会把美团保存的账号/activeId 当成自己的。
        activeAccount = WebAccountStore.load(this, order.storePlatform)
            .firstOrNull { it.id == WebAccountStore.activeId(this, order.storePlatform) }
        updateAccountButton()
        val saved = activeAccount
        // 以 WebView 里现存的会话为准：只有当前确实没有登录态时才回填保存的 Cookie。
        // v373 的教训：每次进页面都 removeAllCookies 再写回旧 Cookie，会把刚登录的新会话覆盖掉。
        // v374：光靠 !hasLoginCookie 还不够——服务端把会话判过期时，往往顺带把本地 token
        // 的名字也清了（Set-Cookie 过期），此刻 !hasLoginCookie 为真，但用户可能
        // 「刚刚才重新登录成功、新会话还在跳转落地中」（典型触发：输完验证码前后跳去
        // 短信 App，进程被杀，回来 Activity 重建走到这里）。这时回填旧快照 =
        // removeAllCookies 把新会话冲掉，页面又被弹回登录页，就是
        // 「不点清除账号、直接登录还是会回到未登录」的根因。
        // 所以加一道持久化的「快照已过期」标记（被登录页弹回时写入）：
        // 被标记的快照绝不再回填，宁可让用户重新登录一次；重新登录成功后立即按 id 更新快照。
        val liveHeader = CookieManager.getInstance().getCookie(loginCheckUrl()) ?: ""
        val snapshotStale = saved != null &&
            WebAccountStore.staleAccountId(this, order.storePlatform) == saved.id
        sessionDirty = snapshotStale
        if (saved == null) {
            loadStartPage()
        } else if (snapshotStale) {
            loadStartPage()
            // loadStartPage 会把 statusText 覆盖成「正在打开订单列表...」，之后再设一次，
            // 保证「登录已过期」的提示是最终可见状态（sessionDirty 已为 true，
            // 后续 handleVisitedUrl 不会重复设置）
            statusText.text = "检测到 ${saved.name} 的登录已过期，请直接重新登录；登录成功后会自动更新账号快照"
        } else if (saved.cookies.isNotEmpty() &&
            !hasLoginCookie(liveHeader) &&
            !hasAnyWebCookie()
        ) {
            // 只有 WebView 里「一个 Cookie 都没有」（全新安装/彻底清空）才回填快照。
            // 只要还残留任何 Cookie 就绝不回填：美团的登录常常在当前页内用弹层/XHR 完成，
            // URL 不会跳到 passport.meituan.com，所以「URL 不是登录页」不能证明会话有效；
            // 此时若清空重写旧快照，会把用户刚登录的新会话冲掉 —— 这就是
            // 「账号过期后不点清除账号、直接登录又被弹回未登录」的根因。
            statusText.text = "正在恢复账号：${saved.name}..."
            applyCookies(saved.cookies) {
                val header = CookieManager.getInstance().getCookie(loginCheckUrl()) ?: ""
                statusText.text = if (hasLoginCookie(header))
                    "已恢复账号：${saved.name}，正在打开订单列表..."
                else
                    "已恢复账号 ${saved.name}，但 Cookie 里没有有效 token，请重新登录并保存"
                loadStartPage()
            }
        } else {
            if (hasLoginCookie(liveHeader)) {
                statusText.text = "已沿用当前登录态：${saved.name}"
            }
            loadStartPage()
        }
    }

    /**
     * 把当前 Cookie 写回账号快照（v374：改按 id 更新，重名账号不再互相覆盖）。
     * 只有「确实有有效登录态」且「当前不在登录页上」才允许写：
     * - 没有有效登录态时绝不写快照，避免登录页的半截/过期 Cookie 覆盖可用快照；
     * - 登录页上的 Cookie 是被弹回的旧值（真正登录成功一定会跳回业务页，届时再落库），
     *   此时写快照还会顺带清掉「快照已过期」标记，等于把过期防线拆掉。
     * @return true 表示当前会话有效且快照已最新（含「本来就一致、无需写盘」的情况）。
     */
    private fun refreshActiveAccountCookies(): Boolean {
        val account = activeAccount ?: return false
        // 切换或清空进行中、切换尚未落地校验完成时绝不自动覆写目标快照，
        // 避免旧账号残留 Cookie 把目标账号快照洗成旧会话！
        if (clearingSession || pendingSwitchVerify != null) return false
        if (isLoginPageUrl(webView.url)) return false
        if (domShowsLoginForm) return false
        val live = captureCookies()
        val joined = live.values.joinToString(";")
        if (!hasLoginCookie(joined)) return false
        if (!sessionDirty && account.cookies == live) return true
        val updated = WebAccountStore.updateCookies(this, order.storePlatform, account.id, live) ?: return false
        activeAccount = updated
        sessionDirty = false
        updateAccountButton()
        return true
    }

    override fun onPause() {
        super.onPause()
        try {
            // refresh 内部已保证：没有有效登录态（登录页半截 Cookie）时不会写快照
            refreshActiveAccountCookies()
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        // 从短信 App 等场景回来：登录可能已通过 XHR 完成（不触发任何页面回调）。
        // 只在「快照被标记过期」且当前确实有有效登录态时补一次落库，避免每次 resume 都写盘。
        try {
            // 从短信 App 回来时登录可能已通过 XHR 完成（不触发页面回调、URL 也不变），
            // 只要现在读到有效 token 就补一次落库。
            // v394：先重新探测 DOM 再落库——缓存的 domShowsLoginForm 可能还是「登录层
            // 还在」的旧状态；此刻页面若已无登录表单，说明弹层已关、登录真完成了，才允许写。
            if (hasLoginCookie(CookieManager.getInstance().getCookie(loginCheckUrl()) ?: "")) {
                probeDomLoginState { form, _ ->
                    if (!form) refreshActiveAccountCookies()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density

    private fun roundedBg(
        fillColor: Int,
        radiusDp: Float,
        strokeColor: Int = 0,
        strokeWidthDp: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(radiusDp)
        setColor(fillColor)
        if (strokeColor != 0 && strokeWidthDp > 0) {
            setStroke(dp(strokeWidthDp), strokeColor)
        }
    }

    private fun pillStateBg(
        normalColor: Int,
        pressedColor: Int,
        disabledColor: Int = 0xFFE3EFEA.toInt(),
    ): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), roundedBg(disabledColor, 999f))
        addState(intArrayOf(android.R.attr.state_pressed), roundedBg(pressedColor, 999f))
        addState(intArrayOf(), roundedBg(normalColor, 999f))
    }

    private fun primaryPillBg(): StateListDrawable = pillStateBg(
        normalColor = 0xFF289C7E.toInt(),
        pressedColor = 0xFF1E7E65.toInt(),
        disabledColor = 0xFFE3EFEA.toInt(),
    )

    private fun stylePillButton(
        btn: Button,
        bgColor: Int,
        pressedColor: Int,
        textColor: Int,
        textSizeSp: Float = 13f,
        padH: Int = 14,
        padV: Int = 8,
    ) {
        btn.setAllCaps(false)
        btn.stateListAnimator = null
        btn.minHeight = 0
        btn.minimumHeight = 0
        btn.minWidth = 0
        btn.minimumWidth = 0
        btn.textSize = textSizeSp
        btn.typeface = Typeface.DEFAULT_BOLD
        btn.setTextColor(textColor)
        btn.background = pillStateBg(bgColor, pressedColor)
        btn.setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    private fun styleSoftEditText(et: EditText) {
        et.background = roundedBg(0xFFF4F8F6.toInt(), 14f)
        et.setTextColor(0xFF1E2B27.toInt())
        et.setHintTextColor(0xFF8FA39C.toInt())
        et.setPadding(dp(14), dp(11), dp(14), dp(11))
        et.textSize = 14f
    }

    private fun createBadgeView(label: String, textColor: Int, bgColor: Int): TextView = TextView(this).apply {
        text = label
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textColor)
        background = roundedBg(bgColor, 999f)
        setPadding(dp(9), dp(3), dp(9), dp(3))
    }

    private fun createDialogActionRow(
        negativeLabel: String,
        positiveLabel: String,
        onNegative: () -> Unit,
        onPositive: () -> Unit,
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val negBtn = Button(this@OrderWebActivity).apply {
            text = negativeLabel
            stylePillButton(
                btn = this,
                bgColor = 0xFFF4F8F6.toInt(),
                pressedColor = 0xFFE6ECEA.toInt(),
                textColor = 0xFF637670.toInt(),
                textSizeSp = 13.5f,
                padH = 12,
                padV = 11,
            )
            setOnClickListener { onNegative() }
        }
        addView(negBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val posBtn = Button(this@OrderWebActivity).apply {
            text = positiveLabel
            stylePillButton(
                btn = this,
                bgColor = 0xFF289C7E.toInt(),
                pressedColor = 0xFF1E7E65.toInt(),
                textColor = 0xFFFFFFFF.toInt(),
                textSizeSp = 14f,
                padH = 12,
                padV = 11,
            )
            setOnClickListener { onPositive() }
        }
        addView(
            posBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        )
    }

    private fun platformBadgeColors(platform: Int): Pair<Int, Int> = when (platform) {
        PlatformAdapters.MT -> 0xFF9F6D19.toInt() to 0xFFFBF4DF.toInt()
        PlatformAdapters.ELE -> 0xFF2B739E.toInt() to 0xFFE7F3FA.toInt()
        PlatformAdapters.JD -> 0xFFB94D55.toInt() to 0xFFFCECED.toInt()
        else -> 0xFF637670.toInt() to 0xFFEBF2EE.toInt()
    }

    private fun createCardDialog(contentView: View): AlertDialog {
        contentView.background = roundedBg(0xFFFFFFFF.toInt(), 24f)
        contentView.clipToOutline = true
        if (contentView is ScrollView) {
            contentView.isVerticalScrollBarEnabled = false
        }
        return AlertDialog.Builder(this)
            .setView(contentView)
            .create()
            .apply {
                setOnShowListener {
                    window?.clearFlags(
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                    )
                    window?.setBackgroundDrawable(
                        InsetDrawable(
                            roundedBg(0xFFFFFFFF.toInt(), 24f),
                            dp(18),
                            dp(24),
                            dp(18),
                            dp(24),
                        )
                    )
                    window?.setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
            }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF3F7F5.toInt())
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFFE2F3EC.toInt(), 0xFFF3F7F5.toInt()),
            )
        }
        val backBtn = TextView(this).apply {
            text = "←"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(0xFF1E2B27.toInt())
            background = roundedBg(0xFFFFFFFF.toInt(), 999f)
            elevation = dpF(1f)
            contentDescription = "返回"
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(34), dp(34)))

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "提交凭证"
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF1E2B27.toInt())
            maxLines = 1
        }
        titleRow.addView(title)
        val (platFg, platBg) = platformBadgeColors(order.storePlatform)
        val platBadge = createBadgeView(order.platformName, platFg, platBg).apply {
            textSize = 10.5f
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        titleRow.addView(
            platBadge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
        )
        titleCol.addView(titleRow)
        val subtitleText = listOf(order.storeName, order.rebateConditionStr)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (subtitleText.isNotBlank()) {
            val subtitle = TextView(this).apply {
                text = subtitleText
                textSize = 11f
                setTextColor(0xFF637670.toInt())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleCol.addView(
                subtitle,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2)
                }
            )
        }
        topBar.addView(
            titleCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            }
        )

        accountButton = Button(this).apply {
            text = "账号"
            stylePillButton(
                btn = this,
                bgColor = 0xFFDFF4EC.toInt(),
                pressedColor = 0xFFCDEBD8.toInt(),
                textColor = 0xFF145C49.toInt(),
                textSizeSp = 12f,
                padH = 12,
                padV = 7,
            )
            maxWidth = dp(108)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { showAccountDialog() }
            setOnLongClickListener {
                val header = CookieManager.getInstance().getCookie(loginCheckUrl()) ?: ""
                val names = header.split(';').mapNotNull { part ->
                    part.substringBefore('=').trim().takeIf { it.isNotEmpty() }
                }
                statusText.text = if (names.isEmpty())
                    "当前订单页没有 Cookie，请先登录"
                else
                    "当前订单页 Cookie：${names.joinToString(", ")}"
                true
            }
        }
        topBar.addView(accountButton)

        val refresh = Button(this).apply {
            text = "刷新"
            stylePillButton(
                btn = this,
                bgColor = 0xFFFFFFFF.toInt(),
                pressedColor = 0xFFEBF2EE.toInt(),
                textColor = 0xFF1E2B27.toInt(),
                textSizeSp = 12f,
                padH = 12,
                padV = 7,
            )
            setOnClickListener { webView.reload() }
        }
        topBar.addView(
            refresh,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            }
        )
        root.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        webView = WebView(this)
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            elevation = dpF(12f)
            val topR = dpF(24f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(topR, topR, topR, topR, 0f, 0f, 0f, 0f)
                setColor(0xFFFFFFFF.toInt())
            }
        }
        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(0xFFF4F8F6.toInt(), 14f)
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val dot = View(this).apply {
            background = roundedBg(0xFF289C7E.toInt(), 99f)
        }
        statusBox.addView(
            dot,
            LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                marginEnd = dp(8)
            }
        )
        statusText = TextView(this).apply {
            text = "请先登录外卖平台，再打开这笔订单的详情页"
            textSize = 12f
            setTextColor(0xFF4E615B.toInt())
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.18f)
        }
        statusBox.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(statusBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        captureButton = Button(this).apply {
            text = "抓取订单页并提交凭证"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setAllCaps(false)
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            setTextColor(
                ColorStateList(
                    arrayOf(
                        intArrayOf(-android.R.attr.state_enabled),
                        intArrayOf(),
                    ),
                    intArrayOf(
                        0xFF6B9387.toInt(),
                        0xFFFFFFFF.toInt(),
                    ),
                )
            )
            background = primaryPillBg()
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { captureAndSubmit() }
        }
        bottom.addView(
            captureButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        )
        root.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        window.statusBarColor = 0xFFE2F3EC.toInt()
        window.navigationBarColor = 0xFFFFFFFF.toInt()
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
    }

    private fun setupWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        // 美团登录链路（passport.meituan.com）和主站不同域，必须允许第三方 Cookie，
        // 否则短信验证码校验通过后拿不到新会话
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadsImagesAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // 不覆盖 UA：美团的短信登录会校验浏览器指纹，
            // 用假 UA（Chrome 120 + Pixel 7）会让登录态下发后立刻失效
        }

        webView.addJavascriptInterface(HtmlBridge(), "XCAndroid")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webView.evaluateJavascript(
                    "window.__xcScrollSelectors=" +
                        PlatformAdapters.scrollContainerSelectors(order.storePlatform)
                            .joinToString(prefix = "[", postfix = "]") { "'$it'" } + ";",
                    null
                )
                webView.evaluateJavascript(JS_SCROLL_HELPERS, null)
                injectOfficialShotScripts()
                pageLoadedDeferred?.complete(true)
                pageLoadedDeferred = null
                // 清空登录后的重载走的是 LOAD_NO_CACHE；页面落地即恢复默认缓存模式，
                // 否则之后所有页面都绕缓存，加载明显变慢
                if (pendingNoCache) {
                    pendingNoCache = false
                    setWebCacheMode(WebSettings.LOAD_DEFAULT)
                }
                // 清空登录流程中的逐域跳转只当「清存储的载体」：直接返回，
                // 否则「正在清除xx登录态...」会被下面的常规状态文案覆盖掉
                if (clearingSession) return
                // v394：URL 命中登录页时仍立即标记快照过期（用户随时可能跳去短信 App、
                // 进程被杀，stale 标记必须第一时间持久化）；最终的状态文案交给
                // schedulePostLoadCheck 的「DOM + Cookie」联合判定——只看 cookie 名字
                // 会把停在登录表单上的页面误报成「登录成功，已更新账号快照」（本次修复的根因）。
                handleVisitedUrl(url)
                schedulePostLoadCheck(url)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (clearingSession) return
                // SPA 的 pushState/replaceState 路由变化不触发 onPageFinished，但会走到这里。
                // 用它兜两件事：探测登录页（置「快照已过期」标记）、路由变化后检测登录态并落库。
                if (handleVisitedUrl(url)) return
                // v394：路由变化同样要走一遍「DOM + Cookie」联合判定（内部自带
                // capturing/clearingSession 拦截，不会覆盖抓取/清理中的状态文案）
                schedulePostLoadCheck(url)
                try {
                    if (loginCookieVisibleAnywhere()) {
                        refreshActiveAccountCookies()
                    }
                } catch (_: Exception) {
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    statusText.text = "页面加载失败：${error?.description ?: ""}"
                }
            }
        }
    }

    /**
     * @param bypassCache 清空登录后的重载必须绕缓存：HTTP 缓存虽然已 clearCache，
     *        但中间层/Service Worker 仍可能交回带旧会话的页面，再加双随机参数兜底。
     *        落地后由 onPageFinished 恢复默认缓存模式（pendingNoCache）。
     */
    private fun loadStartPage(bypassCache: Boolean = false) {
        val url = PlatformAdapters.orderListUrl(order.storePlatform)
        statusText.text = "正在打开${PlatformAdapters.name(order.storePlatform)}订单列表..."
        if (bypassCache) {
            pendingNoCache = true
            setWebCacheMode(WebSettings.LOAD_NO_CACHE)
            // 双随机参数：t= 时间戳之外再拼一个随机串，防任何中间层按完整 URL 命中缓存
            val bust = UUID.randomUUID().toString().replace("-", "").substring(0, 8)
            webView.loadUrl("$url?t=${System.currentTimeMillis()}&_r=$bust")
        } else {
            webView.loadUrl("$url?t=${System.currentTimeMillis()}")
        }
    }

    /**
     * v394：页面落地后不立即下结论。SPA 的订单数据多在 onPageFinished 之后经 XHR 渲染，
     * 立刻探测会把「正在加载」当成「未登录/登录失效」；等 1.5s 再做「DOM + Cookie」
     * 联合判定，给出与页面真实状态一致的状态栏文案。新一轮加载会作废上一轮未执行的判定。
     */
    private fun schedulePostLoadCheck(url: String?) {
        // 抓取/清理登录进行中不判定：此刻覆盖状态文案会干扰正在进行中的流程
        if (capturing || clearingSession || isFinishing) return
        val gen = ++postLoadCheckGen
        webView.postDelayed({
            if (gen != postLoadCheckGen || isFinishing) return@postDelayed
            probeDomLoginState { form, content ->
                if (gen != postLoadCheckGen || isFinishing) return@probeDomLoginState
                decidePostLoadState(url, form, content)
            }
        }, 1500)
    }

    /**
     * v394：DOM 探测当前页面状态（JS_PROBE_LOGIN_STATE 返回位掩码：bit0=页内登录表单，
     * bit1=登录后的内容）。结果同步进 domShowsLoginForm / domShowsLoggedInContent 缓存
     * （refreshActiveAccountCookies 靠缓存拦截「登录页上写快照」），再回调给判定方。
     * 探测失败（页面正在跳转等）时缓存保持不变，按「未知」保守处理。
     */
    private fun probeDomLoginState(onResult: (form: Boolean, content: Boolean) -> Unit) {
        try {
            webView.evaluateJavascript(JS_PROBE_LOGIN_STATE) { result ->
                val bits = result?.trim()?.toIntOrNull()
                if (bits != null) {
                    domProbeOk = true
                    domShowsLoginForm = (bits and 1) != 0
                    domShowsLoggedInContent = (bits and 2) != 0
                } else {
                    domProbeOk = false
                }
                onResult(domShowsLoginForm, domShowsLoggedInContent)
            }
        } catch (_: Exception) {
            onResult(domShowsLoginForm, domShowsLoggedInContent)
        }
    }

    /**
     * v394：是否「真的登录成功」的三重判定。cookie 里有没有疑似登录 Cookie 只是必要
     * 条件：登录页自己也会下发 unb/cookie2/_tb_token_/token/oops 这些名字，切换账号时
     * 旧 cookie 也残留——只看 cookie 正是「页面停在登录表单却报登录成功」的根因。
     * 三者同时成立才允许报「登录成功，已更新账号快照」：
     *  1) 不在登录页：URL 判定 + DOM 登录表单探测（饿了么订单页内嵌登录框靠后者）；
     *  2) 页面上有登录后才有的内容（订单列表/订单操作/订单空态）；
     *  3) Cookie 里仍有疑似登录 Cookie。
     */
    private fun isActuallyLoggedIn(url: String?, domLoginForm: Boolean, domContent: Boolean): Boolean {
        if (isLoginPageUrl(url)) return false
        if (domLoginForm) return false
        if (!domContent) return false
        return loginCookieVisibleAnywhere()
    }

    /**
     * v394：页面落地后的统一判定，替代原 onPageFinished 里只看 cookie 的分支。
     * 顺序：
     *  1. 「清空登录」后的落地校验（verifyClearedSession，含 DOM 探测结果）；
     *  2. 停在登录页（URL 或 DOM 探测到登录表单）→ 如实提示，绝不报成功、绝不写快照，
     *     有账号在身（含刚切换的目标账号）就把快照标 stale；
     *  3. isActuallyLoggedIn 三重判定通过 → 真正的「登录成功，已更新账号快照」；
     *  4. cookie 疑似有效且不在登录页，但内容特征没认出来（页面仍在渲染/样式没收录）→
     *     保守的「已登录」，不下「成功更新快照」的强结论；探测成功才允许落库；
     *  5. 其余 → 未登录提示。
     */
    private fun decidePostLoadState(url: String?, domLoginForm: Boolean, domContent: Boolean) {
        val platName = PlatformAdapters.name(order.storePlatform)
        // 「清空登录」的落地校验优先于常规登录态判定
        if (verifyClearAfterLoad) {
            verifyClearAfterLoad = false
            verifyClearedSession(url, domLoginForm)
            return
        }
        val switchTarget = pendingSwitchVerify
        if (switchTarget != null) pendingSwitchVerify = null
        val onLoginUrl = isLoginPageUrl(url)
        val header = CookieManager.getInstance().getCookie(loginCheckUrl()) ?: ""
        Log.d("XCAccount",
            "postLoad url=${url?.take(60)} loginUrl=$onLoginUrl form=$domLoginForm " +
                "content=$domContent loginCookie=${hasLoginCookie(header)} writeOk=$switchCookieWriteVerified")
        when {
            // 停在登录页 / DOM 探测到登录表单。v395 防误判：只有「Cookie 也确实没了」
            // 才判失效标 stale——
            //  - 登录页 URL + Cookie 仍在：多半是授权中转被 1.5s 定时器碰上（饿了么登录
            //    本来就要路过 login.m.taobao.com），下一轮导航就会落回业务页；
            //  - DOM 探测命中 + Cookie 仍在：订单页里的登录引导/广告位也会带「立即登录」
            //    字样和 login 类容器，误标会把刚保存的好快照永久拉黑；
            //  - 本轮切换写回验证失败：Cookie 没写进去 ≠ 账号过期，绝不标 stale。
            onLoginUrl || domLoginForm -> {
                // v395：跨全部采集域（含授权域）判断，登录态在授权域上的平台不算过期
                val cookieOk = loginCookieVisibleAnywhere()
                val account = activeAccount ?: switchTarget
                when {
                    account == null ->
                        statusText.text = "当前在${platName}登录页，请先登录；登录成功后会自动记住会话"
                    switchTarget != null && !switchCookieWriteVerified -> {
                        statusText.text = "已切换到 ${switchTarget.name}，但 Cookie 写入未成功（并非账号过期）；请再点一次该账号切换"
                    }
                    !cookieOk -> {
                        // 真失效：登录页/登录表单 + 登录 Cookie 已消失
                        sessionDirty = true
                        WebAccountStore.markStale(this, order.storePlatform, account.id)
                        Log.d("XCAccount", "markStale(${account.name}) loginUrl=$onLoginUrl domForm=$domLoginForm")
                        statusText.text = when {
                            switchTarget != null ->
                                "已切换到 ${switchTarget.name}，但该账号登录已失效，请重新登录并保存"
                            else ->
                                "检测到 ${account.name} 的登录已过期，请直接重新登录；登录成功后会自动更新账号快照"
                        }
                    }
                    switchTarget != null ->
                        statusText.text = "已切换到 ${switchTarget.name}，正在通过登录授权页校验会话…若能自动跳回订单列表即切换成功；长时间停在登录页再重新登录"
                    else ->
                        statusText.text = "页面出现登录引导，但当前账号 Cookie 仍有效；若页面能显示订单列表即可正常使用，无需重新登录"
                }
            }
            // 真正登录成功：非登录页 + 页面有登录后内容 + cookie 有效
            isActuallyLoggedIn(url, domLoginForm, domContent) -> {
                val wasDirty = sessionDirty
                val fresh = refreshActiveAccountCookies()
                statusText.text = when {
                    switchTarget != null ->
                        "已切换到 ${switchTarget.name}，登录有效\n打开订单详情后点「抓取订单页并提交凭证」"
                    wasDirty && fresh && activeAccount != null ->
                        "登录成功，已更新账号快照：${activeAccount?.name}\n打开订单详情后点「抓取订单页并提交凭证」"
                    activeAccount == null ->
                        "已登录。点右上角「账号」→「保存当前账号」可记住会话\n打开订单详情后点「抓取订单页并提交凭证」"
                    else ->
                        "已登录：${url ?: ""}\n打开订单详情后点「抓取订单页并提交凭证」"
                }
            }
            // cookie 疑似有效、不在登录页，但内容特征没认出来：保守提示；
            // 只有 DOM 探测成功（明确没有登录表单）才允许落库，探测失败时宁可不动快照
            hasLoginCookie(header) -> {
                if (domProbeOk && (switchTarget != null || activeAccount != null)) {
                    refreshActiveAccountCookies()
                }
                statusText.text = if (switchTarget != null)
                    "已切换到 ${switchTarget.name}：${url ?: ""}\n打开订单详情后点「抓取订单页并提交凭证」"
                else
                    "已登录：${url ?: ""}\n打开订单详情后点「抓取订单页并提交凭证」"
            }
            // 未登录
            else ->
                statusText.text = "页面已加载：${url ?: ""}\n请先登录$platName，登录后会自动记住会话"
        }
    }

    private fun updateAccountButton() {
        accountButton.text = activeAccount?.let { "账号 · ${it.name}" } ?: "账号"
    }

    private fun showAccountDialog() {
        // v375：只列出当前平台的账号。旧实现全局一份列表，
        // 饿了么保存的账号会出现在美团页面的账号列表里（用户可见的串号）。
        val accounts = WebAccountStore.load(this, order.storePlatform)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        layout.addView(TextView(this).apply {
            text = "${PlatformAdapters.name(order.storePlatform)}网页账号"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF1E2B27.toInt())
        })
        layout.addView(
            TextView(this).apply {
                text = if (accounts.isEmpty())
                    "还没有保存的${PlatformAdapters.name(order.storePlatform)}账号。先在网页里登录，再点下方保存。"
                else
                    "点按账号卡片即可切换当前登录会话："
                textSize = 12.5f
                setTextColor(0xFF637670.toInt())
                setLineSpacing(0f, 1.2f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        )
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        accounts.forEach { account ->
            val isCurrent = activeAccount?.id == account.id
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(
                    if (isCurrent) 0xFFEAF7F2.toInt() else 0xFFF4F8F6.toInt(),
                    16f,
                )
                setPadding(dp(12), dp(8), dp(10), dp(8))
            }
            val nameBtn = Button(this).apply {
                text = "${account.name}${if (isCurrent) " · 当前" else ""}\n${fmt.format(Date(account.savedAt))}"
                textSize = 13f
                typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setAllCaps(false)
                stateListAnimator = null
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                background = ColorDrawable(Color.TRANSPARENT)
                setTextColor(if (isCurrent) 0xFF145C49.toInt() else 0xFF1E2B27.toInt())
                setLineSpacing(0f, 1.2f)
                setPadding(dp(4), dp(4), dp(8), dp(4))
                setOnClickListener { switchAccount(account) }
            }
            row.addView(nameBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val delBtn = Button(this).apply {
                text = "删除"
                stylePillButton(
                    btn = this,
                    bgColor = 0xFFFDEEEE.toInt(),
                    pressedColor = 0xFFF8D8D8.toInt(),
                    textColor = 0xFFD45D5D.toInt(),
                    textSizeSp = 12f,
                    padH = 12,
                    padV = 6,
                )
                setOnClickListener {
                    WebAccountStore.delete(this@OrderWebActivity, order.storePlatform, account.id)
                    if (activeAccount?.id == account.id) {
                        activeAccount = null
                        updateAccountButton()
                    }
                    showAccountDialog()
                }
            }
            row.addView(delBtn)
            layout.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                }
            )
        }
        val saveBtn = Button(this).apply {
            text = "保存当前账号"
            stylePillButton(
                btn = this,
                bgColor = 0xFF289C7E.toInt(),
                pressedColor = 0xFF1E7E65.toInt(),
                textColor = 0xFFFFFFFF.toInt(),
                textSizeSp = 14f,
                padH = 16,
                padV = 11,
            )
            setOnClickListener {
                accountDialog?.dismiss()
                promptSaveAccount()
            }
        }
        layout.addView(
            saveBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            }
        )
        val newLoginBtn = Button(this).apply {
            text = "清空登录，登录新账号"
            stylePillButton(
                btn = this,
                bgColor = 0xFFFEEFE9.toInt(),
                pressedColor = 0xFFFBDCD0.toInt(),
                textColor = 0xFFE07252.toInt(),
                textSizeSp = 13.5f,
                padH = 16,
                padV = 10,
            )
            setOnClickListener {
                accountDialog?.dismiss()
                activeAccount = null
                WebAccountStore.setActiveId(this@OrderWebActivity, order.storePlatform, null)
                // v394：清空登录后不再有待校验的切换账号
                pendingSwitchVerify = null
                // 清空登录 ≠ 删除账号快照：列表里的旧账号全部保留，用户之后仍可切回。
                // 但本平台的 stale 标记要一并清掉：不清的话下次进页面会把旧快照
                // 继续当「已过期」处理，与「重新登录新账号」的语义冲突
                WebAccountStore.clearStale(this@OrderWebActivity, order.storePlatform, null)
                sessionDirty = false
                updateAccountButton()
                // v393：旧实现只 expirePlatformCookies 就重载——Cookie 清不干净 +
                // SW/localStorage 残留，服务端照样认旧会话，页面直接进订单列表，
                // 看起来就是「按钮无效」。现在走 clearPlatformSession 全量清理，
                // 重载后由 verifyClearedSession 校验是否真的落到登录页。
                // 绝不能用 removeAllCookies（全局清，会把另外两家平台的登录态一起干掉）
                clearPlatformSession {
                    verifyClearAfterLoad = true
                    loadStartPage(bypassCache = true)
                }
            }
        }
        layout.addView(
            newLoginBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )
        val closeBtn = Button(this).apply {
            text = "关闭"
            stylePillButton(
                btn = this,
                bgColor = 0xFFF4F8F6.toInt(),
                pressedColor = 0xFFE6ECEA.toInt(),
                textColor = 0xFF637670.toInt(),
                textSizeSp = 13.5f,
                padH = 16,
                padV = 10,
            )
            setOnClickListener { accountDialog?.dismiss() }
        }
        layout.addView(
            closeBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        )
        accountDialog?.dismiss()
        accountDialog = createCardDialog(ScrollView(this).apply { addView(layout) })
        accountDialog?.show()
    }

    private fun promptSaveAccount() {
        // 计数只算当前平台的账号，饿了么的第一个账号也叫「账号1」
        val count = WebAccountStore.load(this, order.storePlatform).size + 1
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        layout.addView(TextView(this).apply {
            text = "保存当前账号"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF1E2B27.toInt())
        })
        layout.addView(
            TextView(this).apply {
                text = "保存当前网页登录态，方便下次一键切换"
                textSize = 12.5f
                setTextColor(0xFF637670.toInt())
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        )
        val et = EditText(this).apply {
            setText("账号$count")
            hint = "账号名称"
            setSingleLine(true)
            styleSoftEditText(this)
        }
        layout.addView(
            et,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            }
        )
        lateinit var dialog: AlertDialog
        val btnRow = createDialogActionRow(
            negativeLabel = "取消",
            positiveLabel = "保存",
            onNegative = { dialog.dismiss() },
            onPositive = {
                dialog.dismiss()
                val name = et.text.toString().trim().ifEmpty { "账号$count" }
                // v395：保存前校验登录态。登录页上/跳转中按下保存会存下半截 Cookie，
                // 切换到这种快照必被弹回登录页，再被标 stale——
                // 「刚保存的账号切过去说登录已失效」的另一半根因。宁可拒存也别存坏的。
                if (isLoginPageUrl(webView.url)) {
                    val msg = "当前仍在登录页，请等页面跳转回订单列表后再保存账号"
                    statusText.text = msg
                    Toast.makeText(this@OrderWebActivity, msg, Toast.LENGTH_SHORT).show()
                    return@createDialogActionRow
                }
                val cookies = captureCookies()
                if (cookies.isEmpty()) {
                    val msg = "没有可保存的 Cookie，请先在网页里登录${PlatformAdapters.name(order.storePlatform)}"
                    statusText.text = msg
                    Toast.makeText(this@OrderWebActivity, msg, Toast.LENGTH_SHORT).show()
                    return@createDialogActionRow
                }
                val joined = cookies.values.joinToString(";")
                if (!hasLoginCookie(joined)) {
                    val msg = "当前未检测到有效登录态，请先完成登录再保存"
                    statusText.text = msg
                    Toast.makeText(this@OrderWebActivity, msg, Toast.LENGTH_SHORT).show()
                    Log.d("XCAccount", "save rejected: no login cookie, urls=${cookies.size}")
                    return@createDialogActionRow
                }
                // v375：保存时写入当前平台，之后只出现在该平台的账号列表里
                activeAccount = WebAccountStore.upsert(this@OrderWebActivity, order.storePlatform, name, cookies)
                updateAccountButton()
                Log.d("XCAccount", "saved account ${activeAccount?.name}: ${cookies.size} urls")
                val okMsg = "已保存账号：${activeAccount?.name}（${cookies.size} 个域）"
                statusText.text = okMsg
                Toast.makeText(this@OrderWebActivity, okMsg, Toast.LENGTH_SHORT).show()
                showAccountDialog()
            },
        )
        layout.addView(
            btnRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18)
            }
        )
        dialog = createCardDialog(layout)
        dialog.show()
    }

    private fun captureCookies(): Map<String, String> {
        val cm = CookieManager.getInstance()
        val out = linkedMapOf<String, String>()
        // v375：只抓当前平台的域。旧的混合 COOKIE_URLS 会把三家平台的 Cookie
        // 一起塞进同一份快照，饿了么账号里混着美团 Cookie，切换时又写回别人平台。
        // v395：改用 captureUrls()——授权兄弟域（饿了么的淘宝授权域等）也必须进快照，
        // 否则切换账号时它们被 expire 掉后无从写回，刚保存的账号必死。
        captureUrls().forEach { url ->
            val c = cm.getCookie(url)
            if (!c.isNullOrBlank()) out[url] = c
        }
        webView.url?.let { current ->
            // 只在当前页也属于本平台时才补充采集（登录/详情页常在平台自己的子域上）
            if (out.keys.none { it == current } &&
                urlBelongsToPlatform(current, order.storePlatform)
            ) {
                val c = cm.getCookie(current)
                if (!c.isNullOrBlank()) out[current] = c
            }
        }
        return out
    }

    private fun switchAccount(account: SavedWebAccount) {
        if (account.platform != order.storePlatform) return
        if (account.cookies.isEmpty()) {
            val msg = "该账号没有保存 Cookie，请重新登录后保存"
            statusText.text = msg
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        val joined = account.cookies.values.joinToString(";")
        if (!hasLoginCookie(joined)) {
            val msg = "账号 ${account.name} 的快照里没有有效登录 Cookie，请重新登录后保存"
            statusText.text = msg
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        accountDialog?.dismiss()
        // 1. 立即作废旧页面的延时检测并上锁，防止旧账号 Cookie 在切换中途把目标账号快照覆写掉！
        ++postLoadCheckGen
        clearingSession = true
        pendingSwitchVerify = account
        switchCookieWriteVerified = false
        activeAccount = account
        WebAccountStore.setActiveId(this, order.storePlatform, account.id)
        WebAccountStore.clearStale(this, order.storePlatform, account.id)
        sessionDirty = false
        updateAccountButton()
        statusText.text = "正在切换账号：${account.name}..."
        Log.d("XCAccount", "switchAccount -> ${account.name}, snapshot ${account.cookies.size} urls")

        // 2. 强制绕开缓存 + 仅清空当前平台的 WebStorage（localStorage/IndexedDB/SW/CacheStorage），
        //    彻底隔离上一个账号的 SPA 缓存与存储，且绝不影响另外两家平台！
        setWebCacheMode(WebSettings.LOAD_NO_CACHE)
        clearCurrentPlatformWebStorageInstant()
        try {
            webView.clearCache(true)
            webView.clearHistory()
        } catch (_: Exception) {
        }

        // 3. 失效当前平台旧 Cookie → 按「根域 Domain → 子域 → host-only」写回目标账号 Cookie → 重载
        applyCookies(account.cookies, force = true) {
            clearingSession = false
            if (switchCookieWriteVerified) {
                statusText.text = "已切换到 ${account.name}，正在打开订单列表..."
            } else {
                statusText.text = "已切换到 ${account.name}，正在校验登录态..."
            }
            webView.clearCache(true)
            loadStartPage(bypassCache = true)
        }
    }

    /**
     * 瞬时清理当前平台全部相关 origin 的 localStorage / IndexedDB（WebStorage.deleteOrigin），
     * 并对当前已加载文档注入 JS 清理 sessionStorage / CacheStorage / ServiceWorker。
     * 只清理当前平台的域，绝不触碰另外两家平台。
     */
    private fun clearCurrentPlatformWebStorageInstant() {
        try {
            val ws = WebStorage.getInstance()
            val origins = (expireUrls() + captureUrls() + listOfNotNull(webView.url?.takeIf { urlAllowedInSnapshot(it) }))
                .mapNotNull { originOf(it) }
                .distinct()
            origins.forEach { origin ->
                try {
                    ws.deleteOrigin(origin)
                    ws.deleteOrigin("$origin/")
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        try {
            val cur = webView.url
            if (cur != null && urlAllowedInSnapshot(cur)) {
                webView.evaluateJavascript(JS_CLEAR_WEB_STORAGE, null)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 只失效「当前平台」的 Cookie（清空登录 / 切换账号共用）。
     * v375：绝不能用 removeAllCookies——它是全局的，会把美团/饿了么/京东三家
     * 的会话一起清掉，用户每切一次账号，其它平台也得重新登录（问题 3 的根因）。
     * Android CookieManager 没有按域删除的 API，等价做法是逐个覆盖：
     * 读出现有 Cookie 名，用 setCookie(name=; Max-Age=0) 置空并立即过期（同名覆盖即删除）。
     * v393 两个补丁：
     * 1. 域列表不再限于采集用的 COOKIE_URLS_BY_PLATFORM——登录态常种在授权兄弟域
     *    （饿了么的淘宝授权域、京东的 plogin），见 EXTRA_EXPIRE_URLS_BY_PLATFORM；
     * 2. 每个名字写两套：不带 Domain（覆盖 host-only cookie）和带 Domain=<主域>
     *    （覆盖种在主域上的 domain cookie）。
     * v396 核心修复（切换账号被 login?force=true 弹回登录页的根因）：
     * 「Max-Age=0; Path=/」只能删「Path=/ 且 host-only」的 cookie。原 cookie 若带
     * Domain=.meituan.com / Domain=waimai.meituan.com（domain cookie），或 Path 不是 /，
     * 上面两套写法都删不掉它——置空+写回后 WebView 里同名新旧两份并存，服务端取到
     * 旧会话 token 判会话异常 → force 重新登录（写回验证 10/10 通过也照样死）。
     * 现在按 EXPIRE_DOMAIN_MATRIX_BY_PLATFORM 的 Domain×Path 矩阵逐个置空：
     * 每个名字 × 每个能 host-match 的 Domain 属性 × Path=/ 与不带 Path，全变体覆盖。
     * getCookie 请求头看不到原 cookie 的 Domain/Path，宁可多写几十条空 cookie 也不能留残留。
     */
    private fun expirePlatformCookies(onDone: () -> Unit) {
        val cm = CookieManager.getInstance()
        val domainMatrix = EXPIRE_DOMAIN_MATRIX_BY_PLATFORM[order.storePlatform]
            ?: EXPIRE_DOMAIN_MATRIX_BY_PLATFORM.getValue(PlatformAdapters.MT)
        var expireCount = 0
        try {
            expireUrls().forEach { url ->
                val header = cm.getCookie(url) ?: return@forEach
                val host = Uri.parse(url).host?.lowercase() ?: return@forEach
                header.split(';').forEach { raw ->
                    val name = raw.substringBefore('=').trim()
                    if (name.isEmpty()) return@forEach
                    var wrote = false
                    domainMatrix.forEach { domain ->
                        // CookieManager 对 host 覆盖不了的 Domain 属性会拒绝/无效，
                        // 只写 domain-match 的变体（null = host-only，必 match）
                        if (domain == null || hostMatchesDomain(host, domain)) {
                            if (domain == null) {
                                cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/")
                                cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0")
                            } else {
                                cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=$domain")
                                cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Domain=$domain")
                            }
                            expireCount += 2
                            wrote = true
                        }
                    }
                    if (!wrote) {
                        cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/")
                        cm.setCookie(url, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0")
                        expireCount += 2
                    }
                }
            }
            cm.flush()
            Log.d("XCAccount", "expirePlatformCookies platform=${order.storePlatform} urls=${expireUrls().size} expire-writes=$expireCount")
        } catch (_: Exception) {
            // 单个 setCookie 失败不能吞掉整个流程：缓存/存储还是要清，回调必须发
        }
        // 给 CookieManager 一点生效时间再回调，随后写回新快照/重载页面
        webView.postDelayed(onDone, 300)
    }

    /**
     * v396：RFC 6265 domain-match——host 等于 domain，或是 domain 的子域
     * （Domain=meituan.com 可被 h5.waimai.meituan.com 写；Domain=.waimai.meituan.com
     * 只能被 *.waimai.meituan.com 写，i.meituan.com 就不行）。
     */
    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        val d = domain.removePrefix(".").lowercase()
        if (host == d) return true
        return host.endsWith(".$d")
    }

    /** 失效 Cookie 用的域 = 平台采集域 + 授权兄弟域（只宽不窄，见 EXTRA_EXPIRE_URLS 注释）。 */
    private fun expireUrls(): List<String> =
        (cookieUrls() + (EXTRA_EXPIRE_URLS_BY_PLATFORM[order.storePlatform] ?: emptyList()))
            .distinct()

    /** 取 URL 的 origin（scheme://host）。localStorage/Service Worker 都按 origin 隔离。 */
    private fun originOf(url: String): String? {
        val uri = Uri.parse(url)
        val host = uri.host ?: return null
        val scheme = uri.scheme ?: "https"
        return "$scheme://$host"
    }

    /** 当前平台需要逐 origin 清存储的页面列表。 */
    private fun storageClearUrls(): List<String> =
        STORAGE_CLEAR_URLS_BY_PLATFORM[order.storePlatform]
            ?: STORAGE_CLEAR_URLS_BY_PLATFORM.getValue(PlatformAdapters.MT)

    /**
     * 同时设置 WebView 与 Service Worker 的 HTTP 缓存模式。
     * ServiceWorkerController 只能配置 client/settings，没有「注销全部 SW」的能力
     * （注销靠 JS_CLEAR_WEB_STORAGE），但把 SW 的 fetch 也调成绕缓存，
     * 可以防止清空登录后 SW 仍从自己的缓存把带旧会话的页面顶回来。
     */
    private fun setWebCacheMode(mode: Int) {
        try {
            webView.settings.cacheMode = mode
        } catch (_: Exception) {
        }
        try {
            ServiceWorkerController.getInstance()
                .serviceWorkerWebSettings.cacheMode = mode
        } catch (_: Exception) {
            // 个别 ROM 上 ServiceWorker 初始化可能失败，忽略——WebView 自身模式已生效
        }
    }

    /**
     * 「清空登录，登录新账号」的完整清理流程（v393）。
     * 旧实现只清 Cookie 就重载，三个漏洞导致「看起来无效」：
     *  1. 淘宝授权域等兄弟域上的会话 Cookie 没清 → 服务端仍认为已登录；
     *  2. Service Worker / localStorage / CacheStorage 里的登录态与页面态没清，
     *     H5 用它们自行恢复会话或用旧缓存渲染订单列表；
     *  3. 重载走 HTTP 缓存，可能直接交回带旧会话的页面。
     * 顺序：置空 Cookie（含兄弟域、双 Path/Domain 写法）→ 清 WebView 缓存/历史/表单
     * → 逐 origin 注入脚本清 Web 存储 → 回调重载（绕缓存）。
     * 全程不清另外两家平台的任何数据（绝不用 removeAllCookies / clearFormData 之外的全局清）。
     */
    private fun clearPlatformSession(onDone: () -> Unit) {
        clearingSession = true
        statusText.text = "正在清除${PlatformAdapters.name(order.storePlatform)}登录态..."
        // 从第一跳起就绕开 HTTP 缓存：流程自己要加载平台页面注入脚本，
        // 若走缓存，SW/HTTP 缓存会把带旧会话的页面顶回来，清理就被短路了
        setWebCacheMode(WebSettings.LOAD_NO_CACHE)
        clearCurrentPlatformWebStorageInstant()
        expirePlatformCookies {
            try {
                // clearCache(true) 清内存+磁盘网络缓存；历史与表单一并清，
                // 避免自动填充把上一个账号的手机号填回登录框
                webView.clearCache(true)
                webView.clearHistory()
                webView.clearFormData()
            } catch (_: Exception) {
            }
            clearWebStorageThen {
                clearingSession = false
                onDone()
            }
        }
    }

    /**
     * 逐 origin 清 localStorage/sessionStorage/IndexedDB/Service Worker/CacheStorage。
     * Android 没有跨 origin 清存储的 API，只能把 WebView 开到对应 origin 再注入
     * JS_CLEAR_WEB_STORAGE。顺序：先在当前页（通常正停在平台页上）执行一遍，
     * 再逐个加载 STORAGE_CLEAR_URLS_BY_PLATFORM 里的域；每个页面最多等 5 秒，
     * 打不开就跳过——回调在 finally 里，任何分支都保证触发。
     */
    private fun clearWebStorageThen(onDone: () -> Unit) {
        lifecycleScope.launch {
            try {
                val doneOrigins = mutableSetOf<String>()
                val current = webView.url
                if (current != null && urlBelongsToPlatform(current, order.storePlatform)) {
                    webView.evaluateJavascript(JS_CLEAR_WEB_STORAGE, null)
                    originOf(current)?.let { doneOrigins.add(it) }
                }
                val urls = storageClearUrls()
                if (urls.isEmpty()) {
                    delay(150)
                }
                for (url in urls) {
                    val target = originOf(url) ?: continue
                    if (target in doneOrigins) continue
                    val deferred = CompletableDeferred<Boolean>()
                    pageLoadedDeferred = deferred
                    // 带 cache-buster：避免该 origin 的 SW/HTTP 缓存接管这次加载
                    val sep = if (url.contains('?')) '&' else '?'
                    webView.loadUrl("$url${sep}_xc=${System.currentTimeMillis()}")
                    try {
                        withTimeoutOrNull(5_000) { deferred.await() }
                    } catch (_: Exception) {
                    }
                    pageLoadedDeferred = null
                    // 脚本要跑在「实际落地」的 origin 上（订单页常被 302 带去登录域）；
                    // 落地 origin 记为已处理，目标 origin 没落地就留给下次清空再试
                    webView.evaluateJavascript(JS_CLEAR_WEB_STORAGE, null)
                    webView.url?.let { live -> originOf(live)?.let { doneOrigins.add(it) } }
                    // 给 SW 注销/IndexedDB 删除等异步动作一点完成时间
                    delay(250)
                }
            } catch (_: Exception) {
            } finally {
                // 任何分支（包括上面全部 catch 掉的异常）都必须回调：外层还要靠它重载页面
                onDone()
            }
        }
    }

    /**
     * 清空登录后的落地页校验：清完重载订单列表页，确认旧会话真的没了。
     * - 仍能读到登录 Cookie → 没清干净，明确提示重试；
     * - 落到登录页 → 正常，「已清除，请登录新账号」
     *   （v394：URL 判定之外补 DOM 探测——饿了么的登录表单内嵌在订单页 URL 里，URL 看不出来）；
     * - Cookie 已清但没跳登录页 → 服务端用其它方式识别了会话（或平台用页内登录框），
     *   如实告知用户怎么处理，不能静默装作已清空。
     */
    private fun verifyClearedSession(url: String?, domLoginForm: Boolean) {
        val platName = PlatformAdapters.name(order.storePlatform)
        val header = CookieManager.getInstance().getCookie(loginCheckUrl()) ?: ""
        statusText.text = when {
            hasLoginCookie(header) ->
                "未能彻底清空$platName 登录态（仍能读到登录 Cookie）。请再点一次「清空登录，登录新账号」；" +
                    "若反复失败，请完全退出本页后重进再清，或改用短信验证码登录后保存为新账号"
            isLoginPageUrl(url) || domLoginForm ->
                "已清除$platName 登录态，请在页面中登录新账号；登录后点右上角「账号」→「保存当前账号」"
            else ->
                "本机登录 Cookie 已清空，但页面没有跳到登录页。若显示的仍是原账号订单，" +
                    "说明服务端用其它方式识别了旧会话：请点「刷新页面」重试，或改用验证码登录后保存新账号"
        }
    }

    /**
     * 把保存的 Cookie 写回 WebView。
     * v374：removeAllCookies 是高危操作——会连「刚登录成功的新会话」一起清掉。
     * v375：进一步只写「当前平台」的域——快照历史上可能是混平台抓的（旧 captureCookies
     * 全量抓三家），写回时必须过滤掉别的平台的条目，否则会把其它平台正在用的会话顶掉。
     * force=true（明确切换账号 / 清空登录）时先 expirePlatformCookies 只失效本平台，
     * 绝不再碰 removeAllCookies；其余调用只把快照条目补写进去，绝不动现有 Cookie。
     * v395：force 写回后做「读回验证」——快照里有登录 Cookie 但一个域都读不回来，
     * 说明 setCookie 实际没生效（个别 ROM 上 setCookie/flush 有丢写情况），
     * 整体重写一次；结果记入 switchCookieWriteVerified，供 decidePostLoadState
     * 区分「没写进去」（可重试）和「账号真过期」（标 stale）。
     * v396：读回验证升级为「值级校验」——v395 只数「有登录 Cookie 的 url 个数」，
     * 同名旧值还残留时（expire 矩阵不彻底）个数照样达标，验证假通过，切完仍被
     * login?force=true 弹回。现在逐个比对关键登录 Cookie（MT token/oops、
     * ELE unb/cookie2/_tb_token_、JD pt_key/pt_pin）的值与快照一致；
     * 不一致自动重写一次；重写后仍不一致 → switchCookieWriteVerified=false，
     * 日志与 statusText 提示「写入未确认，请重试」（绝不标 stale——值不同 ≠ 账号过期）。
     */
    private fun applyCookies(
        cookies: Map<String, String>,
        force: Boolean = false,
        onDone: () -> Unit,
    ) {
        val cm = CookieManager.getInstance()
        val scoped = cookies.filterKeys { urlAllowedInSnapshot(it) }
        val snapshotHadLogin = scoped.values.any { hasLoginCookie(it) }
        // v396：值级校验的期望值——「登录 Cookie 名 → (值, 所在 url)」，
        // 从快照里挑关键名单内的 cookie（同名取第一个出现的域）
        val valueCheckNames = VALUE_CHECK_COOKIE_NAMES_BY_PLATFORM[order.storePlatform] ?: emptySet()
        data class Expected(val name: String, val value: String, val url: String)
        val expected = linkedMapOf<String, Expected>()
        if (snapshotHadLogin && valueCheckNames.isNotEmpty()) {
            scoped.forEach { (url, header) ->
                header.split(';').forEach { raw ->
                    val pair = raw.trim()
                    if (!pair.contains('=')) return@forEach
                    val name = pair.substringBefore('=').trim().lowercase()
                    val value = pair.substringAfter('=', "").trim()
                    if (name.isEmpty() || value.isEmpty()) return@forEach
                    if (name in valueCheckNames && !expected.containsKey(name)) {
                        expected[name] = Expected(name, value, url)
                    }
                }
            }
        }

        /**
         * v396：值级读回校验。expected 为空（快照没有关键 Cookie）时退回
         * v395 的「任一采集域读到登录 Cookie」个数级验证。
         */
        fun verifyWritten(): Boolean {
            if (!snapshotHadLogin) return true
            if (expected.isEmpty()) {
                return scoped.keys.any { u -> hasLoginCookie(cm.getCookie(u) ?: "") }
            }
            expected.values.forEach { exp ->
                val liveHeader = cm.getCookie(exp.url) ?: return false
                val liveValues = mutableListOf<String>()
                liveHeader.split(';').forEach { raw ->
                    val name = raw.substringBefore('=').trim().lowercase()
                    if (name == exp.name) liveValues.add(raw.substringAfter('=', "").trim())
                }
                if (liveValues.none { it == exp.value }) {
                    Log.d("XCAccount",
                        "value verify mismatch: ${exp.name} on ${exp.url.take(40)} " +
                            "expected(${exp.value.length}ch) got(${liveValues.firstOrNull()?.length ?: -1}ch)")
                    return false
                }
            }
            return true
        }

        /** 根据 host 推断所属根域（用于兼容老快照提升核心登录 Cookie 到 .meituan.com / .ele.me / .taobao.com / .jd.com） */
        fun rootUrlAndDomainFor(host: String): Pair<String, String>? = when {
            host.endsWith("meituan.com") -> "https://meituan.com/" to ".meituan.com"
            host.endsWith("ele.me") -> "https://ele.me/" to ".ele.me"
            host.endsWith("taobao.com") -> "https://taobao.com/" to ".taobao.com"
            host.endsWith("tmall.com") -> "https://tmall.com/" to ".tmall.com"
            host.endsWith("jd.com") -> "https://jd.com/" to ".jd.com"
            else -> null
        }

        fun doWrite() {
            // 按域层级从根到叶排序（host 越短越靠前：jd.com → m.jd.com → trade.m.jd.com），
            // 优先在根域写 Domain=.xxx，子域不再重复写同值 host-only Cookie，
            // 既覆盖全部 API 子域（api.m.jd.com / h5api.m.ele.me / wx.waimai.meituan.com），又零重复冲突！
            val sortedEntries = scoped.entries.sortedBy { (u, _) ->
                val h = Uri.parse(u).host?.lowercase() ?: ""
                h.count { it == '.' } * 100 + h.length
            }
            // 记录已通过父域 Domain= 写入的 (domainSuffixWithoutDot, cookieNameLower, value)
            val writtenShared = mutableSetOf<Triple<String, String, String>>()

            sortedEntries.forEach { (url, cookie) ->
                val host = Uri.parse(url).host?.lowercase() ?: return@forEach
                val sharedDomain = SHARED_DOMAIN_BY_HOST[host]
                cookie.split(';').forEach { raw ->
                    val pair = raw.trim()
                    if (pair.isEmpty() || !pair.contains('=')) return@forEach
                    val nameLower = pair.substringBefore('=').trim().lowercase()
                    val value = pair.substringAfter('=', "").trim()
                    if (nameLower.isEmpty()) return@forEach

                    // 如果父域已经通过 Domain=.xxx 写入了同名的同值 Cookie，叶子域不再重复种 host-only 副本
                    val alreadyCoveredByParent = writtenShared.any { (parentDom, n, v) ->
                        n == nameLower && v == value && hostMatchesDomain(host, parentDom)
                    }
                    if (alreadyCoveredByParent) return@forEach

                    if (sharedDomain != null) {
                        cm.setCookie(url, "$pair; Path=/; Domain=$sharedDomain")
                        writtenShared.add(Triple(sharedDomain.removePrefix("."), nameLower, value))
                    } else {
                        // 老快照未采集根域时，核心登录 Cookie 自动提升到根域 Domain 写回，
                        // 确保 API 子域也能拿到登录态
                        val promoted = if (nameLower in PROMOTE_TO_ROOT_COOKIE_NAMES) {
                            rootUrlAndDomainFor(host)
                        } else null
                        if (promoted != null) {
                            cm.setCookie(promoted.first, "$pair; Path=/; Domain=${promoted.second}")
                            writtenShared.add(Triple(promoted.second.removePrefix("."), nameLower, value))
                        } else {
                            cm.setCookie(url, "$pair; Path=/")
                        }
                    }
                }
            }
            cm.flush()
        }

        if (force) {
            expirePlatformCookies {
                runOnUiThread {
                    doWrite()
                    // 写完等 CookieManager 生效再读回验证；失败重写一次后出最终结论
                    webView.postDelayed({
                        if (verifyWritten()) {
                            switchCookieWriteVerified = true
                            Log.d("XCAccount", "cookie write-back verified: ${scoped.size} urls, ${expected.size} key cookies value-checked")
                            onDone()
                        } else {
                            Log.d("XCAccount", "cookie write-back verify FAILED, retry once")
                            doWrite()
                            webView.postDelayed({
                                switchCookieWriteVerified = verifyWritten()
                                Log.d("XCAccount", "cookie write-back retry ok=$switchCookieWriteVerified")
                                if (!switchCookieWriteVerified && expected.isNotEmpty()) {
                                    // 值级校验仍不一致：大概率同名旧值/丢写残留，提示重试；
                                    // 绝不标 stale——写回没确认 ≠ 账号过期
                                    statusText.text =
                                        "已切换到账号，但登录 Cookie 写入未确认（本机 Cookie 存储残留干扰）。" +
                                            "请再点一次该账号切换；若反复出现，请先「清空登录」后重新登录并保存"
                                }
                                onDone()
                            }, 600)
                        }
                    }, 600)
                }
            }
        } else {
            runOnUiThread {
                doWrite()
                webView.postDelayed(onDone, 600)
            }
        }
    }

    /**
     * WebView 里当前平台是否还残留 Cookie。
     * 用来区分「全新安装/彻底清空」和「会话过期但旧值还在」——后者绝不能回填旧快照，
     * 否则会把用户刚重新登录的新会话冲掉。
     * v375：只看当前平台的域——其它平台的 Cookie 与本平台要不要回填快照无关，
     * 混着看会导致「饿了么明明没登录，因为美团有 Cookie 就不回填饿了么快照」。
     */
    private fun hasAnyWebCookie(): Boolean {
        val cm = CookieManager.getInstance()
        val urls = cookieUrls() + listOfNotNull(
            loginCheckUrl(),
            webView.url?.takeIf { urlBelongsToPlatform(it, order.storePlatform) },
        )
        return urls.any { u -> u.isNotBlank() && !cm.getCookie(u).isNullOrBlank() }
    }

    private fun hasLoginCookie(header: String): Boolean =
        hasLoginCookie(order.storePlatform, header)

    /**
     * v395：登录 Cookie 是否在本平台任一采集域（含授权兄弟域）上可见。
     * 只看订单列表域会漏掉「登录态主要在授权域上」的平台（饿了么的 unb/cookie2
     * 在淘宝授权域），把还活着的会话误判成已过期。
     */
    private fun loginCookieVisibleAnywhere(): Boolean {
        val cm = CookieManager.getInstance()
        return captureUrls().any { u -> hasLoginCookie(cm.getCookie(u) ?: "") }
    }

    /**
     * 判断 Cookie 里是否有「有效形态」的登录态（v375：按平台）。
     * 美团：只看名字会被过期 Cookie 骗过——服务端把会话判无效后，token/oops/userId
     * 这些名字往往还留在本地，导致「已被弹回登录页，App 却认为已登录」。
     * 要求 token/oops 的值非空且长度合理（真实 token 是长串）；
     * userId 是短数字、经常在 token 失效后仍残留，单独出现不再视为已登录。
     * 饿了么（v393 扩充）：unb/cookie2/sg/_tb_token_/csg/lgc/cookie1/sgcookie/tracknick
     * 任一非空，或「名字含 token 且值长度 ≥ 12」（阿里系 H5 各种 *_token 变体）。
     * 京东（v393 扩充）：pt_key/pt_pin/pt_creds/wsSecret/ept/puuid 任一非空。
     */
    private fun hasLoginCookie(platform: Int, header: String): Boolean {
        if (header.isBlank()) return false
        header.split(';').forEach { part ->
            val name = part.substringBefore('=').trim().lowercase()
            if (name.isEmpty()) return@forEach
            val value = part.substringAfter('=', "").trim()
            when (platform) {
                PlatformAdapters.ELE ->
                    if ((name in ELE_LOGIN_COOKIE_NAMES && value.isNotEmpty()) ||
                        (name.contains("token") && value.length >= 12)
                    ) return true
                PlatformAdapters.JD ->
                    if (name in JD_LOGIN_COOKIE_NAMES && value.isNotEmpty()) return true
                else ->
                    if ((name == "token" || name == "oops" || name == "mt_c_token" || name == "waimai_token") &&
                        value.length >= 16
                    ) return true
            }
        }
        return false
    }

    /** 登录页/验证码页探测：被这些 URL 弹回，说明当前会话已被服务端判定失效。 */
    private fun isLoginPageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = url.lowercase()
        return u.contains("passport.meituan.com") ||
            u.contains("account.meituan.com") ||
            // 饿了么 H5 登录走淘宝授权域
            u.contains("login.m.taobao.com") ||
            // 京东 H5 登录页
            u.contains("plogin.m.jd.com") ||
            u.contains("/login") ||
            u.contains("captcha")
    }

    /**
     * 导航到登录页时的统一处理：置 sessionDirty 并把「快照已过期」持久化到
     * WebAccountStore。持久化是关键——用户跳去短信 App 看验证码时进程常被杀，
     * 回来 Activity 重建，onCreate 只有靠这个标记才知道「不能再回填旧快照」。
     * @return true 表示当前是登录页；调用方应跳过「登录成功」的判定与落库。
     */
    private fun handleVisitedUrl(url: String?): Boolean {
        if (!isLoginPageUrl(url)) return false
        // v395：切换账号的校验窗口内不立即标 stale。饿了么登录链路本来就要路过
        // login.m.taobao.com 授权中转，瞬时路过 ≠ 被弹回；此刻 markStale 会把刚保存的
        // 好快照提前拉黑。最终结论交给 decidePostLoadState（含 Cookie 校验 + 写回验证）。
        if (pendingSwitchVerify != null) return false
        // 命中登录页 URL 说明确实被弹回了：记一笔「快照已过期」。
        // 但不再据此拦截后续的登录成功检测——美团登录常在本页弹层/XHR 完成，
        // 真正是否登录成功只由「能不能读到有效 token」决定。
        val account = activeAccount
        if (account != null) {
            if (!sessionDirty) {
                sessionDirty = true
                statusText.text = "检测到 ${account.name} 的登录已过期，请直接重新登录；登录成功后会自动更新账号快照"
            }
            // stale 标记按平台存：饿了么过期不应影响美团的快照状态
            if (WebAccountStore.staleAccountId(this, order.storePlatform) != account.id) {
                WebAccountStore.markStale(this, order.storePlatform, account.id)
            }
        }
        return false
    }

    /** 重新加载当前订单详情 URL，清掉 SPA 里残留的订单列表 DOM。 */
    private suspend fun reloadDetailPage(): Boolean {
        val url = webView.url ?: return false
        val deferred = CompletableDeferred<Boolean>()
        pageLoadedDeferred = deferred
        webView.post { webView.loadUrl(url) }
        return try {
            withTimeout(15_000) { deferred.await() }
        } catch (_: Exception) {
            false
        } finally {
            pageLoadedDeferred = null
        }
    }

    private fun captureAndSubmit() {
        // 清空登录进行中禁止抓取：页面正在逐域跳转清存储，此刻抓到的必然是半截页面
        if (capturing || clearingSession) return
        capturing = true
        captureButton.isEnabled = false
        statusText.text = "读取页面..."
        lifecycleScope.launch {
            try {
                val currentUrl = webView.url ?: ""
                // 详情页 URL 判定按平台（美团 mtOrderViewId / 饿了么 order_id / 京东 orderId）
                val isDetail = PlatformAdapters.detailUrlHints(order.storePlatform)
                    .any { currentUrl.contains(it, true) }
                if (!isDetail) {
                    statusText.text = "请先点开订单详情页（显示订单已完成/配送信息），再点抓取"
                    return@launch
                }
                // 重新加载一次详情页，清掉订单列表的 DOM，避免 #wm-container 把列表也算进截图。
                // v401：京东跳过重载——reload 会把页面打回折叠初始态，且刚加载完 DOM 可能
                // 还没 hydrate，展开点击必然落空；用户是手动点进详情页的，当前 DOM 是热的，
                // 直接在上面展开
                if (order.storePlatform == PlatformAdapters.JD) {
                    statusText.text = "展开订单详情（京东不重载）..."
                } else {
                    statusText.text = "重新加载订单详情页..."
                    if (reloadDetailPage()) delay(1200)
                }
                // 官方 getInfo 的第一步：展开订单信息（美团 .order-info-item-spread /
                // 饿了么 expandedInfo），否则订单号、下单时间可能还没渲染出来。
                // v401：返回京东是否真的展开（美团/饿了么恒 true，语义不变）
                val jdPrepared = preparePageForCapture()
                // prepare 阶段的诊断（jd-expand-try）会被下面 preferNative 的 captureLog=""
                // 清掉，先存下来最后拼回——排障时能看出京东到底点没点动
                val prepareDiag = if (order.storePlatform == PlatformAdapters.JD) {
                    statusText.text = if (jdPrepared) "订单详情已展开，读取页面..."
                    else "京东详情展开未确认，继续读取页面..."
                    captureLog.trim()
                } else ""
                // 官方京东 getInfo 是 500ms 轮询 getAuthValue 直到 shop_name/status 齐；
                // 我们轮询读页面 textAll（textContent 口径），订单号+下单时间齐了就收
                val page = readPageWithJdPolling()
                // 美团走 poiNameInner（buildPlatformInfo 里已有正则解析），不需要这一步；
                // 少一次 JS 调用 = 少一点美团路径变化风险
                val meta = if (order.storePlatform == PlatformAdapters.MT) {
                    ""
                } else {
                    readPlatformStoreInfo()
                }
                val htmlWithMeta = if (meta.isNotBlank()) {
                    page.html + "\n{\"platformMeta\":" + meta + "}"
                } else {
                    page.html
                }
                val pageForCapture = page.copy(html = htmlWithMeta)
                statusText.text = "生成订单截图..."
                // 饿了么/京东：详情页是 miniapp/虚拟列表形态，html2canvas 对可滚动
                // 元素只渲染 clientHeight 的可见区，出图必然只有一屏；原生逐屏滚动
                // 抓取不依赖 DOM 克隆，所以这两平台优先走原生长截图，失败再回退
                // 官方 takeshot/html2canvas 流程。美团保持「官方优先、按需补截」不变。
                val preferNative = order.storePlatform == PlatformAdapters.ELE ||
                    order.storePlatform == PlatformAdapters.JD
                var nativeFirstShot: ByteArray? = null
                var nativeFirstDiag = ""
                if (preferNative) {
                    statusText.text = "原生长截图（${PlatformAdapters.name(order.storePlatform)}）..."
                    captureMethod = ""
                    captureLog = ""
                    // 展开阶段的诊断（jd-expand-try=...）不能被这次清空丢掉
                    if (prepareDiag.isNotBlank()) captureLog = prepareDiag + "; "
                    nativeFirstShot = captureNativeTail(page)
                    if (nativeFirstShot != null && hasFinalScreenshotContent(nativeFirstShot)) {
                        captureMethod = "原生长截图"
                    } else {
                        // 原生没成：留住这次尝试的诊断（官方流程会清空 captureLog），
                        // 排障时能看出原生为什么失败
                        nativeFirstShot = null
                        nativeFirstDiag = captureLog.trim()
                        statusText.text = "原生截图无效，改用 html2canvas..."
                    }
                }
                val official = if (nativeFirstShot != null) null else captureOfficialLongScreenshot()
                if (nativeFirstDiag.isNotBlank()) {
                    captureLog = nativeFirstDiag + (if (captureLog.isBlank()) "" else "; ") + captureLog
                }
                // 官方 takeshot 只渲染首屏，下面几千像素全是空白，OCR 拿不到订单号/下单时间。
                // 原生逐屏抓取能滚到页面真正底部，所以官方产物先用，但还必须再补截下面几屏。
                var screenshotBytes: ByteArray
                var screenshotMime = "image/png"
                var screenshotExt = "png"
                if (nativeFirstShot != null) {
                    // 饿了么/京东原生优先命中：直接用原生产物（JPEG）
                    screenshotBytes = nativeFirstShot
                    screenshotMime = "image/jpeg"
                    screenshotExt = "jpg"
                } else if (official != null && official.isNotEmpty()) {
                    val shot = flattenOnBackground(official) ?: official
                    // 只看图片内容本身：下半部或底部 20% 没内容，说明官方只渲染了首屏。
                    // 不再用页面报告的 scrollHeight 判断（虚拟列表会虚高/虚低，不可信）——
                    // 该墨迹口径对美团继续生效；饿了么/京东一屏高的图墨迹完全正常但
                    // 内容缺了半截，所以在墨迹之外追加「按页面期望高度」的完整性校验。
                    val needsMore = shotInkBelowHalf(shot) < 0.005 ||
                        shotBottomBandBlank(shot) ||
                        (preferNative && shotHeightIncomplete(shot, page))
                    val nativeShot = if (needsMore) {
                        statusText.text = "补齐订单页下半部分..."
                        captureNativeTail(page)
                    } else {
                        null
                    }
                    if (nativeShot != null) {
                        captureMethod = "$captureMethod+原生拼接"
                        screenshotBytes = joinScreenshots(shot, nativeShot) ?: shot
                        // 拼接结果统一输出 JPEG
                        screenshotMime = "image/jpeg"
                        screenshotExt = "jpg"
                    } else {
                        screenshotBytes = shot
                    }
                } else {
                    captureMethod = "原生长截图"
                    statusText.text = "html2canvas 截图无效，改用原生长截图..."
                    screenshotBytes = captureNativeTail(page) ?: run {
                        statusText.text = "订单截图生成失败（空白），请返回订单详情页重试"
                        return@launch
                    }
                    screenshotMime = "image/jpeg"
                    screenshotExt = "jpg"
                }
                screenshotBytes = cropToContent(screenshotBytes) ?: screenshotBytes
                if (!hasFinalScreenshotContent(screenshotBytes)) {
                    statusText.text = "订单截图生成失败（空白），请返回订单详情页重试"
                    return@launch
                }
                statusText.text = "订单截图完成（$captureMethod，${screenshotBytes.size / 1024} KB）"
                showConfirmDialog(
                    OrderPageCapture(
                        pageForCapture.url, pageForCapture.title, pageForCapture.html,
                        pageForCapture.text, pageForCapture.textAll, screenshotBytes,
                        screenshotMime = screenshotMime,
                        screenshotExt = screenshotExt,
                        loginKvs = buildList {
                            // 美团走 JS_READ_PAGE 直接读到的 cookie；
                            // 饿了么/京东的登录 cookie 名不同，由 preparePageJs 收集后补进来
                            val session = preparedSession
                            val userId = page.userId.ifBlank { session["userId"] ?: "" }
                            val token = page.token.ifBlank { session["token"] ?: "" }
                            val uuid = page.uuid.ifBlank { session["uuid"] ?: "" }
                            val cssVersion =
                                page.cssVersion.ifBlank { session["cssVersion"] ?: "" }
                            val cookie = page.cookie.ifBlank { session["cookie"] ?: "" }
                            if (userId.isNotBlank()) add("userId" to userId)
                            if (cssVersion.isNotBlank()) add("cssVersion" to cssVersion)
                            if (token.isNotBlank()) add("token" to token)
                            if (uuid.isNotBlank()) add("uuid" to uuid)
                            add("version" to "1.8")
                            if (cookie.isNotBlank()) add("cookie" to cookie)
                        }
                    )
                )
            } catch (e: Exception) {
                statusText.text = "抓取失败：${e.message}"
            } finally {
                capturing = false
                captureButton.isEnabled = true
            }
        }
    }

    private data class PageInfo(
        val url: String,
        val title: String,
        val html: String,
        val text: String,
        /** 官方 getAuthValue 口径（querySelector('div').textContent）的取字段文本。 */
        val textAll: String,
        val scrollHeight: Int,
        val scrollViewport: Int,
        val scrollTop: Int,
        val cssWidth: Int,
        val cookie: String,
        val userId: String,
        val token: String,
        val uuid: String,
        val cssVersion: String,
        /** 饿了么/京东的店名/地址/店铺 id（美团走 poiNameInner，这里为空）。 */
        val platformStoreName: String = "",
        val platformStoreAddress: String = "",
        val platformShopId: String = "",
    )

    /** preparePageJs 收集到的平台会话字段（饿了么/京东的 cookie 名与美团不同）。 */
    @Volatile private var preparedSession: Map<String, String> = emptyMap()

    /** 最近一次准备脚本的实际点按结果（jd-expand 诊断日志用）。 */
    @Volatile private var lastPrepareClicked: Int = 0
    @Volatile private var lastPrepareClickedTexts: String = ""

    /**
     * 抓取前执行平台准备脚本：展开订单信息（官方 getInfo 的行为）。
     * v399：京东也总是执行展开——下单时间在折叠区里，不展开 date 永远取不到、
     * Suo 必然跳过（v398 实测自动审核未触发的直接原因）。
     * forceJdTextExpand 参数保留但不再是京东展开的唯一入口。
     * 脚本内置「收起」守卫：页面已展开时所有点按自动跳过，重复调用无副作用。
     *
     * v401 返回值：京东=页面是否已出现「收起」（展开确认）；美团/饿了么恒 true，
     * 不改变原有语义（它们的展开是幂等点按，官方路径已跑通）。
     */
    private suspend fun preparePageForCapture(forceJdTextExpand: Boolean = false): Boolean {
        try {
            webView.evaluateJavascript(
                "window.__xcScrollSelectors=" +
                    PlatformAdapters.scrollContainerSelectors(order.storePlatform)
                        .joinToString(prefix = "[", postfix = "]") { "'$it'" } + ";",
                null
            )
            webView.evaluateJavascript(JS_SCROLL_HELPERS, null)
            delay(200)
            val expanders = PlatformAdapters.expanderSelectors(order.storePlatform)
            // 京东同样走展开（expanderSelectors(JD) 首位是稳定埋点选择器，
            // 脚本内「收起」守卫防重复点按）；美团/饿了么不变。
            val effectiveExpanders = expanders
            val js = PlatformAdapters.preparePageJs(
                order.storePlatform,
                effectiveExpanders,
            )
            val deferred = CompletableDeferred<String?>()
            webView.post {
                webView.evaluateJavascript(js) { r -> deferred.complete(r) }
            }
            val res = withTimeoutOrNull(4_000) { deferred.await() }
            if (res != null) {
                // evaluateJavascript 返回的是 JSON 编码过的字符串，先解一层
                val raw = try {
                    if (res.trim().startsWith("\"")) {
                        org.json.JSONTokener(res.trim()).nextValue() as? String ?: ""
                    } else {
                        res.trim()
                    }
                } catch (_: Exception) {
                    ""
                }
                if (raw.isNotBlank()) {
                    try {
                        val o = org.json.JSONObject(raw)
                        preparedSession = buildMap {
                            listOf("userId", "token", "uuid", "cssVersion").forEach { k ->
                                val v = o.optString(k, "")
                                if (v.isNotBlank()) put(k, v)
                            }
                            val cookie = o.optString("cookie", "")
                            if (cookie.isNotBlank()) put("cookie", cookie)
                        }
                        lastPrepareClicked = o.optInt("clicked", 0)
                        lastPrepareClickedTexts = o.optJSONArray("clickedTexts")?.let { arr ->
                            (0 until arr.length()).joinToString("/") { arr.optString(it) }
                        } ?: ""
                        // cookieNames 只含名字不含值：京东 pt_pin 挂在哪个域、订单页
                        // 能读到哪些 cookie，靠它能自证（LOGIN skipped 不再盲猜）
                        val cookieNames = o.optJSONArray("cookieNames")?.let { arr ->
                            (0 until arr.length()).joinToString(",") { arr.optString(it) }
                        } ?: ""
                        LogBuffer.log(
                            "🧾 ${PlatformAdapters.name(order.storePlatform)} 准备页面: " +
                                "clicked=$lastPrepareClicked " +
                                "session=${preparedSession.keys.joinToString(",")}" +
                                (if (cookieNames.isNotBlank()) " cookies=$cookieNames" else "")
                        )
                        if (order.storePlatform == PlatformAdapters.JD) {
                            LogBuffer.log(
                                "🧾 京东 准备页面: clickedTexts=$lastPrepareClickedTexts " +
                                    "textLen=${o.optInt("textLen", 0)}"
                            )
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            // 点了文案展开要等页面重绘；京东 Taro 折叠区展开有动画，v398 的 1000ms
            // 偏紧，放宽到 1200ms 再重读；美团/饿了么不变
            delay(if (order.storePlatform == PlatformAdapters.JD) 1200 else 600)
            // 美团/饿了么：恒 true，零行为变化；京东：验证展开，没展开就升级手段重试
            if (order.storePlatform != PlatformAdapters.JD) return true
            return ensureJdExpanded()
        } catch (_: Exception) {
            // 美团/饿了么异常路径也保持「true」：与 v400 及更早版本的无返回值行为一致
            return order.storePlatform != PlatformAdapters.JD
        }
    }

    private data class JdExpandProbe(
        val hasFoldBtn: Boolean = false,
        val btnText: String = "",
        val hasExpandedFields: Boolean = false,
        val textLen: Int = 0,
    )

    /** 探测京东订单详情是否仍存在折叠按钮，以及是否已渲染出展开后的字段（下单时间/支付方式/收起）。 */
    private suspend fun probeJdExpandState(): JdExpandProbe = try {
        val raw = evalJsReturn(
            """
            (function(){
              try{
                function findFold(){
                  var byId = document.querySelector('[data-exp-id="MOdCenter_OrderDetail_foldBtnExpo"],[data-exp-id*="foldBtn"]');
                  if (byId) {
                    var br = byId.getBoundingClientRect();
                    var bt = (byId.textContent || '').replace(/\s+/g, '').trim();
                    if (br.width > 0 && br.height > 0 && bt.indexOf('收起') < 0) return byId;
                  }
                  var list = document.querySelectorAll('taro-view-core,taro-text-core,taro-button-core,span,div,p,a,button');
                  var best = null, bestLen = 999;
                  for (var i = 0; i < list.length; i++){
                    var el = list[i];
                    if (el.childElementCount > 4) continue;
                    var r = el.getBoundingClientRect();
                    if (r.width <= 0 || r.height <= 0 || r.height > 100) continue;
                    var t = (el.textContent || '').replace(/\s+/g, '').trim();
                    if (!t || t.length > 28 || t.indexOf('收起') >= 0) continue;
                    var hit = (t.indexOf('配送骑手') >= 0 && t.indexOf('支付方式') >= 0) ||
                      t.indexOf('展开详细信息') >= 0 ||
                      t.indexOf('展开更多') >= 0 ||
                      t.indexOf('展开订单') >= 0 ||
                      t.indexOf('查看全部订单') >= 0 ||
                      t.indexOf('查看更多信息') >= 0 ||
                      t === '展开' || t === '展开全部';
                    if (hit && t.length < bestLen) {
                      best = el; bestLen = t.length;
                    }
                  }
                  return best;
                }
                var btn = findFold();
                var btnText = btn ? (btn.textContent || '').replace(/\s+/g, '').trim() : '';
                var txt = (document.body ? (document.body.innerText || '') : '');
                // 去掉按钮文案后再看正文里是否已露出「支付方式 / 配送方式 / 配送骑手 / 下单时间 / 收起详细信息」
                var cleaned = btnText ? txt.split(btnText).join('') : txt;
                var hasFields = cleaned.indexOf('收起详细信息') >= 0 ||
                  cleaned.indexOf('收起更多') >= 0 ||
                  (cleaned.indexOf('支付方式') >= 0 && (cleaned.indexOf('下单时间') >= 0 || cleaned.indexOf('配送') >= 0));
                return JSON.stringify({
                  hasBtn: !!btn,
                  btnText: btnText.substring(0, 24),
                  hasFields: hasFields,
                  textLen: txt.length
                });
              }catch(e){ return '{}'; }
            })()
            """.trimIndent()
        ) ?: ""
        val unquoted = if (raw.trim().startsWith("\"")) {
            org.json.JSONTokener(raw.trim()).nextValue() as? String ?: ""
        } else raw.trim()
        val o = JSONObject(unquoted)
        JdExpandProbe(
            hasFoldBtn = o.optBoolean("hasBtn", false),
            btnText = o.optString("btnText", ""),
            hasExpandedFields = o.optBoolean("hasFields", false),
            textLen = o.optInt("textLen", 0),
        )
    } catch (_: Exception) {
        JdExpandProbe()
    }

    /** 通用 JS 求值：返回未二次解码的原始字符串（布尔/数字字面量带引号，由调用方解）。 */
    private suspend fun evalJsReturn(js: String): String? {
        val deferred = CompletableDeferred<String?>()
        webView.post { webView.evaluateJavascript(js) { r -> deferred.complete(r) } }
        return withTimeoutOrNull(3_000) { deferred.await() }
    }

    /**
     * 京东外卖/秒送「配送骑手/支付方式等 / 展开详细信息」按钮自动展开：
     * 1. 若初始视口 DOM 中找不到按钮，通过真实滚动容器（scrollPageTo）分段下滚扫描；
     * 2. 找到按钮后，先 scrollIntoView(center) 滚进视口正中并等待重排，再换算设备坐标；
     * 3. 优先派发真实触摸 nativeTapAt(cx, cy)（Taro 必响应），若未生效再补 JS xcTap + 父容器原生点按；
     * 4. 以「折叠按钮消失 / 露出支付方式+下单时间 / 文本长度明显增长」判定展开成功，不再误判「收起」；
     * 5. 展开完成后自动滚回页面顶部，保证后续长截图从顶部完整开始。
     */
    private suspend fun ensureJdExpanded(): Boolean {
        val rounds = mutableListOf<String>()
        var state = probeJdExpandState()
        if (!state.hasFoldBtn && state.hasExpandedFields) {
            captureLog = captureLog.trim() +
                (if (captureLog.isBlank()) "" else "; ") + "jd-expand-try: already-expanded"
            return true
        }
        val initialTextLen = state.textLen

        // 若首屏未找到折叠按钮（虚拟列表在下方），沿真实滚动容器向下分段扫描
        if (!state.hasFoldBtn) {
            val vh = evalJsReturn("window.innerHeight||700")?.trim()?.trim('"')
                ?.toDoubleOrNull()?.let { Math.round(it).toInt() }?.coerceAtLeast(300) ?: 700
            for (step in 1..3) {
                scrollPageTo(step * (vh * 0.7f).toInt())
                delay(450)
                state = probeJdExpandState()
                if (state.hasFoldBtn || state.hasExpandedFields) break
            }
            if (!state.hasFoldBtn && state.hasExpandedFields) {
                scrollPageTo(0)
                delay(300)
                captureLog = captureLog.trim() +
                    (if (captureLog.isBlank()) "" else "; ") + "jd-expand-try: expanded-after-scroll"
                return true
            }
        }

        var expanded = false
        for (round in 1..3) {
            val beforeLen = state.textLen
            val beforeBtn = state.btnText
            // 先把目标按钮滚进视口正中，再获取屏幕内设备像素坐标
            evalJsReturn(jdScrollFoldBtnIntoViewJs())
            delay(380)
            val raw = evalJsReturn(jdFoldBtnCenterJs()) ?: ""
            val unquoted = if (raw.trim().startsWith("\"")) {
                try { org.json.JSONTokener(raw.trim()).nextValue() as? String ?: "" } catch (_: Exception) { raw.trim().removeSurrounding("\"") }
            } else raw.trim().removeSurrounding("\"")

            var tapMode = "none"
            var center = ""
            if (unquoted.contains(',')) {
                val parts = unquoted.split(",")
                val cx = parts.getOrNull(0)?.toFloatOrNull() ?: 0f
                val cy = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
                val h = if (::webView.isInitialized) webView.height else 0
                // 若坐标仍在视口之外，用 scrollPageTo 微调后再重新取一次坐标
                var finalCx = cx
                var finalCy = cy
                if (h > 40 && (cy < 20f || cy > h - 20f)) {
                    val curTop = currentScrollTop()
                    val deltaCss = ((cy - h / 2f) * (evalJsReturn("window.innerHeight||700")?.trim()?.toFloatOrNull() ?: 700f) / h).toInt()
                    scrollPageTo((curTop + deltaCss).coerceAtLeast(0))
                    delay(350)
                    val raw2 = evalJsReturn(jdFoldBtnCenterJs()) ?: ""
                    val u2 = raw2.trim().removeSurrounding("\"")
                    if (u2.contains(',')) {
                        val p2 = u2.split(",")
                        finalCx = p2.getOrNull(0)?.toFloatOrNull() ?: cx
                        finalCy = p2.getOrNull(1)?.toFloatOrNull() ?: cy
                    }
                }
                center = "${finalCx.toInt()},${finalCy.toInt()}"
                when (round) {
                    1 -> {
                        nativeTapAt(finalCx, finalCy)
                        tapMode = "native"
                    }
                    2 -> {
                        // 第 2 轮补发 JS React/Touch 点击 + 父容器点击
                        val js = PlatformAdapters.preparePageJs(
                            order.storePlatform,
                            PlatformAdapters.expanderSelectors(order.storePlatform),
                        )
                        evalJsReturn(js)
                        tapMode = "js"
                    }
                    else -> {
                        // 第 3 轮略微偏上/偏下再原生点击一次（避开按钮边缘或图标遮挡）
                        nativeTapAt(finalCx, (finalCy - 4f).coerceAtLeast(10f))
                        tapMode = "native2"
                    }
                }
            } else {
                // 没拿到坐标就用 JS 兜底点击
                val js = PlatformAdapters.preparePageJs(
                    order.storePlatform,
                    PlatformAdapters.expanderSelectors(order.storePlatform),
                )
                evalJsReturn(js)
                tapMode = "js-fallback"
            }

            delay(1000)
            state = probeJdExpandState()
            expanded = !state.hasFoldBtn ||
                state.hasExpandedFields ||
                (state.textLen - beforeLen >= 25) ||
                (state.textLen - initialTextLen >= 35)
            rounds.add(
                "r$round($tapMode btn='$beforeBtn' xy=$center -> hasBtn=${state.hasFoldBtn} fields=${state.hasExpandedFields} len=${beforeLen}->${state.textLen})"
            )
            if (expanded) break
        }

        // 展开完成后回到顶部，确保后续长截图从第 0 像素开始
        scrollPageTo(0)
        delay(300)

        val line = "jd-expand-try: " + rounds.joinToString("; ")
        captureLog = captureLog.trim() + (if (captureLog.isBlank()) "" else "; ") + line
        LogBuffer.log("🧾 京东 展开结果(${if (expanded) "成功" else "未确认"}): $line")
        return expanded
    }

    /** 将京东折叠按钮（配送骑手/支付方式等 / 展开详细信息 / foldBtn）滚入视口正中。 */
    private fun jdScrollFoldBtnIntoViewJs(): String = """
        (function(){
          try{
            var el = document.querySelector('[data-exp-id="MOdCenter_OrderDetail_foldBtnExpo"],[data-exp-id*="foldBtn"]');
            if (el) {
              var bt = (el.textContent || '').replace(/\s+/g, '').trim();
              if (bt.indexOf('收起') >= 0) el = null;
            }
            if (!el) {
              var list = document.querySelectorAll('taro-view-core,taro-text-core,taro-button-core,span,div,p,a,button');
              var best = null, bestLen = 999;
              for (var i = 0; i < list.length; i++){
                var n = list[i];
                if (n.childElementCount > 4) continue;
                var r = n.getBoundingClientRect();
                if (r.width <= 0 || r.height <= 0 || r.height > 100) continue;
                var t = (n.textContent || '').replace(/\s+/g, '').trim();
                if (!t || t.length > 28 || t.indexOf('收起') >= 0) continue;
                var hit = (t.indexOf('配送骑手') >= 0 && t.indexOf('支付方式') >= 0) ||
                  t.indexOf('展开详细信息') >= 0 ||
                  t.indexOf('展开更多') >= 0 ||
                  t.indexOf('展开订单') >= 0 ||
                  t.indexOf('查看全部订单') >= 0 ||
                  t.indexOf('查看更多信息') >= 0 ||
                  t === '展开' || t === '展开全部';
                if (hit && t.length < bestLen) { best = n; bestLen = t.length; }
              }
              el = best;
            }
            if (el) {
              try { el.scrollIntoView({block: 'center', behavior: 'instant'}); } catch(e1) {
                try { el.scrollIntoView(true); } catch(e2) {}
              }
              return 'scrolled';
            }
            return 'notfound';
          }catch(e){ return 'err'; }
        })()
    """.trimIndent()

    /**
     * 取京东折叠按钮（配送骑手/支付方式等 / 展开详细信息）中心点的 WebView 设备像素坐标 "x,y"。
     */
    private fun jdFoldBtnCenterJs(): String {
        val deviceW = if (::webView.isInitialized) webView.width else 0
        val deviceH = if (::webView.isInitialized) webView.height else 0
        return """
            (function(){
              try{
                window.__xcDeviceW=$deviceW; window.__xcDeviceH=$deviceH;
                var el = document.querySelector('[data-exp-id="MOdCenter_OrderDetail_foldBtnExpo"],[data-exp-id*="foldBtn"]');
                if (el) {
                  var bt = (el.textContent || '').replace(/\s+/g, '').trim();
                  if (bt.indexOf('收起') >= 0) el = null;
                }
                if (!el) {
                  var list = document.querySelectorAll('taro-view-core,taro-text-core,taro-button-core,span,div,p,a,button');
                  var best = null, bestLen = 999;
                  for (var i = 0; i < list.length; i++){
                    var n = list[i];
                    if (n.childElementCount > 4) continue;
                    var r0 = n.getBoundingClientRect();
                    if (r0.width <= 0 || r0.height <= 0 || r0.height > 100) continue;
                    var t = (n.textContent || '').replace(/\s+/g, '').trim();
                    if (!t || t.length > 28 || t.indexOf('收起') >= 0) continue;
                    var hit = (t.indexOf('配送骑手') >= 0 && t.indexOf('支付方式') >= 0) ||
                      t.indexOf('展开详细信息') >= 0 ||
                      t.indexOf('展开更多') >= 0 ||
                      t.indexOf('展开订单') >= 0 ||
                      t.indexOf('查看全部订单') >= 0 ||
                      t.indexOf('查看更多信息') >= 0 ||
                      t === '展开' || t === '展开全部';
                    if (hit && t.length < bestLen) { best = n; bestLen = t.length; }
                  }
                  el = best;
                }
                if (!el) return '';
                var r = el.getBoundingClientRect();
                if (r.width <= 0 || r.height <= 0) return '';
                var sx = window.innerWidth || 1, sy = window.innerHeight || 1;
                var rx = (window.__xcDeviceW || 0) / sx, ry = (window.__xcDeviceH || 0) / sy;
                if (rx <= 0 || ry <= 0) return '';
                return (r.left + r.width / 2) * rx + ',' + (r.top + r.height / 2) * ry;
              }catch(e){ return ''; }
            })()
        """.trimIndent()
    }

    /**
     * 在 WebView 上派发一次真实触摸点击（DOWN + UP），坐标是 WebView 设备像素。
     * Taro/React 这类框架的 tap 事件对 JS 合成 click 不一定响应，
     * 但原生 MotionEvent 走 Chrome 输入管线，等价于用户手指点击。
     */
    private suspend fun nativeTapAt(x: Float, y: Float): Boolean = withContext(Dispatchers.Main) {
        if (!::webView.isInitialized || webView.width <= 0 || webView.height <= 0) {
            return@withContext false
        }
        try {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
            webView.dispatchTouchEvent(down)
            down.recycle()
            // 60~80ms 按住再抬起，太短部分框架识别不出 tap
            delay(70)
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
            webView.dispatchTouchEvent(up)
            up.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 读取平台店铺信息（饿了么 data-nav-info / 京东 name___），返回 JSON 串。 */
    private suspend fun readPlatformStoreInfo(): String {
        return try {
            val js = PlatformAdapters.extractStoreInfoJs(order.storePlatform)
            val deferred = CompletableDeferred<String?>()
            webView.post {
                webView.evaluateJavascript(js) { r -> deferred.complete(r) }
            }
            val raw = withTimeoutOrNull(4_000) { deferred.await() } ?: return ""
            // evaluateJavascript 返回的是 JSON 编码过的字符串，需要再解一层
            val unescaped = if (raw.trim().startsWith("\"")) {
                org.json.JSONTokener(raw.trim()).nextValue() as? String ?: ""
            } else {
                raw.trim()
            }
            val (n, a, id) = PlatformAdapters.parseStoreInfo(unescaped)
            if (n.isBlank() && a.isBlank() && id.isBlank()) "" else
                org.json.JSONObject().apply {
                    put("platformStoreName", n)
                    put("platformStoreAddress", a)
                    put("platformShopId", id)
                }.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private suspend fun readPage(): PageInfo {
        val deferred = CompletableDeferred<PageInfo>()
        pageDeferred = deferred
        synchronized(htmlBuffer) { htmlBuffer.setLength(0) }
        pageInfoJson = ""
        webView.post { webView.evaluateJavascript(jsReadPage(order.storePlatform), null) }
        return withTimeout(20_000) { deferred.await() }
    }

    /** 官方 getAuthValue 的订单号判定（订单编号/订单号码/订单号 + 数字）。
     *  京东 textContent 里是「订单编号：\n3000000000000001」（全角冒号+换行），
     *  \s 不匹配冒号会导致永远判 false → 轮询永不命中；冒号做成可选。 */
    private fun textHasOrderId(t: String): Boolean =
        Regex("(订单编号|订单号码|订单号)\\s*[：:]?\\s*\\d").containsMatchIn(t.replace(Regex("(?<=\\d)\\s+(?=\\d)"), ""))

    /** 官方 getAuthValue 的下单时间判定（下单时间/订单时间 + 数字日期）。 */
    private fun textHasOrderTime(t: String): Boolean =
        Regex("(下单时间|订单时间)\\s*[0-9]{4}[-./]").containsMatchIn(t.replace("\n", ""))

    /**
     * 官方京东 getInfo（dec_step_two_jd_auth.js）的复刻：什么都不点，500ms 轮询
     * getAuthValue 直到字段齐；我们轮询读 textAll（textContent 官方口径），
     * 订单号 + 下单时间都出现就立刻返回，最多 5 秒。轮询次数/结果进 captureLog。
     * 京东官方不点展开（靠注入环境取数），按文案展开只作兜底：轮询 5 秒仍缺
     * 订单号/下单时间时点一次，点完再轮询读一遍，before/after 长度进日志。
     */
    private suspend fun readPageWithJdPolling(): PageInfo {
        if (order.storePlatform != PlatformAdapters.JD) return readPage()
        var polls = 0
        var first: PageInfo? = null
        var readErr: Exception? = null
        val pollStart = System.currentTimeMillis()
        while (polls < 10) {
            polls++
            val p = try {
                readPage()
            } catch (e: Exception) {
                readErr = e
                null
            }
            if (p == null) {
                // 一次都没读到过就按原行为把异常抛给上层；读到过就用已有结果进兜底
                if (first == null) throw (readErr ?: Exception("readPage failed"))
                break
            }
            if (first == null) first = p
            val ready = textHasOrderId(p.textAll) && textHasOrderTime(p.textAll)
            if (ready) {
                captureLog = captureLog.trim() +
                    (if (captureLog.isBlank()) "" else "; ") +
                    "jd-poll=polls:$polls/${System.currentTimeMillis() - pollStart}ms hit"
                return p
            }
            delay(500)
        }
        val base = first
        if (base == null) {
            captureLog = captureLog.trim() + (if (captureLog.isBlank()) "" else "; ") +
                "jd-poll=polls:$polls readErr"
            return readPage()
        }
        // 轮询结束仍未齐（多半是折叠区没展开/展开了但渲染没跟上）：
        // 再跑一遍准备脚本展开（脚本内置「收起」守卫，已展开时零点按），
        // 展开后重新读一次；jd-expand 一行写出展开前后对比，能直接看出
        // 展开是否真的点了、下单时间是否真的出现
        val lenBefore = base.textAll.length
        val hadOrderId = textHasOrderId(base.textAll)
        val hadTime = textHasOrderTime(base.textAll)
        preparePageForCapture(forceJdTextExpand = true)
        val retry = try {
            readPage()
        } catch (_: Exception) {
            null
        } ?: base
        val lenAfter = retry.textAll.length
        val afterOrderId = textHasOrderId(retry.textAll)
        val afterTime = textHasOrderTime(retry.textAll)
        captureLog = captureLog.trim() + (if (captureLog.isBlank()) "" else "; ") +
            "jd-poll=polls:$polls/${System.currentTimeMillis() - pollStart}ms " +
            "jd-expand: clicked=$lastPrepareClicked texts=$lastPrepareClickedTexts " +
            "before(o,t)=(${if (hadOrderId) "y" else "n"},${if (hadTime) "y" else "n"}) " +
            "after(o,t)=(${if (afterOrderId) "y" else "n"},${if (afterTime) "y" else "n"}) " +
            "len:$lenBefore->$lenAfter"
        // 展开后仍没有「下单时间」就如实标注：官方 date 为 null 时宁可 re_check
        // 也不提交，绝不能用送达时间或当前时间冒充（送达时间形似
        // 「2026-10-26 12:10:53」，无「下单时间/订单时间」字样，parseOrderTime
        // 本来就取不到它，这里只做日志自证）
        if (!afterTime) {
            captureLog = captureLog.trim() + " jd-date=missing(展开后仍无下单时间)"
        }
        return retry
    }

    private fun completePage() {
        val html = synchronized(htmlBuffer) { htmlBuffer.toString() }
        val info = pageInfoJson
        val deferred = pageDeferred ?: return
        try {
            val o = JSONObject(info)
            deferred.complete(
                PageInfo(
                    url = o.optString("url"),
                    title = o.optString("title"),
                    html = html,
                    text = o.optString("text"),
                    textAll = o.optString("textAll"),
                    scrollHeight = o.optInt("scrollHeight", webView.height),
                    scrollViewport = o.optInt("scrollViewport", webView.height),
                    scrollTop = o.optInt("scrollTop", 0),
                    cssWidth = o.optInt("cssWidth", webView.width),
                    cookie = o.optString("cookie"),
                    userId = normalizePlatformUserId(o.optString("userId")),
                    token = o.optString("token"),
                    uuid = o.optString("uuid"),
                    cssVersion = o.optString("cssVersion"),
                    platformStoreName = o.optString("platformStoreName"),
                    platformStoreAddress = o.optString("platformStoreAddress"),
                    platformShopId = o.optString("platformShopId"),
                )
            )
        } catch (e: Exception) {
            deferred.completeExceptionally(e)
        }
    }

    /** 原生逐屏抓取的一屏：topCss 为该屏顶部对应的页面 CSS 坐标。 */
    private class NativeScreen(val topCss: Int, val bmp: Bitmap, val ink: Double, val bottomInk: Double)

    /**
     * 原生长截图（v372 重写）：不再相信页面报告的 scrollHeight（虚拟列表会虚高上万），
     * 而是"边滚边抓、按画面内容判停"：
     *
     *  1. 每次滚动一个视口的 85%（留 15% 重叠），delay 等虚拟列表渲染，PixelCopy 抓一屏；
     *  2. 判停（满足任一）：
     *     a. 连续 2 次 scrollTop 没前进且画面也没变化（容错一次读数为 0）；
     *     b. 本屏与上一屏几乎相同（滚到底被夹住）；
     *     c. 本屏底部 20% 几乎全是背景色（内容已结束）；
     *     d. 达到上限：美团 12 屏 / 8000 CSS px；饿了么/京东 miniapp 页面更长，
     *        放宽到 20 屏 / 14000 CSS px。
     *  3. 每屏按实际滚动增量落位拼接（scrollTop 可读时用读数；读数被虚拟列表藏起来时
     *     按累加步长），后一屏覆盖前一屏的重叠区，天然去重。
     *  4. 饿了么/京东专用兜底：scrollTop 赋值打不动且画面没变时，派发原生触摸事件
     *     模拟上滑（nativeSwipeUp）再抓一屏；连续 2 次仍不动才停——miniapp 虚拟列表
     *     常把滚动劫持成手势，scrollTop 探测全部失效，只有真实手势能滚它。
     *
     * 抓单屏优先用 PixelCopy（对硬件加速的 WebView 有效），失败再临时切软件层用 draw()。
     */
    private suspend fun captureLongScreenshot(
        viewportCss: Int,
        cssWidth: Int,
        originalScrollTop: Int,
    ): Pair<Bitmap, String> = withContext(Dispatchers.Main) {
        val deviceWidth = webView.width.coerceAtLeast(1)
        // webView 绘制的是设备像素；内容滚动单位是 CSS 像素，产物统一 720 宽
        val scaleCss = 720f / cssWidth.coerceAtLeast(1)
        val scaleDevice = 720f / deviceWidth
        val segmentPx = (webView.height * scaleDevice).toInt().coerceAtLeast(1)
        val viewCss = viewportCss.coerceAtLeast(1)
        val stepCss = (viewCss * 0.85f).toInt().coerceAtLeast(120)
        // 饿了么/京东 miniapp 渲染慢、页面也更长：每屏多等一点、上限放宽；
        // 美团维持原值（12 屏 / 8000 CSS px / 500ms），行为零差异。
        // 京东页面下面是无限推荐流，永远滚不到「内容结束」，上限再收紧兜底
        val isJd = order.storePlatform == PlatformAdapters.JD
        val slowPlatform = order.storePlatform == PlatformAdapters.ELE ||
            order.storePlatform == PlatformAdapters.JD
        val scrollDelay = if (slowPlatform) 700L else 500L
        val maxScreens = if (isJd) 8 else if (slowPlatform) 20 else 12
        val maxCoveredCss = if (isJd) 5500 else if (slowPlatform) 14000 else 8000

        val screens = mutableListOf<NativeScreen>()
        val topsLog = StringBuilder()
        val inkLog = StringBuilder()
        var lastActualTop = -1
        var noAdvance = 0
        var coveredCss = 0
        var swipeRetries = 0
        var usedNativeSwipe = false
        var swipedLast = false
        // 京东跨屏累计内容锚点判停与精准去广告裁剪
        var jdStop = ""
        var moneyLineCss = -1
        var orderContentBottomCss = -1
        var recTopCss = -1
        var recKind = ""
        var seenOrderId = false
        var seenTime = false
        var seenMoney = false
        var seenStrongMoney = false
        var seenExtra = false

        val originalLayer = webView.layerType
        var softwareLayer = false
        var usePixelCopy = true

        // 抓当前一屏：优先 PixelCopy（硬件加速下可靠），失败切软件层 draw()
        suspend fun grabRaw(): Bitmap? {
            var raw: Bitmap? = null
            if (usePixelCopy) {
                raw = pixelCopyViewport()
                if (raw == null) usePixelCopy = false
            }
            if (raw == null) {
                if (!softwareLayer) {
                    // 软件层下 WebView 才能被 draw() 到 Canvas；切层后要等它重绘一帧
                    webView.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                    delay(500)
                    softwareLayer = true
                }
                raw = try {
                    Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.RGB_565)
                } catch (_: Exception) {
                    null
                }
                if (raw != null) webView.draw(Canvas(raw))
            }
            return raw
        }

        // 官方 takeMtNormalLongScreen 只截订单容器，容器外（推荐/广告）天然不在图里；
        // 京东没有容器 id，等价做法是抓第一屏前（页面在顶部，坐标最准）先量出
        // 订单容器的文档底边，拼完后按底边裁掉推荐流。定位失败（超 400..8000）
        // 就只用锚点判停，不裁。
        val jdOrderBoxBottom = if (isJd) {
            try {
                scrollPageTo(0)
                delay(scrollDelay)
                readJdOrderBoxBottom()
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        try {
            // 先回到顶部，第一屏永远从 0 开始
            scrollPageTo(0)
            delay(scrollDelay)
            var prevTopCss = 0
            while (screens.size < maxScreens && coveredCss < maxCoveredCss) {
                if (screens.size > 0) {
                    scrollPageTo(prevTopCss + stepCss)
                    delay(scrollDelay)
                }
                val raw0 = grabRaw() ?: break
                var scaled = if (raw0.width == 720 && raw0.height == segmentPx) raw0
                else Bitmap.createScaledBitmap(raw0, 720, segmentPx, true).also {
                    if (it !== raw0) raw0.recycle()
                }
                var stats = screenInkStats(scaled)
                // 饿了么渲染慢：底部空带可能只是还没画完，多等一帧重抓一次再下结论
                if (slowPlatform && screens.size > 0 && stats.second < 0.005) {
                    delay(250)
                    val again = grabRaw()
                    if (again != null) {
                        val againScaled = if (again.width == 720 && again.height == segmentPx) again
                        else Bitmap.createScaledBitmap(again, 720, segmentPx, true).also {
                            if (it !== again) again.recycle()
                        }
                        recycleIfNotIn(scaled, screens)
                        scaled = againScaled
                        stats = screenInkStats(scaled)
                    }
                }
                val actual = currentScrollTop()
                val advanced = actual > lastActualTop
                // 落位：读数前进用读数；读数停了但画面还在变（虚拟列表藏起 scrollTop）就累加步长
                val topCss = if (screens.size == 0) 0 else if (advanced) actual else prevTopCss + stepCss

                var keep = true
                if (screens.size > 0) {
                    // 正常滚动的相邻两屏有 85% 画面不同（差异占比≈0.85）；
                    // 卡住时差异≈0，小动画（加载圈）只扰动几个点，2% 阈值足够分开
                    val similar = fingerprintDiffRatio(screens.last().bmp, scaled) < 0.02
                    if (slowPlatform && similar && !advanced && swipeRetries < 2) {
                        // 饿了么 miniapp 常把滚动劫持成触摸手势（scrollTop 赋值无效）：
                        // 派发原生触摸事件模拟一次上滑，再原地重抓一屏验证
                        swipeRetries++
                        usedNativeSwipe = true
                        swipedLast = true
                        recycleIfNotIn(scaled, screens)
                        nativeSwipeUp()
                        delay(scrollDelay)
                        continue
                    }
                    if (similar) {
                        // b) 两屏几乎相同：滚到底被夹住了，本屏是重复内容，不收
                        keep = false
                    } else if (!advanced) {
                        if (swipedLast) {
                            // 原生滑动后面画变了：页面确实在滚（只是 scrollTop 读不到），
                            // 不按「没前进」停，也重置滑动重试计数
                            swipedLast = false
                            noAdvance = 0
                            swipeRetries = 0
                        } else {
                            noAdvance++
                            // 美团/饿了么保持原阈值 2 不动；京东放宽到 6 防止虚拟列表提前截断
                            if (noAdvance >= if (isJd) 6 else 2) keep = false
                        }
                    } else {
                        noAdvance = 0
                        swipeRetries = 0
                    }
                    // c) 本屏底部 20% 几乎全是背景：内容已结束，收下本屏就停
                    if (keep && stats.second < 0.005) {
                        screens.add(NativeScreen(topCss, scaled, stats.first, stats.second))
                        topsLog.append('/').append(topCss)
                        inkLog.append('/').append(pct(stats.first))
                        coveredCss = maxOf(coveredCss, topCss + viewCss)
                        keep = false
                    }
                }
                // 京东跨屏累计锚点判停 + 广告区精准拦截：
                // 1) 实付金额常在上方商品/费用卡，订单号/下单时间/支付方式在下方订单卡，
                //    必须跨屏累计（seenOrderId/seenMoney/seenTime/seenExtra），不能要求同一屏全齐；
                // 2) 推荐/广告标题只要进入视口任意位置就立即记下 recTopCss 并停截，
                //    防止大步长跳过广告标题后滚进无限广告流；拼完后严格裁在 recTopCss 之上。
                if (isJd && keep && jdStop.isBlank()) {
                    val probe = try {
                        JSONObject(runJdAnchorProbe())
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    val orderIdAt = probe.optInt("orderId", -1)
                    val orderIdB = probe.optInt("orderIdB", -1)
                    val timeAt = probe.optInt("time", -1)
                    val timeB = probe.optInt("timeB", -1)
                    val moneyAt = probe.optInt("money", -1)
                    val moneyB = probe.optInt("moneyB", -1)
                    val weakMoneyAt = probe.optInt("weakMoney", -1)
                    val weakMoneyB = probe.optInt("weakMoneyB", -1)
                    val extraAt = probe.optInt("extra", -1)
                    val extraB = probe.optInt("extraB", -1)
                    val recAt = probe.optInt("rec", -1)
                    val curRecKind = probe.optString("recKind", "")

                    if (orderIdAt >= 0) {
                        seenOrderId = true
                        orderContentBottomCss = maxOf(orderContentBottomCss, topCss + maxOf(orderIdB, orderIdAt + 24))
                    }
                    if (timeAt >= 0) {
                        seenTime = true
                        orderContentBottomCss = maxOf(orderContentBottomCss, topCss + maxOf(timeB, timeAt + 24))
                    }
                    if (moneyAt >= 0) {
                        seenMoney = true
                        seenStrongMoney = true
                        moneyLineCss = maxOf(moneyLineCss, topCss + maxOf(moneyB, moneyAt + 36))
                        orderContentBottomCss = maxOf(orderContentBottomCss, moneyLineCss)
                    } else if (weakMoneyAt >= 0 && topCss + weakMoneyAt >= 920) {
                        // 京东部分外卖页写「合计/小计/已优惠」而不带「实付」字样，仅在订单信息卡下方生效
                        seenMoney = true
                        moneyLineCss = maxOf(moneyLineCss, topCss + maxOf(weakMoneyB, weakMoneyAt + 36))
                        orderContentBottomCss = maxOf(orderContentBottomCss, moneyLineCss)
                    }
                    if (extraAt >= 0) {
                        seenExtra = true
                        orderContentBottomCss = maxOf(orderContentBottomCss, topCss + maxOf(extraB, extraAt + 24))
                    }

                    val candidateRecCss = if (recAt >= 0) topCss + recAt else -1
                    // 双列商品网格在订单信息卡下方（>=950css）必为推荐流；文案/属性标题在已见金额或 >=1000css 后生效
                    val validRec = recAt >= 0 && screens.size > 0 && (
                        (curRecKind == "grid" && candidateRecCss >= 950) ||
                            seenMoney ||
                            candidateRecCss >= 1000
                        )
                    if (validRec) {
                        // 广告/推荐区已进入视口：立即记下广告起始线并停截！
                        if (recTopCss < 0 || candidateRecCss < recTopCss) {
                            recTopCss = candidateRecCss
                            recKind = curRecKind.ifBlank { "rec" }
                        }
                        jdStop = "rec($recKind)@${recTopCss}css"
                        if (recAt > 36) {
                            // 本屏上半还有订单卡片内容，收下本屏后再按 recTopCss 精准裁掉广告
                            topsLog.append('/').append(topCss)
                            inkLog.append('/').append(pct(stats.first))
                            screens.add(NativeScreen(topCss, scaled, stats.first, stats.second))
                            lastActualTop = actual
                            prevTopCss = topCss
                            coveredCss = maxOf(coveredCss, topCss + viewCss)
                        }
                        keep = false
                    } else if (seenOrderId && seenStrongMoney && (seenTime || seenExtra) &&
                        orderContentBottomCss > 0 &&
                        orderContentBottomCss + 110 <= topCss + viewCss
                    ) {
                        // 订单信息已跨屏收齐且底部留白已完全落入当前视口：立即收屏停止，不再往广告区滚！
                        jdStop = "orderInfo(bottom=${orderContentBottomCss}css)"
                        if (screens.size == 0) {
                            topsLog.append('0')
                            inkLog.append(pct(stats.first))
                        } else {
                            topsLog.append('/').append(topCss)
                            inkLog.append('/').append(pct(stats.first))
                        }
                        screens.add(NativeScreen(topCss, scaled, stats.first, stats.second))
                        lastActualTop = actual
                        prevTopCss = topCss
                        coveredCss = maxOf(coveredCss, topCss + viewCss)
                        keep = false
                    }
                }
                if (!keep) {
                    recycleIfNotIn(scaled, screens)
                    break
                }
                if (screens.size == 0) {
                    topsLog.append('0')
                    inkLog.append(pct(stats.first))
                } else {
                    topsLog.append('/').append(topCss)
                    inkLog.append('/').append(pct(stats.first))
                }
                screens.add(NativeScreen(topCss, scaled, stats.first, stats.second))
                lastActualTop = actual
                prevTopCss = topCss
                coveredCss = maxOf(coveredCss, topCss + viewCss)
            }
            if (isJd && jdStop.isBlank() &&
                (screens.size >= maxScreens || coveredCss >= maxCoveredCss)
            ) {
                val missing = listOfNotNull(
                    if (!seenMoney) "money" else null,
                    if (!seenTime) "time" else null,
                    if (!seenOrderId) "orderId" else null,
                ).joinToString("/")
                jdStop = "cap(缺:$missing)"
            }
        } finally {
            scrollPageTo(originalScrollTop)
            if (softwareLayer) webView.setLayerType(originalLayer, null)
        }

        // 拼接：按每屏的实际 CSS 坐标画到 720 宽画布。只向下扩展、不回写已覆盖区域——
        // 固定顶栏会让每屏顶部都是同一段导航像素，直接覆盖会把上一屏的尾部内容盖掉
        val totalPx = screens.maxOfOrNull { (it.topCss * scaleCss).toInt() + segmentPx }
            ?: segmentPx
        val result = Bitmap.createBitmap(720, totalPx.coerceAtLeast(segmentPx), Bitmap.Config.RGB_565)
        val canvas = Canvas(result)
        canvas.drawColor(0xFFF1F1F2.toInt())
        var coveredBottom = 0
        screens.forEach { s ->
            val dstTop = (s.topCss * scaleCss).toInt().coerceAtMost(
                (result.height - segmentPx).coerceAtLeast(0)
            )
            val drawFrom = maxOf(dstTop, coveredBottom)
            if (drawFrom < dstTop + segmentPx) {
                val srcFrom = drawFrom - dstTop
                canvas.drawBitmap(
                    s.bmp,
                    Rect(0, srcFrom, 720, segmentPx),
                    Rect(0, drawFrom, 720, dstTop + segmentPx),
                    null
                )
            }
            coveredBottom = maxOf(coveredBottom, dstTop + segmentPx)
            s.bmp.recycle()
        }
        // 没画到的尾部（上限截断/异常）裁掉
        val stitched0 = if (coveredBottom in 1 until result.height) {
            val cropped = Bitmap.createBitmap(result, 0, 0, 720, coveredBottom)
            result.recycle()
            cropped
        } else {
            result
        }
        // 京东底部精准裁剪（彻底切除广告推荐流，且绝不裁掉「实付」）：
        // 1) 探测到广告标题位置 recTopCss → 严格裁到 recTopCss - 10 CSS px（保底不裁掉订单/实付字段）；
        // 2) 未遇到广告标题且已捕获「实付」(seenMoney) → 裁到 max(orderContentBottomCss, moneyLineCss) + 120 CSS px；
        // 3) 若尚未捕获「实付」也未见广告标题 → 不按顶部订单信息卡做截断，避免把下方商品+实付卡裁掉。
        val stitched = if (isJd) {
            val cssToPx = 720f / cssWidth.coerceAtLeast(1)
            val cropCss: Int? = when {
                recTopCss > 120 -> {
                    val safeMin = if (orderContentBottomCss > 0) orderContentBottomCss + 36 else 0
                    maxOf(recTopCss - 10, safeMin)
                }
                seenMoney && orderContentBottomCss > 0 -> {
                    val floor = if (moneyLineCss > 0) maxOf(orderContentBottomCss, moneyLineCss) else orderContentBottomCss
                    floor + 120
                }
                else -> null
            }
            if (cropCss != null) {
                val targetH = (cropCss * cssToPx).toInt()
                    .coerceAtLeast(segmentPx / 2)
                    .coerceAtMost(stitched0.height)
                if (targetH in 1 until stitched0.height) {
                    val cropped = Bitmap.createBitmap(stitched0, 0, 0, 720, targetH)
                    stitched0.recycle()
                    cropped
                } else {
                    stitched0
                }
            } else {
                stitched0
            }
        } else {
            stitched0
        }
        val diag = "native: screens=${screens.size} tops=$topsLog ink=$inkLog" +
            (if (usedNativeSwipe) " swipe=原生滑动" else "") +
            (if (jdStop.isNotBlank()) " jd-stop=$jdStop" else "") +
            (if (isJd) {
                (if (recTopCss > 0) " jd-rec=${recTopCss}css($recKind)" else "") +
                    (if (moneyLineCss > 0) " jd-money=${moneyLineCss}css" else " jd-money=none") +
                    (if (orderContentBottomCss > 0) " jd-end=${orderContentBottomCss}css" else "") +
                    (if (jdOrderBoxBottom != null) " jd-box=${jdOrderBoxBottom}css" else "")
            } else "")
        stitched to diag
    }

    /** 只回收不属于已收录屏的位图，避免 recycle 后复用。 */
    private fun recycleIfNotIn(bmp: Bitmap, screens: List<NativeScreen>) {
        if (screens.none { it.bmp === bmp }) bmp.recycle()
    }

    private fun pct(v: Double): String = String.format(Locale.US, "%.1f%%", v * 100)

    /**
     * 一屏的内容统计：整体墨量占比 + 底部 20% 区域墨量占比。
     * 与 screenshotInkRatio 相同的背景/透明判定，但直接在 720 宽的小图上采样。
     */
    private fun screenInkStats(bmp: Bitmap): Pair<Double, Double> {
        val stepX = (bmp.width / 90).coerceAtLeast(1)
        val stepY = (bmp.height / 160).coerceAtLeast(1)
        val bandStart = (bmp.height * 0.8).toInt()
        var ink = 0; var total = 0
        var bandInk = 0; var bandTotal = 0
        var y = 0
        while (y < bmp.height) {
            val inBand = y >= bandStart
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val a = (c ushr 24) and 0xFF
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val invisible = a < 48
                val bg = (kotlin.math.abs(r - 241) <= 16 &&
                    kotlin.math.abs(g - 241) <= 16 &&
                    kotlin.math.abs(b - 242) <= 16) ||
                    (r >= 236 && g >= 236 && b >= 236)
                if (!invisible && !bg) {
                    ink++
                    if (inBand) bandInk++
                }
                total++
                if (inBand) bandTotal++
                x += stepX
            }
            y += stepY
        }
        return (if (total == 0) 0.0 else ink.toDouble() / total) to
            (if (bandTotal == 0) 1.0 else bandInk.toDouble() / bandTotal)
    }

    /**
     * 两屏的粗略指纹差异：按网格采样亮度，返回差异格子占比（0=完全相同）。
     * 相邻两屏设计上重叠 15%，正常滚动时差异远大于阈值；滚到底时两屏完全一致。
     */
    private fun fingerprintDiffRatio(a: Bitmap, b: Bitmap): Double {
        val cols = 36
        val rows = 72
        val aLuma = lumaFingerprint(a, cols, rows) ?: return 1.0
        val bLuma = lumaFingerprint(b, cols, rows) ?: return 1.0
        var diff = 0
        for (i in aLuma.indices) {
            if (kotlin.math.abs(aLuma[i] - bLuma[i]) > 16) diff++
        }
        return diff.toDouble() / aLuma.size
    }

    private fun lumaFingerprint(bmp: Bitmap, cols: Int, rows: Int): IntArray? {
        if (bmp.width <= 0 || bmp.height <= 0 || bmp.isRecycled) return null
        val out = IntArray(cols * rows)
        var idx = 0
        for (ry in 0 until rows) {
            val y = (bmp.height * (ry + 0.5f) / rows).toInt().coerceIn(0, bmp.height - 1)
            for (rx in 0 until cols) {
                val x = (bmp.width * (rx + 0.5f) / cols).toInt().coerceIn(0, bmp.width - 1)
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[idx++] = (r * 299 + g * 587 + b * 114) / 1000
            }
        }
        return out
    }

    /**
     * 裁掉底部空白。
     * 美团订单页的 #wm-container 在 WebView 里 scrollHeight 会到上万像素（虚拟列表），
     * html2canvas 按这个尺寸出图，真正的内容只有上面一两屏，下面全是空白。
     * 这样既把预览挤成一条细线，服务端 OCR 也会因为图太长而识别失败。
     */
    private fun cropToContent(bytes: ByteArray): ByteArray? {
        val src = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (src.height <= 0 || src.width <= 0) {
            src.recycle()
            return null
        }
        // 先缩到窄条上做行扫描，避免逐像素遍历大图
        val stepX = (src.width / 120).coerceAtLeast(1)
        val stepY = (src.height / 4000).coerceAtLeast(1)
        var lastInkY = 0
        var y = 0
        while (y < src.height) {
            var ink = 0
            var total = 0
            var x = 0
            while (x < src.width) {
                val c = src.getPixel(x, y)
                val a = (c ushr 24) and 0xFF
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val invisible = a < 48
                val bg = (kotlin.math.abs(r - 241) <= 16 &&
                    kotlin.math.abs(g - 241) <= 16 &&
                    kotlin.math.abs(b - 242) <= 16) ||
                    (r >= 236 && g >= 236 && b >= 236)
                if (!invisible && !bg) ink++
                total++
                x += stepX
            }
            if (total > 0 && ink.toDouble() / total >= 0.02) lastInkY = y
            y += stepY
        }
        val margin = (src.width * 0.08).toInt()
        val minHeight = (src.width * 1.2).toInt().coerceAtLeast(600)
        val targetH = (lastInkY + margin).coerceAtLeast(minHeight).coerceAtMost(src.height)
        if (targetH >= src.height - margin) {
            src.recycle()
            return bytes
        }
        val cropped = Bitmap.createBitmap(src, 0, 0, src.width, targetH)
        src.recycle()
        val out = ByteArrayOutputStream().use { stream ->
            cropped.compress(Bitmap.CompressFormat.PNG, 100, stream)
            stream.toByteArray()
        }
        cropped.recycle()
        return out
    }

    /** 原生长截图（JPEG）：失败或空白返回 null。诊断行写进 captureLog 供排障。 */
    private suspend fun captureNativeTail(page: PageInfo): ByteArray? {
        // 滚动助手可能在 SPA 跳转后丢失，原生抓屏前补一次
        webView.evaluateJavascript(JS_SCROLL_HELPERS, null)
        // 先跑一次 __xcFindScroll：让 miniapp 容器探测先生效并锁定滚动层，
        // 同时取 {h,v,top} 与目标元素描述做诊断（不含 cookie/订单号等敏感信息）
        val scrollDiag = readScrollDiagnostics()
        val viewportCss = if (page.scrollViewport in 200..4000) page.scrollViewport
        else (webView.height * (page.cssWidth.coerceAtLeast(1)).toFloat() /
            webView.width.coerceAtLeast(1)).toInt()
        val (bmp, diag) = try {
            captureLongScreenshot(viewportCss, page.cssWidth, page.scrollTop)
        } catch (_: Exception) {
            captureLog = captureLog.trim() + " native=异常; "
            return null
        }
        captureLog = captureLog.trim() + (if (captureLog.isBlank()) "" else "; ") + diag +
            (if (scrollDiag.isNotBlank()) " · $scrollDiag" else "")
        // 原生图可达上万像素高（上限内），不走 isSaneScreenshot 的高度/长宽比门槛，
        // 只要求确实是宽图且有内容
        if (bmp.width < 300 || bmp.height < 500) {
            if (!bmp.isRecycled) bmp.recycle()
            return null
        }
        val bytes = ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, it)
            it.toByteArray()
        }
        if (!bmp.isRecycled) bmp.recycle()
        return if (screenshotInkRatio(bytes) >= 0.01) bytes else null
    }

    /** 图片下半部分的内容占比，用来判断官方截图是否只截到首屏。 */
    private fun shotInkBelowHalf(bytes: ByteArray): Double {
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            return 1.0
        } ?: return 1.0
        val startY = bmp.height / 2
        val stepX = (bmp.width / 60).coerceAtLeast(1)
        val stepY = (startY / 200).coerceAtLeast(1)
        var ink = 0
        var total = 0
        var y = startY
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val a = (c ushr 24) and 0xFF
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val invisible = a < 48
                val bg = (kotlin.math.abs(r - 241) <= 16 &&
                    kotlin.math.abs(g - 241) <= 16 &&
                    kotlin.math.abs(b - 242) <= 16) ||
                    (r >= 236 && g >= 236 && b >= 236)
                if (!invisible && !bg) ink++
                total++
                x += stepX
            }
            y += stepY
        }
        bmp.recycle()
        return if (total == 0) 1.0 else ink.toDouble() / total
    }

    /** 官方截图底部 20% 区域是否几乎全是背景（内容没到图底 → 只截了首屏）。 */
    private fun shotBottomBandBlank(bytes: ByteArray): Boolean {
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            return true
        } ?: return true
        val bandStart = (bmp.height * 0.8).toInt()
        val stepX = (bmp.width / 60).coerceAtLeast(1)
        val stepY = ((bmp.height - bandStart) / 80).coerceAtLeast(1)
        var ink = 0
        var total = 0
        var y = bandStart
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val a = (c ushr 24) and 0xFF
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val invisible = a < 48
                val bg = (kotlin.math.abs(r - 241) <= 16 &&
                    kotlin.math.abs(g - 241) <= 16 &&
                    kotlin.math.abs(b - 242) <= 16) ||
                    (r >= 236 && g >= 236 && b >= 236)
                if (!invisible && !bg) ink++
                total++
                x += stepX
            }
            y += stepY
        }
        bmp.recycle()
        // 空图/采样失败按"没内容"处理，触发原生补截
        return if (total == 0) true else ink.toDouble() / total < 0.005
    }

    /** 只解码图片宽高（inJustDecodeBounds，不解码像素），失败返回 null。 */
    private fun decodeBounds(bytes: ByteArray): Pair<Int, Int>? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                bounds.outWidth to bounds.outHeight
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 用「页面高度」而非墨迹判断官方截图是否截全（只用于饿了么/京东）。
     *
     * miniapp 详情页的滚动容器高度=视口，html2canvas 只渲染 clientHeight 的
     * 可见区域，出图恰好一屏高（如 392x721）、墨迹占比却完全正常，墨迹判断
     * 必然漏放行。这里按截图宽度换算期望高度：
     *   expectedPx = scrollHeight × (shotWidth / cssWidth)
     * 出图不足期望的 80%，或出图 ≈ 一屏而页面内容明显超出一屏，都判不完整。
     *
     * scrollHeight 对虚拟列表可能虚高（上万像素）：明显异常（>30000）时高度
     * 指标不可信，退回「一屏高 + DOM 文本量大」的弱判断，避免因虚高无限补截。
     * 美团不走此判断——其虚拟列表 scrollHeight 长期虚高，历史口径是只信墨迹。
     */
    private fun shotHeightIncomplete(shot: ByteArray, page: PageInfo): Boolean {
        val (shotW, shotH) = decodeBounds(shot) ?: return false
        val viewport = page.scrollViewport.coerceAtLeast(1)
        if (page.scrollHeight > 30000) {
            val textLen = page.text.count { !it.isWhitespace() }
            return shotH <= viewport * 1.2 && textLen > 600
        }
        val cssW = page.cssWidth.coerceAtLeast(1)
        // 截图宽度与页面 CSS 宽一致时比值为 1；等比换算成"这张图理应多高"
        val expectedPx = page.scrollHeight.toDouble() * shotW / cssW
        if (expectedPx >= 500 && shotH < expectedPx * 0.8) return true
        return shotH <= viewport * 1.2 && page.scrollHeight > viewport * 1.3
    }

    /**
     * 把官方首屏截图和原生拼接图接起来。
     * 两张图都按宽度 720 归一，第二张从第一张底部继续往下拼，
     * 重叠部分直接跳过（原生第一屏就是官方那张的内容）。
     */
    private fun joinScreenshots(top: ByteArray, bottom: ByteArray): ByteArray? {
        val a = try {
            BitmapFactory.decodeByteArray(top, 0, top.size)
        } catch (_: Exception) {
            null
        } ?: return bottom
        val b = try {
            BitmapFactory.decodeByteArray(bottom, 0, bottom.size)
        } catch (_: Exception) {
            null
        } ?: run {
            a.recycle()
            return null
        }
        val width = 720
        val aScaled = if (a.width == width) a else {
            Bitmap.createScaledBitmap(a, width, (a.height * width / a.width).coerceAtLeast(1), true)
        }
        val bScaled = if (b.width == width) b else {
            Bitmap.createScaledBitmap(b, width, (b.height * width / b.width).coerceAtLeast(1), true)
        }
        // 原生图的第一屏就是官方图的内容，跳过等高的部分
        val skip = aScaled.height.coerceAtMost(bScaled.height)
        val tailHeight = bScaled.height - skip
        if (tailHeight < 80) {
            if (aScaled !== a) aScaled.recycle()
            if (bScaled !== b) bScaled.recycle()
            a.recycle()
            b.recycle()
            return top
        }
        val out = Bitmap.createBitmap(width, aScaled.height + tailHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFFF1F1F2.toInt())
        canvas.drawBitmap(aScaled, 0f, 0f, null)
        canvas.drawBitmap(
            bScaled,
            Rect(0, skip, bScaled.width, bScaled.height),
            Rect(0, aScaled.height, width, aScaled.height + tailHeight),
            null
        )
        if (aScaled !== a) aScaled.recycle()
        if (bScaled !== b) bScaled.recycle()
        a.recycle()
        b.recycle()
        val bytes = ByteArrayOutputStream().use {
            out.compress(Bitmap.CompressFormat.JPEG, 90, it)
            it.toByteArray()
        }
        out.recycle()
        return bytes
    }

    /** 用 PixelCopy 抓当前 WebView 可见区域（硬件加速下唯一可靠的逐屏抓取方式）。 */
    private suspend fun pixelCopyViewport(): Bitmap? = withContext(Dispatchers.Main) {
        if (webView.width <= 0 || webView.height <= 0) return@withContext null
        val bmp = try {
            Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            return@withContext null
        }
        if (bmp.hasAlpha()) {
            bmp.eraseColor(0xFFF1F1F2.toInt())
        }
        val deferred = CompletableDeferred<Boolean>()
        val loc = IntArray(2)
        webView.getLocationInWindow(loc)
        val src = Rect(loc[0], loc[1], loc[0] + webView.width, loc[1] + webView.height)
        try {
            PixelCopy.request(
                window,
                src,
                bmp,
                PixelCopy.OnPixelCopyFinishedListener { result ->
                    deferred.complete(result == PixelCopy.SUCCESS)
                },
                Handler(Looper.getMainLooper())
            )
        } catch (_: Exception) {
            bmp.recycle()
            return@withContext null
        }
        val ok = withTimeoutOrNull(2_500) { deferred.await() } ?: false
        if (ok) bmp else {
            bmp.recycle()
            null
        }
    }

    /** 注入官方截图依赖：html2canvas + 官方 takeshot.js + flutter bridge 兼容层。 */
    private fun injectOfficialShotScripts() {
        try {
            webView.evaluateJavascript(readAsset("html2canvas.min.js"), null)
            webView.evaluateJavascript(JS_OFFICIAL_SHOT_SHIM, null)
            webView.evaluateJavascript(readAsset("official_takeshot.js"), null)
        } catch (_: Exception) {
        }
    }

    private fun readAsset(name: String): String =
        assets.open(name).bufferedReader().use { it.readText() }

    /**
     * 官方订单截图：takeshot.js 对 #wm-container 做 html2canvas，回传 base64 PNG。
     * 失败/超时返回 null，由调用方回退到原生滚动截图。
     */
    private suspend fun captureOfficialLongScreenshot(): ByteArray? {
        captureMethod = ""
        captureLog = ""
        // 页面可能在 SPA 恢复的滚动位置，先回到顶部再截
        webView.evaluateJavascript(
            "(function(){try{window.scrollTo(0,0);if(window.__xcScrollTo){window.__xcScrollTo(0);}}catch(e){}})()",
            null
        )
        delay(400)

        // 官方方案 → 强制渲染屏外内容；foreignObject 在这类页面上只会得到透明图，
        // 不再尝试（原生滚动截图是更可靠的兜底）
        val attempts = listOf(
            "window.__xcOfficialCapture()",
            "window.__xcCaptureTarget(false)"
        )
        val log = StringBuilder()
        for ((index, call) in attempts.withIndex()) {
            val name = if (index == 0) "takeshot" else "html2canvas"
            val raw = runOfficialCapture(call)
            // 虚拟列表会把画布撑到上万像素，先把底部空白裁掉再看是否可用
            val shot = if (raw != null && raw.isNotEmpty()) {
                cropToContent(raw) ?: raw
            } else {
                raw
            }
            val sane = isSaneScreenshot(shot)
            log.append(
                when {
                    shot == null || shot.isEmpty() -> "$name=失败; "
                    else -> {
                        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(shot, 0, shot.size, b)
                        "$name=${b.outWidth}x${b.outHeight}/${shot.size / 1024}KB/" +
                            "${inkPercent(shot)}${if (sane) "✓" else "✗"}; "
                    }
                }
            )
            if (sane) {
                captureMethod = if (index == 0) "官方 takeshot" else "html2canvas(强制渲染)"
                captureLog = log.toString()
                return shot
            }
        }
        captureLog = log.toString()
        return null
    }

    private suspend fun runOfficialCapture(call: String): ByteArray? {
        val deferred = CompletableDeferred<ByteArray>()
        longScreenDeferred = deferred
        synchronized(longScreenBuffer) { longScreenBuffer.setLength(0) }

        val ready = CompletableDeferred<Boolean>()
        webView.evaluateJavascript(
            "typeof html2canvas === 'function' && typeof takeLongScreen === 'function'"
        ) { r ->
            ready.complete(r?.contains("true") == true)
        }
        val isReady = try {
            withTimeout(3000) { ready.await() }
        } catch (_: Exception) {
            false
        }
        if (!isReady) {
            webView.post { injectOfficialShotScripts() }
            delay(1200)
        }

        webView.post {
            webView.evaluateJavascript(
                "(function(){try{$call;return 'ok'}catch(e){return 'err'}})()",
                null
            )
        }
        return try {
            withTimeout(8_000) { deferred.await() }
        } catch (_: Exception) {
            null
        } finally {
            longScreenDeferred = null
        }
    }

    /** 官方截图有效性：尺寸合理，且画面里确实有内容（不是只有背景色的空白图）。 */
    private fun isSaneScreenshot(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty()) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        // 官方订单截图是 391x1351（约 1:3.5）。上万像素高说明克隆时容器被撑开了，
        // 这种图服务端 OCR 也认不出来，直接判失败换方案。
        if (w < 300 || h !in 500..8000) return false
        if (h > w * 10) return false
        // 实测：正常订单页 ≈7%，全白/全透明坏图 ≈0.01%~0.08%，取 1% 留足余量
        return screenshotInkRatio(bytes) >= 0.01
    }

    /**
     * 最终产物的兜底校验：只看尺寸下限和内容占比，不做高度上限/长宽比限制——
     * 原生多屏拼接图在 cropToContent 之后仍可能比官方 391x1351 高好几倍，
     * 但那是真实订单内容，不应被当成异常图拒掉。
     */
    private fun hasFinalScreenshotContent(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty()) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 300 || bounds.outHeight < 400) return false
        return screenshotInkRatio(bytes) >= 0.01
    }

    /**
     * 采样统计“可见内容”比例。
     * 两类坏图都要识别：
     * 1. 只有 #f1f1f2 背景色的空白图（html2canvas 克隆后布局失败）；
     * 2. 整张透明的图（foreignObjectRendering 失败）——透明像素的 RGB 是 0,0,0，
     *    只看 RGB 会把它当成“有内容”，必须结合 alpha 判断。
     */
    private fun screenshotInkRatio(bytes: ByteArray): Double {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return 0.0
        val sample = (minOf(bounds.outWidth, bounds.outHeight) / 240).coerceAtLeast(1)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return 0.0
        val hasAlpha = bmp.hasAlpha()
        var ink = 0
        var total = 0
        val stepX = (bmp.width / 90).coerceAtLeast(1)
        val stepY = (bmp.height / 180).coerceAtLeast(1)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val a = (c ushr 24) and 0xFF
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // 透明像素等于没画东西，一律不算内容
                val transparent = hasAlpha && a < 48
                val bg = (kotlin.math.abs(r - 241) <= 16 &&
                    kotlin.math.abs(g - 241) <= 16 &&
                    kotlin.math.abs(b - 242) <= 16) ||
                    (r >= 236 && g >= 236 && b >= 236)
                if (!transparent && !bg) ink++
                total++
                x += stepX
            }
            y += stepY
        }
        bmp.recycle()
        return if (total == 0) 0.0 else ink.toDouble() / total
    }

    /**
     * 带透明通道的截图压到灰底上再上传：服务端看到的透明 PNG 等同于空白，
     * 而且预览里也是一片透明，看不出内容。
     */
    private fun flattenOnBackground(bytes: ByteArray): ByteArray? {
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        } ?: return null
        if (!bmp.hasAlpha()) {
            bmp.recycle()
            return bytes
        }
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFFF1F1F2.toInt())
        canvas.drawBitmap(bmp, 0f, 0f, null)
        bmp.recycle()
        val result = ByteArrayOutputStream().use { stream ->
            out.compress(Bitmap.CompressFormat.PNG, 100, stream)
            stream.toByteArray()
        }
        out.recycle()
        return result
    }

    private fun inkPercent(bytes: ByteArray): String =
        String.format(Locale.US, "%.1f%%", screenshotInkRatio(bytes) * 100)

    private fun decodeDataUrl(dataUrl: String): ByteArray? {
        val comma = dataUrl.indexOf(',')
        val b64 = if (comma >= 0) dataUrl.substring(comma + 1) else dataUrl
        return try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (_: Exception) {
            null
        }
    }

    /** 读取页面当前真实滚动位置（CSS px；兼容高分屏浮点 scrollTop）。 */
    private suspend fun currentScrollTop(): Int {
        val deferred = CompletableDeferred<Int>()
        webView.evaluateJavascript(
            "(function(){try{return String(Math.round(window.__xcScrollTop ? window.__xcScrollTop() : " +
                "(window.__xcScrollEl ? window.__xcScrollEl.scrollTop : window.scrollY)))}catch(e){return '0'}})()"
        ) { result ->
            val v = result?.trim()?.trim('"')?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
            deferred.complete(v)
        }
        return try {
            withTimeout(3_000) { deferred.await() }
        } catch (_: Exception) {
            0
        }
    }

    /** 调用页面里的 __xcScrollTo，返回实际 scrollTop，用于判断是否还能继续滚。 */
    private suspend fun scrollPageTo(y: Int): Int {
        val deferred = CompletableDeferred<Int>()
        webView.evaluateJavascript(
            "(function(){try{return String(Math.round(window.__xcScrollTo ? window.__xcScrollTo($y) : 0))}catch(e){return '0'}})()"
        ) { result ->
            val v = result?.trim()?.trim('"')?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
            deferred.complete(v)
        }
        return try {
            withTimeout(3000) { deferred.await() }
        } catch (_: Exception) {
            0
        }
    }

    /**
     * 原生滑动兜底：miniapp 虚拟列表常把滚动劫持成触摸手势（scrollTop 赋值无效），
     * 直接向 WebView 派发一串触摸事件模拟上滑（从屏幕 70% 高度滑到 30%，帧间隔
     * 约 16ms），让页面自己的手势处理逻辑去滚。返回是否派发成功（不代表滚了，
     * 是否滚动由调用方重抓一屏比对画面指纹判断）。
     */
    private suspend fun nativeSwipeUp(): Boolean = withContext(Dispatchers.Main) {
        if (!::webView.isInitialized || webView.width <= 0 || webView.height <= 0) {
            return@withContext false
        }
        try {
            val w = webView.width
            val h = webView.height
            val x = w / 2f
            val y0 = h * 0.70f
            val y1 = h * 0.30f
            val steps = 10
            val frameMs = 16L
            val downTime = SystemClock.uptimeMillis()
            var t = downTime
            val down = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_DOWN, x, y0, 0)
            webView.dispatchTouchEvent(down)
            down.recycle()
            delay(frameMs)
            for (i in 1..steps) {
                t += frameMs
                val y = y0 + (y1 - y0) * i / steps
                val move = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE, x, y, 0)
                webView.dispatchTouchEvent(move)
                move.recycle()
                delay(frameMs)
            }
            t += frameMs
            val up = MotionEvent.obtain(downTime, t, MotionEvent.ACTION_UP, x, y1, 0)
            webView.dispatchTouchEvent(up)
            up.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 滚动诊断（不含 cookie/token/订单号等敏感信息）：
     * __xcFindScroll 返回的 {h,v,top}、选中容器的 scrollHeight/clientHeight/scrollTop、
     * 目标元素 tag.class（截断 80 字符）。实测定位"找没找到滚动层"全靠这行日志。
     */
    private suspend fun readScrollDiagnostics(): String {
        val js = """
            (function(){
              try {
                var m = window.__xcFindScroll ? window.__xcFindScroll() : null;
                var el = window.__xcScrollEl;
                var tag = el ? String(el.tagName || '') : '';
                var cls = (el && typeof el.className === 'string') ? el.className : '';
                var target = (tag + '.' + cls).replace(/\s+/g, ' ').substring(0, 80);
                return JSON.stringify({
                  find: m ? (m.h + '/' + m.v + '/' + m.top) : '-',
                  el: el ? (el.scrollHeight + '/' + el.clientHeight + '/' + el.scrollTop) : '-',
                  target: target
                });
              } catch (e) { return ''; }
            })()
        """
        val deferred = CompletableDeferred<String?>()
        webView.evaluateJavascript(js) { r -> deferred.complete(r) }
        val raw = try {
            withTimeout(3_000) { deferred.await() }
        } catch (_: Exception) {
            null
        } ?: return ""
        // evaluateJavascript 的回传是 JSON 编码过的字符串，先解一层
        val unescaped = if (raw.trim().startsWith("\"")) {
            try {
                org.json.JSONTokener(raw.trim()).nextValue() as? String ?: ""
            } catch (_: Exception) {
                ""
            }
        } else {
            raw.trim()
        }
        return try {
            val o = JSONObject(unescaped)
            "target=" + o.optString("target").ifBlank { "?" } +
                " find=" + o.optString("find", "-") +
                " el=" + o.optString("el", "-")
        } catch (_: Exception) {
            ""
        }
    }

    /** 京东锚点探测：返回 JSON 或空串（失败）。 */
    private suspend fun runJdAnchorProbe(): String {
        val deferred = CompletableDeferred<String?>()
        webView.evaluateJavascript(JS_JD_ANCHOR_PROBE) { r -> deferred.complete(r) }
        val raw = try {
            withTimeout(3_000) { deferred.await() }
        } catch (_: Exception) {
            null
        } ?: return ""
        return if (raw.trim().startsWith("\"")) {
            try {
                org.json.JSONTokener(raw.trim()).nextValue() as? String ?: ""
            } catch (_: Exception) {
                ""
            }
        } else {
            raw.trim()
        }
    }

    /**
     * 京东订单容器文档底边（CSS px）。null 表示定位失败：
     * bottom 超出 400..8000 的合理订单卡片范围时按官方失败处理，只用锚点判停。
     */
    private suspend fun readJdOrderBoxBottom(): Int? {
        val deferred = CompletableDeferred<String?>()
        webView.evaluateJavascript(JS_JD_ORDER_BOX) { r -> deferred.complete(r) }
        val raw = try {
            withTimeout(3_000) { deferred.await() }
        } catch (_: Exception) {
            null
        } ?: return null
        val unescaped = if (raw.trim().startsWith("\"")) {
            try {
                org.json.JSONTokener(raw.trim()).nextValue() as? String ?: ""
            } catch (_: Exception) {
                ""
            }
        } else {
            raw.trim()
        }
        val bottom = try {
            JSONObject(unescaped).optInt("bottom", -1)
        } catch (_: Exception) {
            -1
        }
        return if (bottom in 400..8000) bottom else null
    }

    /** 提交前给用户看一眼实际要上传的订单截图，避免空白/错页直接提交。 */
    private fun addScreenshotPreview(layout: LinearLayout, capture: OrderPageCapture) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(capture.screenshot, 0, capture.screenshot.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = if (bounds.outHeight > 2400) 2 else 1
        }
        val bmp = try {
            BitmapFactory.decodeByteArray(capture.screenshot, 0, capture.screenshot.size, opts)
        } catch (_: Exception) {
            null
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(0xFFF4F8F6.toInt(), 16f)
            setPadding(dp(12), dp(12), dp(12), dp(10))
        }
        if (bmp != null) {
            val iv = ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = roundedBg(0xFFFFFFFF.toInt(), 12f)
                clipToOutline = true
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            card.addView(
                iv,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210))
            )
        }
        card.addView(
            TextView(this).apply {
                text = "订单截图 $captureMethod · ${bounds.outWidth}×${bounds.outHeight} · " +
                    "${capture.screenshot.size / 1024}KB · 内容${inkPercent(capture.screenshot)}" +
                    if (captureLog.isNotBlank()) "\n尝试：${captureLog.trim()}" else ""
                textSize = 11.5f
                setTextColor(0xFF637670.toInt())
                setLineSpacing(0f, 1.2f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (bmp != null) dp(8) else 0
            }
        )
        layout.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )
    }

    private fun showConfirmDialog(capture: OrderPageCapture) {
        evaluationBytes = null
        storeAddressBytes = null
        val knownOrderId = order.platformOrderId
        // 取值顺序：URL → 页面文本 → HTML 内嵌 JSON → known。
        // 京东折叠详情的文本读不到时，textContent（textAll）才取得到；
        // 美团/饿了么保持 innerText 原文（已跑通，不换取值口径）
        // 页面 HTML 里内嵌的 JSON（__INITIAL_STATE__ 之类）也值得兜一次
        val extractText = if (order.storePlatform == PlatformAdapters.JD) {
            capture.textAll.ifBlank { capture.text }
        } else {
            capture.text
        }
        val parsedOrderId = parseOrderId(
            extractText, knownOrderId, capture.url
        ).ifBlank { parseOrderIdFromHtml(capture.html).ifBlank { parseOrderId(capture.text, knownOrderId, capture.url) } }
        val parsedAddress = parseStoreAddress(capture.text)
        val needEval = needsEvaluation(order.rebateConditionStr)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(
            TextView(this).apply {
                text = "确认凭证信息"
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF1E2B27.toInt())
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        headerRow.addView(
            createBadgeView(
                label = if (needEval) "需评价截图" else "无需评价",
                textColor = if (needEval) 0xFFE07252.toInt() else 0xFF145C49.toInt(),
                bgColor = if (needEval) 0xFFFEEFE9.toInt() else 0xFFDFF4EC.toInt(),
            )
        )
        layout.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        addScreenshotPreview(layout, capture)

        fun addField(label: String, value: String): EditText {
            val tv = TextView(this).apply {
                text = label
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF637670.toInt())
            }
            layout.addView(
                tv,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                    bottomMargin = dp(6)
                }
            )
            val et = EditText(this).apply {
                setText(value)
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                styleSoftEditText(this)
            }
            layout.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return et
        }
        val orderIdEt = addField("外卖平台订单号（美团/饿了么单号，不是小蚕订单号）", parsedOrderId)
        val storeNameEt = addField("店铺名称", order.storeName)
        val addressEt = addField("店铺地址（用于审核比对）", parsedAddress)

        fun addImagePickerRow(
            initialStatus: String,
            btnLabel: String,
            topMarginDp: Int,
            visible: Boolean = true,
            onPick: () -> Unit,
        ): TextView {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(0xFFF4F8F6.toInt(), 14f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                visibility = if (visible) View.VISIBLE else View.GONE
            }
            val statusTv = TextView(this).apply {
                text = initialStatus
                textSize = 12f
                setTextColor(0xFF637670.toInt())
                setLineSpacing(0f, 1.15f)
            }
            row.addView(
                statusTv,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
            )
            val pickBtn = Button(this).apply {
                text = btnLabel
                stylePillButton(
                    btn = this,
                    bgColor = 0xFFDFF4EC.toInt(),
                    pressedColor = 0xFFCDEBD8.toInt(),
                    textColor = 0xFF145C49.toInt(),
                    textSizeSp = 12f,
                    padH = 12,
                    padV = 7,
                )
                setOnClickListener { onPick() }
            }
            row.addView(pickBtn)
            layout.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(topMarginDp)
                }
            )
            return statusTv
        }

        val evalStatus = addImagePickerRow(
            initialStatus = "评价截图：未选择（从相册手动选择）",
            btnLabel = "选择评价截图",
            topMarginDp = 12,
            visible = needEval,
            onPick = { pickEvaluation.launch("image/*") },
        )

        // 官方 OcrRepository.needStoreAddressPic：店铺名 OCR 不匹配时要求补传
        // 「下单店铺地址截图」，随 promotion_order.store_address_pic 一起提交
        val addrPicStatus = addImagePickerRow(
            initialStatus = "店铺地址截图：未选择（店铺名不匹配时需要）",
            btnLabel = "选择店铺地址截图",
            topMarginDp = 10,
            visible = true,
            onPick = { pickStoreAddress.launch("image/*") },
        )

        val hint = TextView(this).apply {
            textSize = 11.5f
            setTextColor(0xFF145C49.toInt())
            background = roundedBg(0xFFEAF7F2.toInt(), 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setLineSpacing(0f, 1.22f)
            text = buildString {
                append(
                    if (needEval)
                        "此单需要评价截图（文字/图文反馈）：订单截图自动提交，评价截图需手动选择。\n"
                    else
                        "此单无需评价：只自动提交订单页截图。\n"
                )
                append("提交时会先识别订单截图；未完成的外卖订单只提交订单号，不提交凭证。")
                append("\n若提示店铺名校验不通过，从相册选择下单店铺地址截图后重新提交。")
            }
        }
        layout.addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )
        fun updateStatusLabel(tv: TextView, msg: String) {
            tv.text = msg
            tv.setTextColor(
                when {
                    msg.startsWith("已选择") -> 0xFF145C49.toInt()
                    msg.contains("失败") || msg.contains("请先") -> 0xFFD45D5D.toInt()
                    else -> 0xFF637670.toInt()
                }
            )
        }
        evaluationStatusUpdater = { msg -> updateStatusLabel(evalStatus, msg) }
        storeAddressStatusUpdater = { msg -> updateStatusLabel(addrPicStatus, msg) }

        lateinit var dialog: AlertDialog
        val btnRow = createDialogActionRow(
            negativeLabel = "返回继续调整",
            positiveLabel = "提交凭证",
            onNegative = { dialog.dismiss() },
            onPositive = {
                val orderId = orderIdEt.text.toString().trim()
                val storeName = storeNameEt.text.toString().trim()
                val address = addressEt.text.toString().trim()
                if (orderId.length < 10) {
                    orderIdEt.error = "订单号长度不足"
                    orderIdEt.requestFocus()
                    return@createDialogActionRow
                }
                if (storeName.isBlank()) {
                    storeNameEt.error = "请填写店铺名称"
                    storeNameEt.requestFocus()
                    return@createDialogActionRow
                }
                if (needEval && evaluationBytes == null) {
                    updateStatusLabel(evalStatus, "请先选择评价截图")
                    return@createDialogActionRow
                }
                dialog.dismiss()
                evaluationStatusUpdater = null
                storeAddressStatusUpdater = null
                submit(capture, orderId, storeName, address, evaluationBytes, storeAddressBytes)
            },
        )
        layout.addView(
            btnRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18)
            }
        )

        dialog = createCardDialog(ScrollView(this).apply { addView(layout) })
        dialog.setOnDismissListener {
            evaluationStatusUpdater = null
            storeAddressStatusUpdater = null
        }
        dialog.show()
    }

    /** 官方 isNeedEvaluate：store_promotion.rebate_condition != no_comment（"无需反馈"以外都算需要评价）。 */
    private fun needsEvaluation(rebate: String): Boolean = !rebate.contains("无需")

    private fun submit(
        capture: OrderPageCapture,
        platformOrderId: String,
        storeName: String,
        storeAddress: String,
        evaluationScreenshot: ByteArray?,
        storeAddressScreenshot: ByteArray? = null,
    ) {
        captureButton.isEnabled = false
        statusText.text = "开始提交..."
        lifecycleScope.launch {
            val manager = AutoReviewManager(applicationContext)
            val result = manager.submit(
                order.copy(platformOrderId = platformOrderId),
                capture,
                platformOrderId,
                storeName,
                storeAddress,
                evaluationScreenshot = evaluationScreenshot,
                storeAddressScreenshot = storeAddressScreenshot,
            ) { msg ->
                withContext(Dispatchers.Main) { statusText.text = msg }
            }
            captureButton.isEnabled = true
            statusText.text = result.message

            val card = LinearLayout(this@OrderWebActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(20), dp(20), dp(20))
            }
            val titleRow = LinearLayout(this@OrderWebActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                createBadgeView(
                    label = if (result.ok) "提交成功" else "待处理",
                    textColor = if (result.ok) 0xFF145C49.toInt() else 0xFFE07252.toInt(),
                    bgColor = if (result.ok) 0xFFDFF4EC.toInt() else 0xFFFEEFE9.toInt(),
                )
            )
            titleRow.addView(
                TextView(this@OrderWebActivity).apply {
                    text = if (result.ok) "凭证已提交" else "凭证提交未完成"
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(0xFF1E2B27.toInt())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                }
            )
            card.addView(titleRow)
            card.addView(
                TextView(this@OrderWebActivity).apply {
                    text = result.message
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(0xFF1E2B27.toInt())
                    setLineSpacing(0f, 1.25f)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12)
                }
            )
            val detailText = result.detail.takeLast(2500).trim()
            if (detailText.isNotEmpty()) {
                val maxScrollH = dp(220)
                val detailScroll = object : ScrollView(this@OrderWebActivity) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val capped = View.MeasureSpec.makeMeasureSpec(maxScrollH, View.MeasureSpec.AT_MOST)
                        super.onMeasure(widthMeasureSpec, capped)
                    }
                }.apply {
                    background = roundedBg(0xFFF4F8F6.toInt(), 14f)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    addView(TextView(this@OrderWebActivity).apply {
                        text = detailText
                        textSize = 11.5f
                        setTextColor(0xFF637670.toInt())
                        setLineSpacing(0f, 1.25f)
                    })
                }
                card.addView(
                    detailScroll,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(10)
                    }
                )
            }
            lateinit var resultDialog: AlertDialog
            val btnRow = createDialogActionRow(
                negativeLabel = "留在此页",
                positiveLabel = "完成",
                onNegative = { resultDialog.dismiss() },
                onPositive = {
                    resultDialog.dismiss()
                    if (result.ok) {
                        // 自动审核提交成功：本地标记已提交凭证，凭证截止提醒不再推送该订单。
                        // 用进程级 scope 而非 lifecycleScope：随后立刻 finish()，生命周期协程会被取消
                        kotlinx.coroutines.CoroutineScope(
                            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
                        ).launch {
                            try {
                                val dao = AppDatabase.getInstance(applicationContext).grabbedOrderDao()
                                dao.getById(order.promotionOrderId)?.let {
                                    dao.update(it.copy(voucherSubmitTime = System.currentTimeMillis()))
                                }
                            } catch (_: Exception) {
                            }
                        }
                        setResult(RESULT_OK)
                        finish()
                    }
                },
            )
            card.addView(
                btnRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(16)
                }
            )
            resultDialog = createCardDialog(card)
            resultDialog.show()
        }
    }

    /** 平台 cookie 里的 userId 可能是纯数字、URL 编码串或 {"data":{"userId":...}} JSON。 */
    private fun normalizePlatformUserId(raw: String): String {
        if (raw.isBlank()) return ""
        if (raw.matches(Regex("\\d+"))) return raw
        try {
            val decoded = java.net.URLDecoder.decode(raw, "UTF-8")
            if (decoded.matches(Regex("\\d+"))) return decoded
            val obj = JSONObject(decoded)
            val uid = obj.optJSONObject("data")?.optString("userId")
                ?: obj.optString("userId")
            if (uid.isNotBlank()) return uid
        } catch (_: Exception) {}
        return raw
    }

    private fun parseOrderId(text: String, known: String, url: String): String {
        // 官方 getOrderId()：商超取 order_id，普通外卖取 mtOrderViewId；URL 最可靠
        try {
            val uri = android.net.Uri.parse(url)
            for (key in PlatformAdapters.orderIdUrlKeys(order.storePlatform)) {
                val v = uri.getQueryParameter(key)
                if (v != null && isPlatformOrderId(v)) return v
            }
        } catch (_: Exception) {}
        // 页面文本里的“订单号”可能被空格/换行拆开
        val compact = text.replace(Regex("(?<=\\d)\\s+(?=\\d)"), "")
        val patterns = listOf(
            Regex("(?:订单号|订单编号|orderId|order_id)[：:\\s\"']*([0-9]{10,30})", RegexOption.IGNORE_CASE),
            Regex("\\b([0-9]{15,30})\\b")
        )
        for (p in patterns) {
            p.find(compact)?.groupValues?.getOrNull(1)?.let {
                if (isPlatformOrderId(it)) return it
            }
        }
        return if (isPlatformOrderId(known)) known else ""
    }

    /**
     * 从页面 HTML 的内嵌 JSON 里扫平台订单号兜底：
     * 京东折叠详情的文本读不到时，__INITIAL_STATE__ 等内嵌数据里通常还有 orderId。
     * key 按京东订单数据常见命名；命中后仍走 isPlatformOrderId 过滤
     * （排除小蚕自己的 21 位日期单号）。
     */
    private fun parseOrderIdFromHtml(html: String): String {
        val p = Regex(
            "\"(?:orderId|order_id|orderid|orderNo|order_no|jdOrderId|orderCode)\"\\s*:\\s*\"?(\\d{8,32})",
            RegexOption.IGNORE_CASE
        )
        for (m in p.findAll(html)) {
            val v = m.groupValues.getOrNull(1) ?: continue
            if (isPlatformOrderId(v)) return v
        }
        return ""
    }

    /**
     * 小蚕自己的订单号形如 202601010000000000001（21 位，前 8 位是日期），
     * 不能当外卖平台单号。美团单号通常是 19 位数字。
     */
    private fun isPlatformOrderId(id: String): Boolean {
        if (!id.matches(Regex("\\d{10,30}"))) return false
        if (id == order.promotionOrderId.toString()) return false
        if (id.length >= 20) {
            val y = id.substring(0, 4).toIntOrNull() ?: 0
            val m = id.substring(4, 6).toIntOrNull() ?: 0
            val d = id.substring(6, 8).toIntOrNull() ?: 0
            if (y in 2020..2100 && m in 1..12 && d in 1..31) return false
        }
        return true
    }

    private fun parseStoreAddress(text: String): String {
        val patterns = listOf(
            Regex("商家地址[：:\\s]*([^\\n]{4,120})"),
            Regex("店铺地址[：:\\s]*([^\\n]{4,120})"),
            Regex("门店地址[：:\\s]*([^\\n]{4,120})")
        )
        for (p in patterns) {
            p.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }
        }
        // 兜底：含“地址”但不含“收货”的行
        return text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.contains("地址") && !it.contains("收货") && it.length in 6..120 }
            ?.substringAfter("地址")
            ?.trimStart('：', ':', ' ')
            ?.trim()
            ?: ""
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
}