package br.com.grupoassistencia.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import android.widget.FrameLayout
import android.view.WindowManager
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var generatedPdf: File? = null
    private lateinit var assetLoader: WebViewAssetLoader

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16, 47, 80)
        window.navigationBarColor = android.graphics.Color.rgb(16, 47, 80)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.textZoom = 100
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                    assetLoader.shouldInterceptRequest(request.url)
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(this@MainActivity), "AndroidApp")
        }
        setContentView(webView)
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    inner class AndroidBridge(private val context: Context) {
        @JavascriptInterface
        fun generatePdf(html: String, title: String) {
            runOnUiThread {
                generatedPdf = null
                val pdfView = WebView(context)
                pdfView.settings.javaScriptEnabled = false
                pdfView.settings.loadWithOverviewMode = true
                pdfView.settings.useWideViewPort = true
                pdfView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript("document.documentElement.scrollHeight.toString()") { result ->
                            try {
                                val contentHeight = result.trim('"').toInt().coerceAtLeast(1)
                                val pageWidth = 1190
                                val pageHeightCss = 1684
                                val pageCount = ceil(contentHeight.toDouble() / pageHeightCss).toInt().coerceAtLeast(1)
                                view.measure(
                                    android.view.View.MeasureSpec.makeMeasureSpec(pageWidth, android.view.View.MeasureSpec.EXACTLY),
                                    android.view.View.MeasureSpec.makeMeasureSpec(contentHeight, android.view.View.MeasureSpec.EXACTLY)
                                )
                                view.layout(0, 0, pageWidth, contentHeight)
                                val document = PdfDocument()
                                for (index in 0 until pageCount) {
                                    val info = PdfDocument.PageInfo.Builder(595, 842, index + 1).create()
                                    val page = document.startPage(info)
                                    page.canvas.save()
                                    page.canvas.scale(0.5f, 0.5f)
                                    page.canvas.translate(0f, -index * pageHeightCss.toFloat())
                                    view.draw(page.canvas)
                                    page.canvas.restore()
                                    document.finishPage(page)
                                }
                                val file = File(cacheDir, "relatorio_grupo_assistencia.pdf")
                                FileOutputStream(file).use { document.writeTo(it) }
                                document.close()
                                generatedPdf = file
                                view.destroy()
                                webView.evaluateJavascript("window.onPdfReady(true)", null)
                            } catch (e: Exception) {
                                view.destroy()
                                webView.evaluateJavascript("window.onPdfReady(false)", null)
                            }
                        }
                    }
                }
                pdfView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)
            }
        }

        @JavascriptInterface
        fun shareGeneratedPdf() {
            runOnUiThread {
                val file = generatedPdf ?: return@runOnUiThread
                if (!file.exists()) return@runOnUiThread
                val uri: Uri = FileProvider.getUriForFile(context, "${packageName}.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, ""))
            }
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
