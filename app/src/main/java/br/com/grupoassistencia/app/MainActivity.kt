package br.com.grupoassistencia.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.view.WindowManager
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var generatedPdf: File? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(16, 47, 80)
        window.navigationBarColor = android.graphics.Color.rgb(16, 47, 80)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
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
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(this@MainActivity), "AndroidApp")
        }
        setContentView(webView)
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl("file:///android_asset/index.html")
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
                val pdfFile = File(cacheDir, "relatorio_grupo_assistencia.pdf")
                generatedPdf = null
                val printView = WebView(context)
                printView.settings.javaScriptEnabled = false
                printView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        val adapter = view.createPrintDocumentAdapter(title)
                        val attributes = PrintAttributes.Builder()
                            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                            .setResolution(PrintAttributes.Resolution("pdf", "pdf", 300, 300))
                            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                            .build()
                        adapter.onLayout(null, attributes, CancellationSignal(),
                            object : PrintDocumentAdapter.LayoutResultCallback() {
                                override fun onLayoutFinished(info: PrintDocumentInfo, changed: Boolean) {
                                    val descriptor = ParcelFileDescriptor.open(
                                        pdfFile,
                                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE
                                    )
                                    adapter.onWrite(arrayOf(PrintDocumentAdapter.PageRange.ALL_PAGES), descriptor, CancellationSignal(),
                                        object : PrintDocumentAdapter.WriteResultCallback() {
                                            override fun onWriteFinished(pages: Array<PrintDocumentAdapter.PageRange>) {
                                                descriptor.close()
                                                generatedPdf = pdfFile
                                                view.destroy()
                                                webView.evaluateJavascript("window.onPdfReady(true)", null)
                                            }
                                            override fun onWriteFailed(error: CharSequence?) {
                                                descriptor.close()
                                                view.destroy()
                                                webView.evaluateJavascript("window.onPdfReady(false)", null)
                                            }
                                        })
                                }
                                override fun onLayoutFailed(error: CharSequence?) {
                                    view.destroy()
                                    webView.evaluateJavascript("window.onPdfReady(false)", null)
                                }
                            }, null)
                    }
                }
                printView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)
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
