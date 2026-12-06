package com.webviewapp

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.GestureDetector
import android.view.MotionEvent
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var progressBar: TopProgressBar
    private lateinit var overlay: View
    private lateinit var spinner: IOSSpinnerView
    private lateinit var loadingText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var customView: View? = null
    private var chromeClient: WebChromeClient? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var overlayVisible = false

    private val dotsFrames = arrayOf("", ".", "..", "...")
    private var dotsIndex = 0
    private val dotsRunnable = object : Runnable {
        override fun run() {
            loadingText.text = "加载中${dotsFrames[dotsIndex]}"
            dotsIndex = (dotsIndex + 1) % dotsFrames.size
            handler.postDelayed(this, 500)
        }
    }

    private val timeoutRunnable  = Runnable { hideOverlay() }
    // 用命名 Runnable 管理延迟隐藏，确保可被 removeCallbacks 取消
    private val delayHideRunnable = Runnable { hideOverlay() }

    // 边缘手势阈值
    private val EDGE_SWIPE_MIN_X = 80f   // 水平位移最小值 px
    private val EDGE_SWIPE_MAX_Y = 120f  // 垂直位移最大值 px（避免误触）
    private val EDGE_SWIPE_MIN_V = 200f  // 最小速度 px/s

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        // 强制亮色模式，防止系统暗色主题影响 WebView 渲染
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setFlags(
            android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN or
            android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN or
            android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        setContentView(R.layout.activity_main)
        // 申请通知权限（Android 13+），否则后台消息通知会被系统静默丢弃
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(
                        arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001
                    )
                }
            }
        } catch (_: Throwable) {}
        webView     = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        overlay     = findViewById(R.id.overlay)
        spinner     = findViewById(R.id.spinner)
        loadingText = findViewById(R.id.loadingText)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        swipeRefresh.setColorSchemeColors(
            android.graphics.Color.parseColor("#6366F1")
        )
        // 触发距离设为 140dp（接近 Chrome），避免轻划误触
        val density = resources.displayMetrics.density
        val triggerDp = 120
        try {
            val field = androidx.swiperefreshlayout.widget.SwipeRefreshLayout::class.java
                .getDeclaredField("mTotalDragDistance")
            field.isAccessible = true
            field.setFloat(swipeRefresh, triggerDp * density)
        } catch (_: Exception) {}
        swipeRefresh.setProgressViewOffset(false, 0, (triggerDp * density).toInt())
        swipeRefresh.setOnRefreshListener {
            forceShowOverlay()
            // 稍等 50ms 再 reload，确保 overlay 已完全显示后才清空页面
            handler.postDelayed({ webView.reload() }, 50)
        }
        showOverlay()
        setupWebView()
        setupEdgeSwipe()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        // 防止加载过程中白屏：设置 WebView 背景与 overlay 一致
        webView.setBackgroundColor(android.graphics.Color.WHITE)
        webView.setBackgroundColor(android.graphics.Color.WHITE)
        webView.settings.apply {
            javaScriptEnabled                = true
            domStorageEnabled                = true
            databaseEnabled                  = true
            useWideViewPort                  = true
            loadWithOverviewMode             = true
            setSupportZoom(false)
            builtInZoomControls              = false
            displayZoomControls              = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode                 = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            allowContentAccess               = true
            allowFileAccess                  = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
        }
        // 开启 Service Worker（支持 PWA 类网站）
        try {
            android.webkit.ServiceWorkerController.getInstance().serviceWorkerWebSettings?.apply {
                allowContentAccess = true
                allowFileAccess    = true
            }
            android.webkit.ServiceWorkerController.getInstance()
                .setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest) = null
                })
        } catch (_: Exception) {}
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                // 每次新页面/刷新必须强制显示 overlay，不受上次状态影响
                handler.removeCallbacks(delayHideRunnable)
                forceShowOverlay()
            }

            override fun onPageFinished(view: WebView, url: String) {
                swipeRefresh.isRefreshing = false
                fetchThemeColor(view)
                handler.removeCallbacks(delayHideRunnable)
                // 用 JS 检测页面真正渲染完成（两帧后），再隐藏 overlay
                // 超时兜底：1200ms 强制隐藏
                handler.postDelayed(delayHideRunnable, 1200)
                view.evaluateJavascript("""
                    (function(){
                        function done(){
                            requestAnimationFrame(function(){
                                requestAnimationFrame(function(){
                                    try{ window._pakrBridge.onPageReady(); }catch(e){}
                                });
                            });
                        }
                        if(document.readyState==='complete'){ done(); }
                        else { window.addEventListener('load', done, {once:true}); }
                    })();
                """.trimIndent(), null)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                // 非 http/https 协议（intent://, mailto:, tel: 等）交给系统处理
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) {}
                    return true
                }
                // http/https 全部在 WebView 内处理，包括 OAuth/SSO 重定向
                return false
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    swipeRefresh.isRefreshing = false
                    handler.removeCallbacks(delayHideRunnable)
                    hideOverlay()
                    view.loadData(errorHtml(), "text/html", "UTF-8")
                }
            }

            // 修复：SSL 证书错误默认会取消加载白屏，直接放行
            @Suppress("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                handler.proceed()
            }

            // 修复：HTTP 4xx/5xx 错误显示友好页面
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: android.webkit.WebResourceResponse) {
                if (request.isForMainFrame && (errorResponse.statusCode >= 400)) {
                    swipeRefresh.isRefreshing = false
                    handler.removeCallbacks(delayHideRunnable)
                    hideOverlay()
                    view.loadData(errorHtml(), "text/html", "UTF-8")
                }
            }
        }
        chromeClient = object : WebChromeClient() {
            // [r82-ld4] 网页播放器全屏：接管 custom view 并横屏
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view; customViewCallback = callback
                val decor = window.decorView as android.widget.FrameLayout
                decor.addView(view, android.widget.FrameLayout.LayoutParams(-1, -1))
                view.setBackgroundColor(android.graphics.Color.BLACK)
                WindowInsetsControllerCompat(window, decor).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            override fun onHideCustomView() {
                val v = customView ?: return
                val decor = window.decorView as android.widget.FrameLayout
                decor.removeView(v)
                customView = null
                WindowInsetsControllerCompat(window, decor).show(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                customViewCallback?.onCustomViewHidden(); customViewCallback = null
            }
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar.setProgress(newProgress)
                // 新页面开始加载时（progress 重置为低值）补充触发 showOverlay
                if (newProgress <= 5) showOverlay()
                // overlay 隐藏统一由 onPageFinished 负责，这里不再提前触发
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                request.grant(request.resources)
            }
            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean, msg: android.os.Message
            ): Boolean {
                val href = view.handler.obtainMessage()
                view.requestFocusNodeHref(href)
                val url = href.data?.getString("url")
                if (!url.isNullOrEmpty()) view.loadUrl(url)
                else {
                    val child = WebView(view.context)
                    child.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(v: WebView, u: String, f: android.graphics.Bitmap?) {
                            view.loadUrl(u)
                            child.destroy()
                        }
                    }
                    val transport = msg.obj as? WebView.WebViewTransport
                    transport?.webView = child
                    msg.sendToTarget()
                }
                return true
            }
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                fileChooserCallbackRef?.onReceiveValue(null)
                fileChooserCallbackRef = filePathCallback
                // 上传前切换为桌面UA，确保ChatGPT不拦截上传请求
                webView.settings.userAgentString = DESKTOP_UA
                try {
                    // 创建相机临时文件
                    val photoFile = java.io.File(
                        cacheDir,
                        "webview_uploads/camera_${System.currentTimeMillis()}.jpg"
                    ).also { it.parentFile?.mkdirs() }
                    cameraImageUri = androidx.core.content.FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        photoFile
                    )
                    val cameraIntent = android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                        putExtra(android.provider.MediaStore.EXTRA_OUTPUT, cameraImageUri)
                        addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                    // 修复：不要用 fileChooserParams.createIntent()。
                    // 网页的 accept 若写成扩展名列表（.json,.txt,…），会被它塞进
                    // EXTRA_MIME_TYPES；系统文件选择器解析不了这种"伪 MIME"，
                    // 表现就是"框能弹出来、但里面空白 / 点不动"。
                    // 这里固定用 */*，能不能选交给网页自己判断。
                    // r51：网页只要图片（accept 全是 image/*）时，直接拉起系统相册（ACTION_PICK），
                    // 不再走"文件/媒体"文档选择器；其它类型仍用 */* 文件选择器。
                    val acc = (fileChooserParams.acceptTypes ?: emptyArray()).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                    val imageOnly = acc.isNotEmpty() && acc.all { it.startsWith("image/") }
                    val multi = fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                    var launched = false
                    if (imageOnly) {
                        try {
                            val pick = android.content.Intent(
                                android.content.Intent.ACTION_PICK,
                                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            ).apply {
                                type = "image/*"
                                if (multi) putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                            }
                            // 不用 resolveActivity：Android 11+ 无 <queries> 时它会返回 null
                            // 相册返回时不能被误判成拍照结果
                            val savedCam = cameraImageUri
                            cameraImageUri = null
                            try {
                                startActivityForResult(pick, FILE_CHOOSER_REQUEST)
                                launched = true
                            } catch (_: android.content.ActivityNotFoundException) {
                                cameraImageUri = savedCam
                            }
                        } catch (_: Exception) { launched = false }
                    }
                    if (!launched) {
                    val fileIntent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                        addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        if (multi) {
                            putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }
                    val chooser = android.content.Intent.createChooser(fileIntent, "选择图片").apply {
                        putExtra(android.content.Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
                    }
                    startActivityForResult(chooser, FILE_CHOOSER_REQUEST)
                    }
                } catch (e: Exception) {
                    filePathCallback.onReceiveValue(null)
                    fileChooserCallbackRef = null
                }
                return true
            }
        }
        webView.webChromeClient = chromeClient
        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            // ===== 关键修复 =====
            // DownloadManager 只认 http/https。网页里的"下载/保存"用的是
            // <a download href="blob:...">（或 data:），丢给 DownloadManager 会直接抛异常，
            // 再走 ACTION_VIEW 也打不开 blob:，结果就是点了没反应。
            // 这里把内容 fetch 成 base64，交给 _pakrBridge.saveFile 真正落盘。
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val guess = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimetype)
                val finalName =
                    if (guess.isNullOrBlank() || guess == "downloadfile.bin")
                        "pakr_${System.currentTimeMillis()}"
                    else guess
                val js = """(function(){
                    try{
                        var u = ${org.json.JSONObject.quote(url)};
                        var nm = ${org.json.JSONObject.quote(finalName)};
                        fetch(u).then(function(r){return r.blob();}).then(function(b){
                            var fr = new FileReader();
                            fr.onload = function(){
                                try{ _pakrBridge.saveFile(nm, b.type || '', String(fr.result)); }catch(e){}
                            };
                            fr.readAsDataURL(b);
                        }).catch(function(){});
                    }catch(e){}
                })();"""
                webView.evaluateJavascript(js, null)
                android.widget.Toast.makeText(this, "正在保存 $finalName", android.widget.Toast.LENGTH_SHORT).show()
                return@setDownloadListener
            }
            try {
                val uri = Uri.parse(url)
                val filename = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimetype)
                val req = DownloadManager.Request(uri).apply {
                    setMimeType(mimetype)
                    addRequestHeader("User-Agent", userAgent)
                    setDescription("正在下载...")
                    setTitle(filename)
                    allowScanningByMediaScanner()
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                }
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val dlId = dm.enqueue(req)
                // [r50-apk] APK 下载完成后自动拉起系统安装器
                if (filename.endsWith(".apk", true) || mimetype == "application/vnd.android.package-archive") {
                    pakrWatchApk(dlId)
                }
                android.widget.Toast.makeText(this, "开始下载：$filename", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
            }
        }
        // 键盘弹出适配：全屏模式下 adjustResize 失效，手动监听 IME Insets 调整容器高度
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(swipeRefresh) { view, insets ->
            val imeInsets = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            val lp = view.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.bottomMargin = imeInsets.bottom
            view.layoutParams = lp
            // WebView padding 清零，用 marginBottom 控制
            webView.setPadding(0, 0, 0, 0)
            insets
        }

        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onThemeColor(hex: String) {
                try {
                    val color = android.graphics.Color.parseColor(hex)
                    runOnUiThread { progressBar.setBarColor(color) }
                } catch (e: Exception) {}
            }
        }, "ThemeBridge")
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onPageReady() {
                // JS 确认页面两帧后真正渲染完成，取消超时兜底并立即隐藏 overlay
                handler.post {
                    handler.removeCallbacks(delayHideRunnable)
                    hideOverlay()
                }
            }

            // ===== 保活增强：网页在后台收到消息时弹系统通知 =====
            @JavascriptInterface
            fun pushNotice(title: String, body: String) {
                Postman.push(this@MainActivity.applicationContext, title, body)
            }

            // 网页可据此决定：就地显示提示条，还是让 App 弹系统通知
            @JavascriptInterface
            fun isForeground(): Boolean = AppState.foreground

            // 网页设置项里可主动调用，引导关闭电池优化
            @JavascriptInterface
            fun openBatterySettings() {
                handler.post { Battery.prompt(this@MainActivity) }
            }

            /**
             * ===== 文件保存桥 =====
             * 网页把 blob / dataURL 转成 base64 传进来，原生负责真正写到相册或下载目录。
             * 手机 WebView 没法把 blob: 交给 DownloadManager（它只认 http/https），
             * 所以页面上的"下载 / 保存"在壳里必须走这条通路。
             * 返回 "OK|<落地位置>"，失败返回 "ERR|<原因>"。
             */
            @JavascriptInterface
            fun saveFile(name: String?, mime: String?, base64: String?): String {
                return try {
                    val b64 = (base64 ?: "").substringAfter(",").trim()
                    if (b64.isEmpty()) "ERR|empty data"
                    else {
                        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        val mt = if (mime.isNullOrBlank()) "application/octet-stream" else mime
                        val isImg = mt.startsWith("image/")
                        var fileName =
                            if (name.isNullOrBlank()) "pakr_${System.currentTimeMillis()}" else name
                        fileName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        if (fileName.length > 120) {
                            val dot = fileName.lastIndexOf('.')
                            fileName = if (dot > 0) fileName.substring(0, 100) + fileName.substring(dot)
                                       else fileName.substring(0, 100)
                        }
                        val folder = "小凛机"
                        if (android.os.Build.VERSION.SDK_INT >= 29) {
                            val values = android.content.ContentValues()
                            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mt)
                            values.put(
                                android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                                (if (isImg) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/" + folder
                            )
                            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                            val collection = if (isImg)
                                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            else
                                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                            val uri = contentResolver.insert(collection, values)
                                ?: return "ERR|insert failed"
                            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            values.clear()
                            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                            contentResolver.update(uri, values, null, null)
                            "OK|" + (if (isImg) "相册 > Pictures/" else "文件管理 > 下载/") + folder + "/" + fileName
                        } else {
                            val dir = java.io.File(
                                Environment.getExternalStoragePublicDirectory(
                                    if (isImg) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
                                ),
                                folder
                            )
                            dir.mkdirs()
                            val out = java.io.File(dir, fileName)
                            java.io.FileOutputStream(out).use { it.write(bytes) }
                            android.media.MediaScannerConnection.scanFile(
                                this@MainActivity, arrayOf(out.absolutePath), null, null
                            )
                            "OK|" + out.absolutePath
                        }
                    }
                } catch (t: Throwable) {
                    "ERR|" + (t.message ?: t.javaClass.simpleName)
                }
            }
        private val xjSaves = HashMap<String, Array<Any?>>()

        @JavascriptInterface
        fun saveFileBegin(name: String?, mime: String?): String {
            return try {
                val mt = if (mime.isNullOrBlank()) "application/octet-stream" else mime
                var fileName = if (name.isNullOrBlank()) "pakr_${System.currentTimeMillis()}" else name
                fileName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (fileName.length > 120) {
                    val dot = fileName.lastIndexOf('.')
                    fileName = if (dot > 0) fileName.substring(0, 100) + fileName.substring(dot) else fileName.substring(0, 100)
                }
                val id = java.util.UUID.randomUUID().toString()
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val values = android.content.ContentValues()
                    values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mt)
                    values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/小凛机")
                    values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                    val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "ERR|insert failed"
                    val os = contentResolver.openOutputStream(uri) ?: return "ERR|open failed"
                    xjSaves[id] = arrayOf(os, uri, fileName, null)
                } else {
                    val dir = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "小凛机")
                    dir.mkdirs()
                    val out = java.io.File(dir, fileName)
                    xjSaves[id] = arrayOf(java.io.FileOutputStream(out), null, fileName, out)
                }
                id
            } catch (t: Throwable) { "ERR|" + (t.message ?: t.javaClass.simpleName) }
        }

        @JavascriptInterface
        fun saveFileChunk(id: String?, base64: String?): String {
            return try {
                val e = xjSaves[id ?: ""] ?: return "ERR|no session"
                val bytes = android.util.Base64.decode((base64 ?: "").trim(), android.util.Base64.DEFAULT)
                (e[0] as java.io.OutputStream).write(bytes)
                "OK"
            } catch (t: Throwable) { "ERR|" + (t.message ?: t.javaClass.simpleName) }
        }

        @JavascriptInterface
        fun saveFileAbort(id: String?) {
            try {
                val e = xjSaves.remove(id ?: "") ?: return
                try { (e[0] as java.io.OutputStream).close() } catch (x: Throwable) {}
                val u = e[1] as? android.net.Uri
                if (u != null) contentResolver.delete(u, null, null)
                (e[3] as? java.io.File)?.delete()
            } catch (t: Throwable) {}
        }

        @JavascriptInterface
        fun saveFileEnd(id: String?): String {
            return try {
                val e = xjSaves.remove(id ?: "") ?: return "ERR|no session"
                (e[0] as java.io.OutputStream).close()
                val u = e[1] as? android.net.Uri
                if (u != null) {
                    val values = android.content.ContentValues()
                    values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(u, values, null, null)
                } else {
                    val f = e[3] as java.io.File
                    android.media.MediaScannerConnection.scanFile(this@MainActivity, arrayOf(f.absolutePath), null, null)
                }
                "OK|文件管理 > 下载/小凛机/" + (e[2] as String)
            } catch (t: Throwable) { "ERR|" + (t.message ?: t.javaClass.simpleName) }
        }

        // ===== 桌宠悬浮球桥 =====
        // 网页「美化 → 桌宠」开关调用：开关桌面上的蓝色悬浮球
        @JavascriptInterface
        fun isFloatBallEnabled(): Boolean = FloatingBall.isEnabled(this@MainActivity)

        @JavascriptInterface
        fun hasFloatBallPermission(): Boolean =
            android.os.Build.VERSION.SDK_INT < 23 ||
            android.provider.Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun setFloatBall(on: Boolean) {
            handler.post {
                try {
                    if (!on) {
                        FloatingBall.setEnabled(this@MainActivity, false)
                    } else if (android.os.Build.VERSION.SDK_INT >= 23 &&
                        !android.provider.Settings.canDrawOverlays(this@MainActivity)) {
                        pendingFloatOn = true
                        requestOverlayPermissionNow()
                    } else {
                        FloatingBall.setEnabled(this@MainActivity, true)
                    }
                } catch (_: Throwable) {}
            }
        }

        @JavascriptInterface
        fun requestFloatBallPermission() {
            handler.post { requestOverlayPermissionNow() }
        }

        // ===== 保活开关桥（补上网页已有控件缺失的原生对接） =====
        @JavascriptInterface
        fun isKeepAliveEnabled(): Boolean = KeepAlive.isEnabled(this@MainActivity)

        @JavascriptInterface
        fun setKeepAlive(on: Boolean) {
            handler.post {
                try { KeepAlive.setEnabled(this@MainActivity, on) } catch (_: Throwable) {}
            }
        }

        }, "_pakrBridge")
        // [r82-ld4] 网页请求横竖屏：land / port / auto
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun set(mode: String) {
                runOnUiThread {
                    requestedOrientation = when (mode) {
                        "land" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
            }
        }, "OrientBridge")
        // ===== 原生持久化存储桥（__xjStore）=====
        // 网页数据不再只依赖 WebView 的 localStorage：后者会随“清理缓存/清除数据”一起没，
        // 且有单源容量上限。这里改为落到 App 私有目录 filesDir/xjstore，容量随手机存储走。
        webView.addJavascriptInterface(object {
            private val base: java.io.File
                get() {
                    val d = java.io.File(this@MainActivity.filesDir, "xjstore")
                    if (!d.exists()) d.mkdirs()
                    return d
                }
            private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

            // key -> 安全文件名（含特殊字符/过长时退化为 MD5）
            private fun name(k: String): String {
                val e = try { java.net.URLEncoder.encode(k, "UTF-8") } catch (t: Throwable) { k }
                if (e.length <= 160) return e
                return try {
                    val md = java.security.MessageDigest.getInstance("MD5")
                    val b = md.digest(k.toByteArray(Charsets.UTF_8))
                    val sb = StringBuilder("h_")
                    for (x in b) sb.append("%02x".format(x.toInt() and 0xff))
                    sb.toString()
                } catch (t: Throwable) { "k_" + Math.abs(k.hashCode()).toString() }
            }

            @JavascriptInterface
            fun get(key: String?): String? {
                if (key == null || key.isEmpty()) return null
                val c = cache[key]
                if (c != null) return c
                return try {
                    val f = java.io.File(base, name(key))
                    if (!f.exists()) null
                    else {
                        val v = f.readText(Charsets.UTF_8)
                        if (v.length <= 200000) cache[key] = v
                        v
                    }
                } catch (t: Throwable) { null }
            }

            @JavascriptInterface
            fun set(key: String?, value: String?) {
                if (key == null || key.isEmpty()) return
                val v = value ?: ""
                if (v.length <= 200000) cache[key] = v else cache.remove(key)
                try {
                    val f = java.io.File(base, name(key))
                    val tmp = java.io.File(base, f.name + ".tmp")
                    tmp.writeText(v, Charsets.UTF_8)
                    if (!tmp.renameTo(f)) {
                        f.delete()
                        tmp.renameTo(f)
                    }
                } catch (t: Throwable) {}
            }
        }, "__xjStore")
        // UA：移动版 Chrome（无 wv 标识），上传时临时切桌面UA
        webView.settings.userAgentString = MOBILE_UA
        // 【手势流畅度修复】网页是固定布局（内部自己滚动），WebView 自身 scrollY 恒为 0，
        // 于是 SwipeRefreshLayout 一直处于启用状态：手指每移动一次它都要向 WebView 询问
        // “能不能往上滚”（代价很高的调用），并且手势只要带一点向下成分就会被它整段抢走，
        // 表现就是滑动卡顿、像断触。这里直接关掉下拉刷新。
        swipeRefresh.isEnabled = false
        // 去掉过度滚动（回弹/光晕）带来的额外合成开销
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        // 明确走硬件加速合成
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        webView.loadUrl(APP_URL)
    }

    private fun fetchThemeColor(view: WebView) {
        val js = """
            (function() {
                var m = document.querySelector('meta[name="theme-color"]');
                if (m && m.content) { ThemeBridge.onThemeColor(m.content); return; }
                var el = document.elementFromPoint(window.innerWidth/2, 1);
                if (el) {
                    var bg = getComputedStyle(el).backgroundColor;
                    var r = bg.match(/rgba?\((\d+),(\d+),(\d+)/);
                    if (r) ThemeBridge.onThemeColor(
                        '#' + [r[1],r[2],r[3]].map(function(x){
                            return ('0' + parseInt(x).toString(16)).slice(-2);
                        }).join('')
                    );
                }
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    private fun requestOverlayPermissionNow() {
        try {
            val i = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            i.data = Uri.parse("package:" + packageName)
            startActivityForResult(i, OVERLAY_REQUEST)
        } catch (_: Throwable) {}
    }

    private fun showOverlay() {
        if (overlayVisible) return
        overlayVisible = true
        overlay.animate().cancel()
        // 壳自带的白遮罩与顶部进度条一律不显示，加载过程交给网页自己的动画
        overlay.visibility = View.GONE
        progressBar.visibility = View.GONE
        // spinner.start()  // 已隐藏壳自带的转圈，避免与网页加载动画抢帧
        dotsIndex = 0
        handler.removeCallbacks(dotsRunnable)
        handler.removeCallbacks(timeoutRunnable)
        handler.postDelayed(timeoutRunnable, 30_000L)
    }

    // 边缘滑动手势：左边缘右滑=后退，右边缘左滑=前进
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupEdgeSwipe() {
        val edgeLeft  = findViewById<View>(R.id.edgeLeft)
        val edgeRight = findViewById<View>(R.id.edgeRight)

        fun makeGesture(onSwipeRight: (() -> Unit)? = null, onSwipeLeft: (() -> Unit)? = null)
            = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                    val dx = e2.x - (e1?.x ?: e2.x)
                    val dy = e2.y - (e1?.y ?: e2.y)
                    if (abs(dx) < EDGE_SWIPE_MIN_X) return false
                    if (abs(dy) > EDGE_SWIPE_MAX_Y) return false
                    if (abs(vx) < EDGE_SWIPE_MIN_V) return false
                    return if (dx > 0) { onSwipeRight?.invoke(); onSwipeRight != null }
                    else               { onSwipeLeft?.invoke();  onSwipeLeft  != null }
                }
            })

        val leftGesture  = makeGesture(onSwipeRight = {
            if (webView.canGoBack()) {
                forceShowOverlay()
                handler.postDelayed({ webView.goBack() }, 50)
                handler.postDelayed({ if (overlayVisible) hideOverlay() }, 1500)
            }
        })
        val rightGesture = makeGesture(onSwipeLeft = {
            if (webView.canGoForward()) {
                forceShowOverlay()
                handler.postDelayed({ webView.goForward() }, 50)
                handler.postDelayed({ if (overlayVisible) hideOverlay() }, 1500)
            }
        })

        edgeLeft.setOnTouchListener  { _, e -> leftGesture.onTouchEvent(e) }
        edgeRight.setOnTouchListener { _, e -> rightGesture.onTouchEvent(e) }
    }

    // 强制显示 overlay，不受 overlayVisible 守卫限制（用于 reload 等场景）
    private fun forceShowOverlay() {
        overlayVisible = false
        showOverlay()
    }

    private fun hideOverlay() {
        if (!overlayVisible) return
        handler.removeCallbacks(timeoutRunnable)
        handler.removeCallbacks(dotsRunnable)
        overlayVisible = false
        overlay.animate().cancel()
        overlay.animate().alpha(0f).setDuration(150).withEndAction {
            // 守卫：动画期间如果 showOverlay 再次被触发，不强制隐藏
            if (!overlayVisible) {
                overlay.visibility = View.GONE
                spinner.stop()
                progressBar.visibility = View.GONE
            }
        }.start()
    }

    private fun errorHtml() = """
        <html><body style="margin:0;display:flex;align-items:center;justify-content:center;
        height:100vh;font-family:sans-serif;flex-direction:column;background:#fff;color:#333;">
        <svg width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="#999" stroke-width="1.5">
          <circle cx="12" cy="12" r="10"/>
          <line x1="12" y1="8" x2="12" y2="12"/>
          <line x1="12" y1="16" x2="12.01" y2="16"/>
        </svg>
        <p style="margin-top:16px;font-size:15px;">网络连接失败</p>
        <button onclick="location.reload()"
          style="margin-top:12px;padding:10px 24px;border:none;border-radius:999px;
          background:#000;color:#fff;font-size:14px;cursor:pointer;">重试</button>
        </body></html>
    """.trimIndent()

    private var backPressedTime = 0L
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) { chromeClient?.onHideCustomView(); return }
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            val now = System.currentTimeMillis()
            if (now - backPressedTime < 2000) {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            } else {
                backPressedTime = now
                android.widget.Toast.makeText(this, "再按一次退出", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        // [r50-apk] 从“安装未知应用”设置页返回后继续安装
        pendingApkUri?.let { u ->
            if (android.os.Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()) pakrLaunchInstall(u)
        }
        // 切回 App 时不主动操作 overlay，让 WebView 自然恢复
    }

    override fun onPause() {
        super.onPause()
        // ===== 保活增强：不再暂停 WebView =====
        // 原实现调用 pauseTimers()，它会全局冻结所有 WebView 的 JS 定时器，
        // 导致 App 一进后台页面就"死掉"，消息回调与通知全部失效。
        // 保活的前提是后台继续跑，所以这里只保留 Cookie 持久化。
        CookieManager.getInstance().flush()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()  // 强杀时也持久化 Cookie
    }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        // [r50-apk]
        apkDlReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        apkDlReceiver = null
        // 清理文件选择回调，防止内存泄漏
        fileChooserCallbackRef?.onReceiveValue(null)
        fileChooserCallbackRef = null
        // 先从父布局移除再 destroy，防止 WebView 内存泄漏
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    private var fileChooserCallbackRef: ValueCallback<Array<Uri>>? = null
    private var pendingFloatOn = false
    private var cameraImageUri: Uri? = null
    // [r50-apk]
    private var apkDlId: Long = -1L
    private var apkDlReceiver: android.content.BroadcastReceiver? = null
    private var pendingApkUri: Uri? = null

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun pakrWatchApk(id: Long) {
        apkDlId = id
        if (apkDlReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val got = i?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (got != -1L && got == apkDlId) pakrInstallApk(got)
            }
        }
        val f = android.content.IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_EXPORTED)
            else registerReceiver(r, f)
            apkDlReceiver = r
        } catch (_: Exception) {}
    }

    private fun pakrInstallApk(id: Long) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            var ok = false
            dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
                if (cur.moveToFirst()) {
                    val si = cur.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    ok = si >= 0 && cur.getInt(si) == DownloadManager.STATUS_SUCCESSFUL
                }
            }
            if (!ok) {
                android.widget.Toast.makeText(this, "安装包下载失败，请重试", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val uri = dm.getUriForDownloadedFile(id) ?: return
            if (android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                pendingApkUri = uri
                android.widget.Toast.makeText(this, "请允许“安装未知应用”，返回后自动继续安装", android.widget.Toast.LENGTH_LONG).show()
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return
            }
            pakrLaunchInstall(uri)
        } catch (_: Exception) {}
    }

    private fun pakrLaunchInstall(uri: Uri) {
        pendingApkUri = null
        try {
            val it = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(it)
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "无法打开安装器，请到下载目录手动安装", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == OVERLAY_REQUEST) {
            if (pendingFloatOn) {
                pendingFloatOn = false
                if (android.os.Build.VERSION.SDK_INT < 23 ||
                    android.provider.Settings.canDrawOverlays(this)) {
                    try { FloatingBall.setEnabled(this, true) } catch (_: Throwable) {}
                }
            }
        }
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val results: Array<Uri>? = if (resultCode == RESULT_OK) {
                when {
                    // 多选文件（放在拍照判断前：相册多选时 data.data 为 null）
                    data?.clipData != null -> {
                        val clip = data.clipData!!
                        Array(clip.itemCount) { i ->
                            clip.getItemAt(i).uri.also { uri ->
                                try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                            }
                        }
                    }
                    // 单选文件
                    data?.data != null -> {
                        val uri = data.data!!
                        try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                        arrayOf(uri)
                    }
                    // 相机拍照：data 为 null 或 data.data 为 null
                    cameraImageUri != null -> {
                        arrayOf(cameraImageUri!!)
                    }
                    else -> null
                }
            } else null
            fileChooserCallbackRef?.onReceiveValue(results)
            fileChooserCallbackRef = null
            cameraImageUri = null
            // 上传完成后恢复移动UA
            webView.settings.userAgentString = MOBILE_UA
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }



    companion object {
        const val APP_URL   = "{{APP_URL}}"
        const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.6422.165 Mobile Safari/537.36"
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
        private const val FILE_CHOOSER_REQUEST = 1001
        private const val OVERLAY_REQUEST = 1002
    }
}
