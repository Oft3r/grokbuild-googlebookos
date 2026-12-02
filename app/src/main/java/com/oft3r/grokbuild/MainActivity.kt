package com.oft3r.grokbuild

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.atomic.AtomicLong
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

class AndroidVmStarter(private val context: Context) : VmStarter {
    override fun startTerminalVm(): Boolean {
        val candidatePackages = listOf(
            "com.android.virtualization.terminal",
            "com.google.android.virtualization.terminal"
        )
        for (pkg in candidatePackages) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                return try {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }

    override fun bringLauncherToFront() {
        try {
            val am = context.getSystemService(ActivityManager::class.java)
            am?.appTasks?.firstOrNull()?.moveToFront()
        } catch (_: Exception) {
        }
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}

class AndroidClipboardBridge(private val context: Context) {
    @JavascriptInterface
    fun readText(): String {
        return try {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return ""
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    @JavascriptInterface
    fun writeText(text: String?) {
        if (text == null) return
        try {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return
            cm.setPrimaryClip(ClipData.newPlainText("Grok Build", text))
        } catch (_: Exception) {
        }
    }
}

class AndroidHostBridge(
    private val context: Context,
    private val onDomHover: () -> Unit = {}
) {
    @JavascriptInterface
    fun openExternalUrl(rawUrl: String?) {
        if (!DeepLinkHelper.isSupportedExternalHttpUrl(rawUrl)) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    @JavascriptInterface
    fun notifyDomHover() {
        onDomHover()
    }
}

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: GrokLauncherViewModel
    private var webViewRef: WebView? = null
    private val lastDomHoverUptimeMs = AtomicLong(0L)
    private var lastNativeHoverSentMs = 0L
    private var lastNativeHoverPoint: NormalizedPoint? = null
    private val webViewWindowLoc = IntArray(2)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        viewModel = GrokLauncherViewModel(
            probe = HttpServerProbe(),
            vmStarter = AndroidVmStarter(applicationContext),
            deepLinkForwarder = HttpDeepLinkForwarder()
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })

        viewModel.onDeepLinkReceived(intent?.dataString)
        viewModel.connectAndLaunch()

        setContent {
            GrokBuildTheme {
                val state by viewModel.uiState.collectAsState()
                GrokBuildScreen(
                    uiState = state,
                    onRetry = { viewModel.connectAndLaunch() },
                    onOpenTerminal = { viewModel.openTerminalManually() },
                    onWebViewCreated = { webViewRef = it },
                    onDomHover = { lastDomHoverUptimeMs.set(SystemClock.uptimeMillis()) }
                )
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP ||
            ev.actionMasked == MotionEvent.ACTION_POINTER_UP ||
            ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            // Immediately re-arm native hover fallback after clicks in case Android WebView drops DOM mousemove.
            lastDomHoverUptimeMs.set(0L)
            lastNativeHoverPoint = null
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                lastDomHoverUptimeMs.set(0L)
                lastNativeHoverPoint = null
            }
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE -> {
                if (ev.buttonState == 0) {
                    forwardNativeHoverIfNeeded(ev)
                }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    internal fun forwardNativeHoverIfNeeded(ev: MotionEvent) {
        val wv = webViewRef ?: return
        if (!wv.isAttachedToWindow || wv.width <= 0 || wv.height <= 0) return

        val now = SystemClock.uptimeMillis()
        if (now - lastDomHoverUptimeMs.get() < HoverCoordinateHelper.DOM_HOVER_ACTIVE_WINDOW_MS) {
            return
        }
        if (now - lastNativeHoverSentMs < HoverCoordinateHelper.MIN_HOVER_INTERVAL_MS) {
            return
        }

        wv.getLocationInWindow(webViewWindowLoc)
        val point = HoverCoordinateHelper.toNormalizedPoint(
            windowX = ev.x,
            windowY = ev.y,
            viewLeftInWindow = webViewWindowLoc[0],
            viewTopInWindow = webViewWindowLoc[1],
            viewWidth = wv.width,
            viewHeight = wv.height
        ) ?: return

        if (!HoverCoordinateHelper.isSignificantMove(lastNativeHoverPoint, point)) {
            return
        }

        lastNativeHoverSentMs = now
        lastNativeHoverPoint = point
        wv.evaluateJavascript(HoverCoordinateHelper.formatJsHoverCall(point), null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.onDeepLinkReceived(intent.dataString)
    }

    override fun onResume() {
        super.onResume()
        if (viewModel.uiState.value.connectionState == ConnectionState.TIMEOUT) {
            viewModel.connectAndLaunch()
        }
        syncClipboardToWebView()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            syncClipboardToWebView()
            webViewRef?.requestFocus()
        }
    }

    private fun syncClipboardToWebView() {
        webViewRef?.post {
            webViewRef?.evaluateJavascript(
                "window.__syncAndroidClipboard && window.__syncAndroidClipboard()",
                null
            )
        }
    }
}

@Composable
fun GrokBuildTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFE6EAF2),
            onPrimary = Color(0xFF0B0D12),
            background = Color(0xFF0B0D12),
            surface = Color(0xFF141720)
        ),
        content = content
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GrokBuildScreen(
    uiState: GrokUiState,
    onRetry: () -> Unit,
    onOpenTerminal: () -> Unit,
    onWebViewCreated: (WebView) -> Unit,
    onDomHover: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D12))
    ) {
        when (uiState.connectionState) {
            ConnectionState.READY -> {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.parseColor("#0B0D12"))
                            CookieManager.getInstance().setAcceptCookie(true)
                            addJavascriptInterface(
                                AndroidClipboardBridge(context.applicationContext),
                                "AndroidClipboard"
                            )
                            addJavascriptInterface(
                                AndroidHostBridge(context, onDomHover),
                                "AndroidHost"
                            )
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                mediaPlaybackRequiresUserGesture = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                setSupportZoom(false)
                                builtInZoomControls = false
                                displayZoomControls = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val uri = request?.url ?: return false
                                    val host = uri.host ?: ""
                                    if (host == "localhost" || host == "127.0.0.1") {
                                        return false
                                    }
                                    return try {
                                        val externalIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(externalIntent)
                                        true
                                    } catch (_: Exception) {
                                        false
                                    }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
                                    request?.grant(request.resources)
                                }
                            }
                            isFocusable = true
                            isFocusableInTouchMode = true
                            requestFocus()
                            loadUrl(uiState.serverUrl)
                            onWebViewCreated(this)
                        }
                    }
                )
            }

            ConnectionState.CHECKING,
            ConnectionState.WAKING_VM,
            ConnectionState.TIMEOUT -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                        contentDescription = "Grok Build",
                        modifier = Modifier.size(88.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Grok Build",
                        color = Color(0xFFF4F6FA),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    if (uiState.connectionState != ConnectionState.TIMEOUT) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = Color(0xFFE6EAF2),
                            strokeWidth = 3.dp
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                    }
                    Text(
                        text = uiState.statusMessage,
                        color = Color(0xFFC4CAD6),
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.Center) {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFE6EAF2),
                                contentColor = Color(0xFF0B0D12)
                            )
                        ) {
                            Text("Retry now")
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        OutlinedButton(onClick = onOpenTerminal) {
                            Text("Open Terminal", color = Color(0xFFE6EAF2))
                        }
                    }
                }
            }
        }
    }
}
