package com.jmviewer

import android.app.Application
import coil.Coil
import coil.ImageLoader
import com.jmviewer.data.LibraryStore
import com.jmviewer.data.Prefs
import com.jmviewer.net.buildImageLoader
import com.jmviewer.source.SourceManager
import com.yuha.picosharpqnn.qnn.QnnSharpPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.pico.spatial.ui.foundation.dsl.launch as spatialLaunch

class JMApp : Application() {

    lateinit var prefs: Prefs
        private set

    lateinit var library: LibraryStore
        private set

    /** 只包含用户自行导入的规则源；没有任何内置站点。 */
    lateinit var sources: SourceManager
        private set

    lateinit var imageLoader: ImageLoader
        private set

    /** 真·ML-Sharp (SHARP) QNN HTP 3DGS 推理管线；模型权重放在应用外部目录 qnn_bin/v81。 */
    val sharpPipeline: QnnSharpPipeline by lazy { QnnSharpPipeline(this) }
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        // ML-Sharp (SHARP) QNN HTP native pipeline. Only the arm64 package carries libsharp_qnn.so.
        if (android.os.Build.SUPPORTED_ABIS?.contains("arm64-v8a") == true) {
            try {
                System.loadLibrary("sharp_qnn")
            } catch (t: Throwable) {
                android.util.Log.e("JMApp", "sharp_qnn load failed", t)
            }
        }
        prefs = Prefs(this)
        library = LibraryStore(this)
        sources = SourceManager(this, prefs)
        imageLoader = buildImageLoader(this)
        // 必须注册为单例，SubcomposeAsyncImage 才会用上自定义 Fetcher
        Coil.setImageLoader(imageLoader)
        // 首次启动把 APK 内置的 5 个 V81 SHARP 权重释放到 qnn_bin/v81，之后直接复用，无需联网下载。
        initScope.launch {
            runCatching { sharpPipeline.ensureBundledModelsInstalled() }
                .onFailure { android.util.Log.w("JMApp", "install bundled SHARP models failed", it) }
        }
        // 启动 PICO Spatial 窗口容器（Home + Reader）
        spatialLaunch(::mainApp)
    }

    companion object {
        lateinit var instance: JMApp
            private set
    }
}
