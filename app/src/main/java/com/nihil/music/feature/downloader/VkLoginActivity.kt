package com.nihil.music.feature.downloader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.nihil.music.shared.SongKey

/**
 * Dedicated native Activity for VK WebView login.
 * Using a real Activity with adjustResize + classic View hierarchy avoids Compose Dialog
 * viewport shifts and broken keyboard/verification-code input on MIUI / HyperOS.
 */
class VkLoginActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private lateinit var rootLayout: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var saveBtn: Button
    private lateinit var progressBar: ProgressBar
    private var sessionDetected = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dp = resources.displayMetrics.density
        fun Int.dp(): Int = (this * dp).toInt()

        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#070D0E"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val root = rootLayout
        // Apply system bar + IME insets directly on the root LinearLayout
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.updatePadding(
                top = sysBars.top,
                bottom = maxOf(sysBars.bottom, ime.bottom),
            )
            insets
        }

        // Top toolbar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0C1618"))
            setPadding(8.dp(), 10.dp(), 8.dp(), 8.dp())
        }

        val backBtn = makePillButton("←", "#172A2E", "#EAF4F3", 16f) {
            if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else finish()
        }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10.dp(), 0, 8.dp(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleView = TextView(this).apply {
            text = "Вход в VK"
            setTextColor(Color.parseColor("#EAF4F3"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        statusView = TextView(this).apply {
            text = "Войди по номеру/коду, затем нажми «Сохранить»"
            setTextColor(Color.parseColor("#9EB5B3"))
            textSize = 12f
            maxLines = 2
        }
        titleBlock.addView(titleView)
        titleBlock.addView(statusView)

        val closeBtn = makePillButton("✕", "#172A2E", "#EAF4F3", 15f) { finish() }
        header.addView(backBtn)
        header.addView(titleBlock)
        header.addView(closeBtn)

        // Action row
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0C1618"))
            setPadding(10.dp(), 0, 10.dp(), 8.dp())
        }
        val vkLoginBtn = makePillButton("VK Вход", "#153035", "#EAF4F3", 12f) {
            webView.loadUrl("https://m.vk.com/login")
        }
        val vkIdBtn = makePillButton("VK ID", "#153035", "#EAF4F3", 12f) {
            webView.loadUrl("https://id.vk.com/auth")
        }
        val switchBtn = makePillButton("Сменить", "#153035", "#D9C08C", 12f) {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies {
                cm.flush()
                WebStorage.getInstance().deleteAllData()
                sessionDetected = false
                updateSaveButton()
                statusView.text = "Cookies очищены — войди заново"
                statusView.setTextColor(Color.parseColor("#9EB5B3"))
                webView.clearCache(true)
                webView.loadUrl("https://m.vk.com/login")
            }
        }
        val manualBtn = makePillButton("Cookies", "#153035", "#4FD1C5", 12f) {
            showManualCookiesDialog()
        }
        listOf(vkLoginBtn, vkIdBtn, switchBtn, manualBtn).forEach { btn ->
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                34.dp(),
            ).apply { rightMargin = 6.dp() }
            btn.layoutParams = lp
            actions.addView(btn)
        }

        // Full-width save bar
        val saveContainer = LinearLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0C1618"))
            setPadding(10.dp(), 0, 10.dp(), 10.dp())
        }
        saveBtn = Button(this).apply {
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                44.dp(),
            )
            setOnClickListener {
                CookieManager.getInstance().flush()
                val cookies = collectAllVkCookies()
                if (cookies.isNotBlank()) {
                    setResult(
                        Activity.RESULT_OK,
                        Intent().putExtra(EXTRA_COOKIES, cookies),
                    )
                    finish()
                } else {
                    Toast.makeText(this@VkLoginActivity, "Сначала войди в аккаунт VK", Toast.LENGTH_SHORT).show()
                }
            }
        }
        saveContainer.addView(saveBtn)
        updateSaveButton()

        // Progress bar
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                3.dp(),
            )
            visibility = View.GONE
        }

        // Real native WebView using the system Chrome WebView UA (prevents VK mobile layout breaks)
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            setBackgroundColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                // Keep native system viewport & scaling so VK ID code input stays centered and never shifts
                useWideViewPort = false
                loadWithOverviewMode = false
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    if (scheme == "http" || scheme == "https") return false

                    // Support opening installed VK app for intent:// / vk:// links when user explicitly taps it
                    return runCatching {
                        val intent = if (scheme == "intent") {
                            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                                component = null
                                selector = null
                            }
                        } else {
                            Intent(Intent.ACTION_VIEW, uri).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                            }
                        }
                        if (intent.resolveActivity(packageManager) != null) {
                            startActivity(intent)
                            Toast.makeText(
                                this@VkLoginActivity,
                                "Если вход вернёт в браузер — вставь Cookie через кнопку «Cookies»",
                                Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            Toast.makeText(
                                this@VkLoginActivity,
                                "Клиент VK не найден — нажми × и войди по номеру/коду",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        true
                    }.getOrDefault(true)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    CookieManager.getInstance().flush()
                    val cookies = collectAllVkCookies()
                    if (SongKey.hasVkAuthCookie(cookies)) {
                        sessionDetected = true
                        statusView.text = "Вход выполнен — нажми «Сохранить вход»!"
                        statusView.setTextColor(Color.parseColor("#34D399"))
                        updateSaveButton()
                    }
                }
            }
        }

        root.addView(header)
        root.addView(actions)
        root.addView(saveContainer)
        root.addView(progressBar)
        root.addView(webView)
        setContentView(root)

        val initial = collectAllVkCookies()
        if (SongKey.hasVkAuthCookie(initial)) {
            sessionDetected = true
            statusView.text = "Сессия найдена — нажми «Сохранить вход»"
            statusView.setTextColor(Color.parseColor("#34D399"))
            updateSaveButton()
        }
        webView.loadUrl("https://m.vk.com/login")
    }

    private fun makePillButton(
        label: String,
        bgHex: String,
        textHex: String,
        textSizeSp: Float,
        onClick: () -> Unit,
    ): TextView {
        val dp = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = textSizeSp
            gravity = Gravity.CENTER
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 10 * dp
            }
            setOnClickListener { onClick() }
        }
    }

    private fun updateSaveButton() {
        val dp = resources.displayMetrics.density
        saveBtn.text = if (sessionDetected) "✓ Сохранить вход" else "Сохранить сессию"
        saveBtn.setTextColor(Color.parseColor(if (sessionDetected) "#070D0E" else "#EAF4F3"))
        saveBtn.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (sessionDetected) "#34D399" else "#147D7B"))
            cornerRadius = 12 * dp
        }
    }

    private fun showManualCookiesDialog() {
        val input = EditText(this).apply {
            hint = "remixsid=...; ..."
            minLines = 3
            maxLines = 6
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("Вставить cookies VK")
            .setMessage("Вставь заголовок Cookie из браузера (Chrome/Kiwi/ПК), где есть remixsid=...")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val raw = SongKey.sanitizeCookieHeader(input.text.toString())
                if (raw.isNotBlank()) {
                    setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_COOKIES, raw))
                    finish()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            runCatching {
                webView.stopLoading()
                webView.webViewClient = WebViewClient()
                if (::rootLayout.isInitialized) {
                    rootLayout.removeView(webView)
                }
                webView.destroy()
            }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_COOKIES = "extra_vk_cookies"

        private val VK_DOMAINS = listOf(
            "https://vk.com",
            "https://m.vk.com",
            "https://vk.ru",
            "https://m.vk.ru",
            "https://id.vk.com",
            "https://id.vk.ru",
        )

        private fun collectAllVkCookies(): String {
            val cm = CookieManager.getInstance()
            val map = linkedMapOf<String, String>()
            VK_DOMAINS.forEach { domain ->
                cm.getCookie(domain)
                    ?.split(";")
                    ?.map { it.trim() }
                    ?.filter { it.contains("=") }
                    ?.forEach { pair ->
                        val idx = pair.indexOf('=')
                        val name = pair.substring(0, idx).trim()
                        val value = pair.substring(idx + 1).trim()
                        if (name.isNotEmpty() && value.isNotEmpty()) {
                            map[name] = value
                        }
                    }
            }
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
    }
}
