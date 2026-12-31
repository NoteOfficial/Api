package com.example.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.security.CookieFormatter
import com.example.data.security.CookiePlatform
import com.example.data.security.NormalizedCookie
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.MintSignal
import com.example.ui.theme.NeonIris
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * In-app authorized sign-in WebView used solely to capture session cookies for the user's own
 * account on [platform], encrypt them into Android Keystore CookieVault, and wipe WebView storage.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CookieCaptureDialog(
    platform: CookiePlatform,
    profileName: String,
    onCaptured: (List<NormalizedCookie>) -> Unit,
    onDismiss: () -> Unit,
    onError: (String) -> Unit
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var currentHost by remember { mutableStateOf(Uri.parse(platform.loginUrl).host.orEmpty()) }
    var isCapturing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 18.dp),
            shape = RoundedCornerShape(20.dp),
            color = ObsidianDeep,
            border = BorderStroke(1.dp, FrostHairline)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateGlass)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("capture_close_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close sign-in", tint = TextPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${platform.displayName} Sign-In",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, tint = MintSignal, modifier = Modifier.size(12.dp))
                            Text(
                                text = "$profileName · $currentHost",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = { webViewRef?.reload() },
                        modifier = Modifier.testTag("capture_reload_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Reload page", tint = ElectricCyan)
                    }
                }

                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = ElectricCyan,
                        trackColor = SlateElevated
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            WebView(ctx).apply {
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    javaScriptCanOpenWindowsAutomatically = false
                                    setSupportMultipleWindows(false)
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                }
                                cm.setAcceptThirdPartyCookies(this, true)
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val uri = request?.url ?: return true
                                        val scheme = uri.scheme?.lowercase().orEmpty()
                                        val host = uri.host?.lowercase().orEmpty()
                                        // Only permit HTTPS navigations on trusted platform login hosts
                                        if (scheme != "https" || !platform.isTrustedNavigationHost(host)) {
                                            return true
                                        }
                                        currentHost = host
                                        return false
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        url?.let { currentHost = Uri.parse(it).host.orEmpty() }
                                        CookieManager.getInstance().flush()
                                    }
                                }
                                loadUrl(platform.loginUrl)
                                webViewRef = this
                            }
                        }
                    )
                }

                // Bottom action bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateGlass)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Sign in to your own ${platform.displayName} account, then tap below. Cookies are encrypted into Android Keystore and cleared from WebView.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Button(
                        enabled = !isCapturing,
                        onClick = {
                            isCapturing = true
                            val cm = CookieManager.getInstance()
                            cm.flush()
                            val captured = mutableListOf<NormalizedCookie>()
                            val nowSec = System.currentTimeMillis() / 1000L
                            val seenKeys = mutableSetOf<String>()

                            platform.captureUrls.forEach { targetUrl ->
                                val rawCookieHeader = cm.getCookie(targetUrl).orEmpty()
                                if (rawCookieHeader.isNotBlank()) {
                                    val domain = Uri.parse(targetUrl).host ?: platform.primaryDomain
                                    CookieFormatter.parseHeaderCookieString(rawCookieHeader, domain, nowSec)
                                        .forEach { entry ->
                                            if (seenKeys.add(entry.uniqueKey())) {
                                                captured.add(entry)
                                            }
                                        }
                                }
                            }

                            if (captured.isEmpty()) {
                                isCapturing = false
                                onError("No ${platform.displayName} session cookies found yet. Finish signing in first.")
                            } else {
                                // Wipe plaintext WebView cookies right after copying to encrypted Keystore Vault
                                cm.removeAllCookies(null)
                                cm.flush()
                                isCapturing = false
                                onCaptured(captured)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("capture_save_cookies_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NeonIris,
                            contentColor = TextPrimary
                        )
                    ) {
                        if (isCapturing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = TextPrimary
                            )
                        } else {
                            Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Save ${platform.displayName} Session to Vault",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
