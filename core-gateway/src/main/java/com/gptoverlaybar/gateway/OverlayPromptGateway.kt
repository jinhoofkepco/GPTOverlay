package com.gptoverlaybar.gateway

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

class OverlayPromptGateway(context: Context) : GatewayController {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val cookieManager = CookieManager.getInstance()
    private var panelView: View? = null
    private var webContainer: FrameLayout? = null
    private var webView: WebView? = null
    private var attached = false
    private var initialPageRequested = false
    private var pendingSend: CompletableDeferred<Unit>? = null
    private var expectedPrompt: String = ""
    private var autoReloadedAfterHttp431 = false

    private val panelParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    }

    override fun openPanel() {
        runOnMain { openPanelOnMain() }
    }

    override fun closePanel() {
        runOnMain { closePanelOnMain() }
    }

    override suspend fun send(prompt: String, imageBase64: String?) {
        withContext(Dispatchers.Main.immediate) {
            if (!Settings.canDrawOverlays(appContext)) {
                throw IllegalStateException("WebView 패널을 표시할 오버레이 권한이 없습니다.")
            }
            check(pendingSend == null) { "A gateway send is already in progress" }
            openPanelOnMain()
            waitForVisibleComposer()
            val deferred = CompletableDeferred<Unit>()
            pendingSend = deferred
            expectedPrompt = prompt
            val javascript = PINNED_INJECTION_TEMPLATE
                .replace("%INPUT%", GptSelectors.INPUT)
                .replace("%SEND%", GptSelectors.SEND)
                .replace("%B64%", imageBase64?.let(JSONObject::quote) ?: "null")
                .replace("%PROMPT%", JSONObject.quote(prompt))
            DebugLog.d(
                "GptGateway",
                "injecting prompt chars=${prompt.length} image=${imageBase64 != null}"
            )
            requireNotNull(webView).evaluateJavascript(javascript) {
                startPromptPresenceGuard(prompt, deferred)
            }
            try {
                withTimeout(SEND_TIMEOUT_MS) { deferred.await() }
            } finally {
                if (pendingSend === deferred) pendingSend = null
                expectedPrompt = ""
            }
        }
    }

    override suspend fun query(
        prompt: String,
        imageBase64: String?,
        timeoutMs: Long,
    ): GatewayResponse = withContext(Dispatchers.Main.immediate) {
        if (!Settings.canDrawOverlays(appContext)) {
            throw IllegalStateException("WebView 패널을 표시할 오버레이 권한이 없습니다.")
        }
        openPanelOnMain()
        waitForVisibleComposer()
        val before = readResponseSnapshot()
        DebugLog.d(
            "GptGateway",
            "query start beforeCount=${before.assistantCount} beforeChars=${before.text.length} image=${imageBase64 != null}"
        )
        send(prompt, imageBase64)

        val startedAt = android.os.SystemClock.elapsedRealtime()
        var lastText = ""
        var lastChangeAt = startedAt
        var lastWaitLogAt = 0L
        delay(RESPONSE_INITIAL_DELAY_MS)
        while (android.os.SystemClock.elapsedRealtime() - startedAt < timeoutMs) {
            val snapshot = readResponseSnapshot()
            val now = android.os.SystemClock.elapsedRealtime()
            if (snapshot.text != lastText) {
                lastText = snapshot.text
                lastChangeAt = now
            }
            val hasNew = ResponseCompletionDetector.isNew(before, snapshot)
            val completion = ResponseCompletionDetector.completion(
                snapshot = snapshot,
                hasNewResponse = hasNew,
                quietMs = now - lastChangeAt,
                stableMs = RESPONSE_STABLE_MS,
            )
            if (completion != null) {
                val responseHtml = readLatestResponseHtml().takeIf { it.isNotBlank() }
                DebugLog.d(
                    "GptGateway",
                    "query completed mode=$completion count=${snapshot.assistantCount} " +
                        "chars=${snapshot.text.length} htmlChars=${responseHtml?.length ?: 0}"
                )
                return@withContext GatewayResponse(
                    text = snapshot.text,
                    assistantCount = snapshot.assistantCount,
                    completion = completion,
                    html = responseHtml,
                )
            }
            if (hasNew && now - lastWaitLogAt >= RESPONSE_LOG_INTERVAL_MS) {
                lastWaitLogAt = now
                DebugLog.d(
                    "GptGateway",
                    "query waiting chars=${snapshot.text.length} actions=${snapshot.actionsReady} " +
                        "stop=${snapshot.stopVisible} uploading=${snapshot.uploadingVisible} quietMs=${now - lastChangeAt}"
                )
            }
            delay(RESPONSE_POLL_MS)
        }
        DebugLog.e("GptGateway", "query timeout partialChars=${lastText.length}")
        throw GatewayResponseTimeoutException(lastText)
    }

    override fun checkSelectors() {
        runOnMain {
            val current = webView
            if (current == null) {
                DebugLog.e("GptSelectors", "WebView is not initialized")
                return@runOnMain
            }
            val script = """
                (function() {
                  function matched(list) {
                    const selectors = list.split(',').map(s => s.trim());
                    for (const selector of selectors) {
                      try { if (document.querySelector(selector)) return selector; } catch (_) {}
                    }
                    return null;
                  }
                  return JSON.stringify({input: matched(${JSONObject.quote(GptSelectors.INPUT)}), send: matched(${JSONObject.quote(GptSelectors.SEND)})});
                })();
            """.trimIndent()
            current.evaluateJavascript(script) { raw ->
                try {
                    val jsonText = JSONTokener(raw).nextValue() as? String ?: raw
                    val result = JSONObject(jsonText)
                    val input = if (result.isNull("input")) {
                        "못찾음"
                    } else {
                        result.optString("input").ifBlank { "못찾음" }
                    }
                    val send = if (result.isNull("send")) {
                        "못찾음"
                    } else {
                        result.optString("send").ifBlank { "못찾음" }
                    }
                    DebugLog.d("GptSelectors", "INPUT 찾음=${input != "못찾음"} selector=$input")
                    DebugLog.d("GptSelectors", "SEND 찾음=${send != "못찾음"} selector=$send")
                } catch (tr: Throwable) {
                    DebugLog.e("GptSelectors", "selector result parse failed raw=$raw", tr)
                }
            }
            current.evaluateJavascript(RESPONSE_SNAPSHOT_SCRIPT) { raw ->
                try {
                    val jsonText = JSONTokener(raw).nextValue() as? String ?: raw
                    val result = JSONObject(jsonText)
                    DebugLog.d(
                        "GptSelectors",
                        "ASSISTANT count=${result.optInt("assistantCount")} chars=${result.optString("text").length} " +
                            "actions=${result.optBoolean("actionsReady")} stop=${result.optBoolean("stopVisible")} " +
                            "uploading=${result.optBoolean("uploadingVisible")}"
                    )
                } catch (tr: Throwable) {
                    DebugLog.e("GptSelectors", "assistant snapshot parse failed raw=$raw", tr)
                }
            }
        }
    }

    override fun destroy() {
        runOnMain {
            pendingSend?.completeExceptionally(IllegalStateException("Gateway destroyed"))
            pendingSend = null
            closePanelOnMain()
            webContainer?.removeAllViews()
            webView?.apply {
                removeJavascriptInterface(BRIDGE_NAME)
                stopLoading()
                destroy()
            }
            webView = null
            panelView = null
            webContainer = null
            initialPageRequested = false
            DebugLog.d("GptGateway", "destroyed")
        }
    }

    private fun openPanelOnMain() {
        if (!Settings.canDrawOverlays(appContext)) {
            DebugLog.e("GptGateway", "overlay permission missing")
            return
        }
        ensurePanel()
        panelParams.flags = panelParams.flags and
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        val view = requireNotNull(panelView)
        try {
            if (!attached) {
                windowManager.addView(view, panelParams)
                attached = true
            } else {
                windowManager.updateViewLayout(view, panelParams)
            }
            view.visibility = View.VISIBLE
            DebugLog.d("GptGateway", "panel opened focusable=true")
        } catch (tr: Throwable) {
            DebugLog.e("GptGateway", "failed to open panel", tr)
        }
    }

    private fun closePanelOnMain() {
        val view = panelView ?: return
        panelParams.flags = panelParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try {
            if (attached) {
                windowManager.updateViewLayout(view, panelParams)
                windowManager.removeView(view)
                attached = false
            }
            view.visibility = View.GONE
            cookieManager.flush()
            DebugLog.d("GptGateway", "panel closed focusable=false")
        } catch (tr: Throwable) {
            DebugLog.e("GptGateway", "failed to close panel", tr)
        }
    }

    private fun ensurePanel() {
        if (panelView != null && webView != null) return
        val root = LayoutInflater.from(appContext).inflate(R.layout.gateway_panel, null)
        val container = root.findViewById<FrameLayout>(R.id.webContainer)
        root.findViewById<ImageButton>(R.id.closeButton).setOnClickListener { closePanel() }
        panelView = root
        webContainer = container
        buildWebView(container)
        DebugLog.d("GptGateway", "panel and retained WebView created")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(container: FrameLayout) {
        val next = WebView(appContext).apply {
            setBackgroundColor(Color.rgb(10, 13, 16))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    offscreenPreRaster = true
                }
            }
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            addJavascriptInterface(GptBridge(), BRIDGE_NAME)
            webViewClient = gatewayWebViewClient()
            webChromeClient = gatewayChromeClient()
        }
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(next, true)
        container.removeAllViews()
        container.addView(next)
        webView = next
        if (!initialPageRequested) {
            initialPageRequested = true
            next.loadUrl(CHATGPT_URL)
            DebugLog.d("GptGateway", "loading $CHATGPT_URL")
        }
    }

    private fun gatewayWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            cookieManager.flush()
            DebugLog.d("GptGateway", "page finished url=$url")
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (request.isForMainFrame) {
                DebugLog.e(
                    "GptGateway",
                    "main frame error code=${error.errorCode} description=${error.description}"
                )
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            if (request.isForMainFrame || errorResponse.statusCode == 431) {
                DebugLog.e(
                    "GptGateway",
                    "http error status=${errorResponse.statusCode} url=${request.url}"
                )
            }
            if (
                request.isForMainFrame &&
                errorResponse.statusCode == 431 &&
                !autoReloadedAfterHttp431
            ) {
                autoReloadedAfterHttp431 = true
                DebugLog.d("GptGateway", "HTTP 431 recovery about:blank -> chatgpt.com")
                view.post {
                    view.loadUrl("about:blank")
                    view.postDelayed({ view.loadUrl(CHATGPT_URL) }, 800)
                }
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            DebugLog.e("GptGateway", "SSL error primary=${error.primaryError}")
            handler.cancel()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            DebugLog.e(
                "GptGateway",
                "renderer gone crashed=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()}"
            )
            pendingSend?.completeExceptionally(IllegalStateException("WebView renderer stopped"))
            pendingSend = null
            webContainer?.removeView(view)
            view.destroy()
            webView = null
            initialPageRequested = false
            webContainer?.let(::buildWebView)
            return true
        }
    }

    private fun gatewayChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            DebugLog.d(
                "GptGateway",
                "new WebView window blocked dialog=$isDialog userGesture=$isUserGesture"
            )
            return false
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                DebugLog.e(
                    "GptWebConsole",
                    "${consoleMessage.message()} @${consoleMessage.lineNumber()}"
                )
            }
            return super.onConsoleMessage(consoleMessage)
        }
    }

    private suspend fun waitForVisibleComposer() {
        repeat(COMPOSER_WAIT_ATTEMPTS) { attempt ->
            val visible = evaluateJavascript(
                """
                    (function() {
                      const nodes = Array.from(document.querySelectorAll(${JSONObject.quote(GptSelectors.INPUT)}));
                      return nodes.some(function(node) {
                        const r = node.getBoundingClientRect();
                        const s = window.getComputedStyle(node);
                        return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
                      });
                    })();
                """.trimIndent()
            ) == "true"
            if (visible) {
                DebugLog.d("GptGateway", "visible composer ready attempt=${attempt + 1}")
                return
            }
            delay(COMPOSER_WAIT_DELAY_MS)
        }
        DebugLog.e("GptGateway", "composer not found after wait")
        throw IllegalStateException("composer not found")
    }

    private fun startPromptPresenceGuard(
        prompt: String,
        send: CompletableDeferred<Unit>
    ) {
        val script = buildPromptPresenceGuardScript(prompt)
        val guard = object : Runnable {
            override fun run() {
                if (!send.isActive || pendingSend !== send) return
                val current = webView ?: return
                current.evaluateJavascript(script) { raw ->
                    val status = runCatching {
                        JSONTokener(raw).nextValue() as? String
                    }.getOrNull().orEmpty()
                    when (status) {
                        "restored" -> DebugLog.d(
                            "GptGateway",
                            "prompt restored after composer DOM change"
                        )
                        "no-editor" -> DebugLog.d("GptGateway", "prompt guard waiting for editor")
                    }
                    if (send.isActive && pendingSend === send) {
                        mainHandler.postDelayed(this, PROMPT_GUARD_INTERVAL_MS)
                    }
                }
            }
        }
        mainHandler.postDelayed(guard, PROMPT_GUARD_FIRST_DELAY_MS)
    }

    private fun buildPromptPresenceGuardScript(prompt: String): String {
        val promptJson = JSONObject.quote(prompt)
        val selectorsJson = JSONObject.quote(GptSelectors.INPUT)
        return """
            (function(expected) {
              function visible(el) {
                if (!el) return false;
                const r = el.getBoundingClientRect(); const s = getComputedStyle(el);
                return r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 &&
                  r.top < innerHeight && r.left < innerWidth && s.visibility !== 'hidden' && s.display !== 'none';
              }
              const nodes = Array.from(document.querySelectorAll($selectorsJson));
              const visibleNodes = nodes.filter(visible);
              const el = visibleNodes.length ? visibleNodes[visibleNodes.length - 1] : nodes[nodes.length - 1];
              if (!el) return 'no-editor';
              const current = ('value' in el) ? String(el.value || '') : String(el.innerText || el.textContent || '');
              const prefix = expected.slice(0, Math.min(30, expected.length));
              const tail = expected.slice(Math.max(0, expected.length - 30));
              if (current.includes(prefix) && current.includes(tail)) return 'present';
              el.focus();
              if ('value' in el) {
                const descriptor = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');
                if (descriptor && descriptor.set) descriptor.set.call(el, expected); else el.value = expected;
              } else {
                el.innerHTML = '';
                const selection = getSelection(); const range = document.createRange();
                range.selectNodeContents(el); range.collapse(true);
                selection.removeAllRanges(); selection.addRange(range);
                let inserted = false;
                try { inserted = document.execCommand('insertText', false, expected); } catch (_) {}
                if (!inserted) el.textContent = expected;
              }
              el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:expected}));
              el.dispatchEvent(new Event('change', {bubbles:true}));
              return 'restored';
            })($promptJson);
        """.trimIndent()
    }

    private suspend fun evaluateJavascript(script: String): String =
        suspendCancellableCoroutine { continuation ->
            val current = webView
            if (current == null) {
                continuation.resume("null")
                return@suspendCancellableCoroutine
            }
            current.evaluateJavascript(script) { result ->
                if (continuation.isActive) continuation.resume(result ?: "null")
            }
        }

    private suspend fun readResponseSnapshot(): ResponseSnapshot {
        val raw = evaluateJavascript(RESPONSE_SNAPSHOT_SCRIPT)
        return try {
            val jsonText = JSONTokener(raw).nextValue() as? String ?: raw
            val obj = JSONObject(jsonText)
            ResponseSnapshot(
                assistantCount = obj.optInt("assistantCount"),
                text = obj.optString("text"),
                hash = obj.optString("hash"),
                actionsReady = obj.optBoolean("actionsReady"),
                stopVisible = obj.optBoolean("stopVisible"),
                uploadingVisible = obj.optBoolean("uploadingVisible"),
            )
        } catch (tr: Throwable) {
            DebugLog.e("GptGateway", "response snapshot parse failed raw=${raw.take(240)}", tr)
            ResponseSnapshot(0, "", "", false, false, false)
        }
    }

    private suspend fun readLatestResponseHtml(): String {
        val raw = evaluateJavascript(LATEST_RESPONSE_HTML_SCRIPT)
        return try {
            (JSONTokener(raw).nextValue() as? String ?: raw).trim()
        } catch (tr: Throwable) {
            DebugLog.e("GptGateway", "response HTML parse failed raw=${raw.take(240)}", tr)
            ""
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private inner class GptBridge {
        @JavascriptInterface
        fun onSent() {
            val promptLength = expectedPrompt.length
            DebugLog.d("GptGateway", "onSent promptChars=$promptLength")
            pendingSend?.complete(Unit)
        }

        @JavascriptInterface
        fun onError(message: String) {
            DebugLog.e("GptGateway", "JavaScript error: $message")
            pendingSend?.completeExceptionally(IllegalStateException(message))
        }
    }

    companion object {
        private const val CHATGPT_URL = "https://chatgpt.com"
        private const val BRIDGE_NAME = "GptBridge"
        private const val SEND_TIMEOUT_MS = 120_000L
        private const val COMPOSER_WAIT_DELAY_MS = 500L
        private const val COMPOSER_WAIT_ATTEMPTS = 60
        private const val PROMPT_GUARD_FIRST_DELAY_MS = 100L
        private const val PROMPT_GUARD_INTERVAL_MS = 250L
        private const val RESPONSE_INITIAL_DELAY_MS = 1_800L
        private const val RESPONSE_POLL_MS = 700L
        private const val RESPONSE_STABLE_MS = 4_000L
        private const val RESPONSE_LOG_INTERVAL_MS = 12_000L

        private val RESPONSE_SNAPSHOT_SCRIPT = """
(function() {
  function visible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    const r = el.getBoundingClientRect(); const s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== "hidden" && s.display !== "none";
  }
  function norm(value) { return String(value || "").replace(/\s+/g, " ").trim(); }
  function label(el) {
    return norm([el && el.innerText, el && el.ariaLabel, el && el.title,
      el && el.getAttribute && el.getAttribute("aria-label"),
      el && el.getAttribute && el.getAttribute("data-testid")].filter(Boolean).join(" "));
  }
  function hash(value) {
    const s = String(value || "");
    return s.length + ":" + s.slice(0, 100) + ":" + s.slice(-180);
  }
  const direct = Array.from(document.querySelectorAll("[data-message-author-role='assistant']"))
    .filter(function(el) { return norm(el.innerText || el.textContent).length > 0; });
  const articles = direct.length ? [] : Array.from(document.querySelectorAll("main article"))
    .filter(function(el) { return norm(el.innerText || el.textContent).length > 0; });
  const assistants = direct.length ? direct : articles;
  const last = assistants.length ? assistants[assistants.length - 1] : null;
  const text = norm(last && (last.innerText || last.textContent));
  const scope = last && (last.closest("[data-testid^='conversation-turn']") || last.closest("article") || last.parentElement);
  const actionWords = /copy|copied|copy-turn-action-button|good response|bad response|regenerate|share|복사|좋아요|싫어요|공유|다시 생성/i;
  const scopedButtons = scope ? Array.from(scope.querySelectorAll("button,[role='button']")) : [];
  const actionsReady = scopedButtons.filter(visible).some(function(el) { return actionWords.test(label(el)); });
  const buttons = Array.from(document.querySelectorAll("button,[role='button']")).filter(visible);
  const labels = buttons.map(label).join("\n");
  return JSON.stringify({
    assistantCount: assistants.length,
    text: text,
    hash: hash(text),
    actionsReady: actionsReady,
    stopVisible: /stop|중지|정지|생성 중지|응답 중지/i.test(labels),
    uploadingVisible: /uploading|첨부 중|업로드|파일을 처리/i.test(labels)
  });
})();
"""

        private val LATEST_RESPONSE_HTML_SCRIPT = """
(function() {
  function norm(value) { return String(value || "").replace(/\s+/g, " ").trim(); }
  const direct = Array.from(document.querySelectorAll("[data-message-author-role='assistant']"))
    .filter(function(el) { return norm(el.innerText || el.textContent).length > 0; });
  const articles = direct.length ? [] : Array.from(document.querySelectorAll("main article"))
    .filter(function(el) { return norm(el.innerText || el.textContent).length > 0; });
  const assistants = direct.length ? direct : articles;
  const last = assistants.length ? assistants[assistants.length - 1] : null;
  if (!last) return "";
  const selector = ".markdown, .prose, [class*='markdown'], [class*='prose']";
  const content = (last.matches && last.matches(selector)) ? last : (last.querySelector(selector) || last);
  const clone = content.cloneNode(true);
  clone.querySelectorAll("script,style,button,svg,canvas,form,input,textarea,select").forEach(function(el) {
    el.remove();
  });
  clone.querySelectorAll("*").forEach(function(el) {
    Array.from(el.attributes || []).forEach(function(attr) {
      const name = String(attr.name || "").toLowerCase();
      if (name === "style" || name === "class" || name === "id" ||
          name.indexOf("data-") === 0 || name.indexOf("on") === 0) {
        el.removeAttribute(attr.name);
      }
    });
    if (el.tagName === "A") {
      const href = String(el.getAttribute("href") || "");
      if (!/^https?:\/\//i.test(href)) el.removeAttribute("href");
      else { el.setAttribute("target", "_blank"); el.setAttribute("rel", "noopener noreferrer"); }
    }
  });
  return clone.innerHTML || "";
})();
"""

        private val PINNED_INJECTION_TEMPLATE = """
(function(promptText, b64) {
  function visible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    const r = el.getBoundingClientRect(); const s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 &&
      r.top < innerHeight && r.left < innerWidth && s.visibility !== "hidden" && s.display !== "none";
  }
  function pick(selector) {
    const all = Array.from(document.querySelectorAll(selector));
    const shown = all.filter(visible);
    return (shown.length ? shown : all).slice(-1)[0] || null;
  }
  function editorText(el) {
    return String(el && ("value" in el ? el.value : (el.innerText || el.textContent)) || "");
  }
  function hasPrompt(el) {
    const value = editorText(el).replace(/\s+/g, " ").trim();
    const expected = String(promptText || "").replace(/\s+/g, " ").trim();
    const prefix = expected.slice(0, Math.min(36, expected.length));
    const tail = expected.slice(Math.max(0, expected.length - 36));
    return !!expected && value.includes(prefix) && value.includes(tail);
  }
  function putPrompt(el) {
    if (!el) return false;
    el.focus();
    if ("value" in el) {
      let proto = Object.getPrototypeOf(el); let descriptor = null;
      while (proto && !descriptor) { descriptor = Object.getOwnPropertyDescriptor(proto, "value"); proto = Object.getPrototypeOf(proto); }
      if (descriptor && descriptor.set) descriptor.set.call(el, promptText); else el.value = promptText;
    } else {
      const range = document.createRange(); const selection = getSelection();
      range.selectNodeContents(el); selection.removeAllRanges(); selection.addRange(range);
      let inserted = false;
      try { inserted = document.execCommand("insertText", false, promptText); } catch (_) {}
      if (!inserted) el.textContent = promptText;
    }
    el.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: promptText }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
    return hasPrompt(el);
  }
  const composer = pick("%INPUT%");
  if (!composer) { GptBridge.onError("composer not found"); return; }
  composer.focus();
  if (b64) {
    const bytes = atob(b64); const arr = new Uint8Array(bytes.length);
    for (let i = 0; i < bytes.length; i++) arr[i] = bytes.charCodeAt(i);
    const dt = new DataTransfer();
    dt.items.add(new File([arr], "screen.png", { type: "image/png" }));
    composer.dispatchEvent(new ClipboardEvent("paste",
      { clipboardData: dt, bubbles: true, cancelable: true }));
  }
  putPrompt(composer);
  let tries = 0;
  const timer = setInterval(function() {
    const activeComposer = pick("%INPUT%");
    if (activeComposer && !hasPrompt(activeComposer)) putPrompt(activeComposer);
    const btn = pick("%SEND%");
    if (btn && !btn.disabled && activeComposer && hasPrompt(activeComposer)) {
      clearInterval(timer); btn.click(); GptBridge.onSent();
    }
    else if (++tries > 180) { clearInterval(timer); GptBridge.onError("send button not ready"); }
  }, 500);
})(%PROMPT%, %B64%);
"""
    }
}
