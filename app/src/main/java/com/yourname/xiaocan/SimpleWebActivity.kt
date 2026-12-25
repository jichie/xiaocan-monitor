package com.yourname.xiaocan

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat

/**
 * 极简 WebView 容器：为「我的」页提现等 H5 场景服务。
 *
 * 为什么存在：官方 com.realtech.logic.feature.user.action.WithdrawAction$execute$1
 * 的提现动作是应用内路由 createNavigateEffect("/withdraw")（canEnterWithdrawPage
 * 为 false 时改开客服 H5）。本 App 没有官方路由表，直接用官方 web 域名承载 /withdraw，
 * 打不开（404/主文档加载失败）时自动回退到客服 H5。
 */
class SimpleWebActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private var loading: ProgressBar? = null
    /** 回退只做一次：避免客服页自身再报错时循环跳转 */
    private var fallbackLoaded = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        val fallback = intent.getStringExtra(EXTRA_FALLBACK_URL)

        webView = WebView(this)
        webView.settings.apply {
            // 官方提现页是动态 H5（登录态/余额渲染都依赖 JS），不开 JS 只会白屏
            javaScriptEnabled = true
            domStorageEnabled = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density + 0.5f).toInt()
        fun pillBg(fill: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f * density
            setColor(fill)
        }

        loading = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(0xFF0EA586.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val backBtn = TextView(this).apply {
            text = "←"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(0xFF18201E.toInt())
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), pillBg(0xFFF2F5F4.toInt()))
                addState(intArrayOf(), pillBg(Color.TRANSPARENT))
            }
            contentDescription = "返回"
            setOnClickListener {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(34), dp(34)))
        topBar.addView(
            TextView(this).apply {
                text = "提现 / 客服"
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF18201E.toInt())
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        )
        val refreshBtn = Button(this).apply {
            text = "刷新"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setAllCaps(false)
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setTextColor(0xFF16A37F.toInt())
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), pillBg(0xFFE6F7F2.toInt()))
                addState(intArrayOf(), pillBg(Color.TRANSPARENT))
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { webView.reload() }
        }
        topBar.addView(refreshBtn)

        val divider = android.view.View(this).apply {
            setBackgroundColor(0xFFEDF1EF.toInt())
        }

        val webContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(
                webView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            addView(loading)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1)))
            addView(webContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                loading?.visibility = android.view.View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, u: String?) {
                loading?.visibility = android.view.View.GONE
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url ?: return false
                // 官方 H5 会拉起微信支付/小程序等私有 scheme，WebView 无法加载，
                // 交系统 Intent 处理；打不开也吞掉，避免留在错误页
                if (u.scheme == "http" || u.scheme == "https") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            /** 主文档网络级失败（DNS/断网等）：/withdraw 路由不存在时也走这里兜底回退 */
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) tryFallback(fallback)
            }

            /** 主文档 4xx/5xx：/withdraw 若未在该域名部署会返回 404，回退客服 H5 */
            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                    tryFallback(fallback)
                }
            }
        }

        // 返回键：WebView 内有历史（H5 内部跳转）先回退，否则关闭页面
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })

        webView.loadUrl(url)
    }

    private fun tryFallback(fallback: String?) {
        if (fallbackLoaded || fallback.isNullOrEmpty()) return
        fallbackLoaded = true
        // 回调来自 WebView 内部线程体系，loadUrl 回到主线程执行更稳
        webView.post { webView.loadUrl(fallback) }
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_FALLBACK_URL = "extra_fallback_url"

        /** 官方 web H5 基址（项目内无既有常量，取官方 web 域名） */
        private const val WEB_BASE = "https://web.xinyifm.cn"

        /**
         * 提现页 URL：官方 WithdrawAction 携带 silk_id 与 from_source=withdrawal；
         * 省市区（p/c/d）官方取自定位模块，本 App 地址表只存坐标/城市码，
         * 拿不到真实省市区就不伪造，只带必填参数。
         */
        fun withdrawUrl(silkId: Int): String =
            "$WEB_BASE/withdraw?silk_id=$silkId&from_source=withdrawal"

        /** /withdraw 打不开时的客服 H5 回退（service_type=1，同样带 from_source） */
        fun kefuFallbackUrl(silkId: Int): String =
            "$WEB_BASE/subpack/mine/pages/newKefuH5/index?service_type=1&silk_id=$silkId&from_source=withdrawal"
    }
}
