import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
}

// GitHub 单文件硬上限为 100 MiB。5 个 SHARP 预编译模型体积约 739 MB，
// 因此以小于 50 MB 的分片保存在 model-parts/v81，构建时由 Gradle 流式合并为 assets/models/v81/*.bin。
// 这样 VibeLab 只需拉取仓库并执行 ./gradlew assembleRelease，无需外部脚本或额外下载。
val bundledModelSlots = linkedMapOf(
    "pe" to 315771072L,
    "ie" to 315467600L,
    "rest_a" to 38319600L,
    "rest_b" to 36158568L,
    "rest_c" to 33029624L,
)
val bundledModelPartsDir = rootProject.layout.projectDirectory.dir("model-parts/v81")
val bundledModelAssetsDir = layout.buildDirectory.dir("generated/bundledModels/assets")

val mergeBundledModels by tasks.registering {
    group = "build"
    description = "Merge GitHub-safe model-parts/v81 chunks into generated Android assets."
    inputs.dir(bundledModelPartsDir)
    outputs.dir(bundledModelAssetsDir)
    doLast {
        val partsDir = bundledModelPartsDir.asFile
        val outDir = bundledModelAssetsDir.get().asFile.resolve("models/v81")
        outDir.mkdirs()
        for ((slot, expectedSize) in bundledModelSlots) {
            val prefix = "$slot.bin."
            val parts = partsDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith(prefix) && it.name.removePrefix(prefix).matches(Regex("\\d{3}")) }
                ?.sortedBy { it.name }
                .orEmpty()
            require(parts.isNotEmpty()) { "缺少模型分片：$partsDir/$prefix[000-999]" }
            val target = File(outDir, "$slot.bin")
            val tmp = File(outDir, "$slot.bin.tmp")
            tmp.outputStream().buffered(1024 * 1024).use { output ->
                parts.forEach { part ->
                    part.inputStream().buffered(1024 * 1024).use { input -> input.copyTo(output) }
                }
            }
            require(tmp.length() == expectedSize) {
                "模型 $slot 合并后体积异常：${tmp.length()}，期望 $expectedSize"
            }
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "无法写入合并后的模型：$target" }
            logger.lifecycle("Merged $slot.bin (${target.length()} bytes) from ${parts.size} part(s)")
        }
    }
}

android {
    namespace = "com.jmviewer"
    compileSdk = 35

    defaultConfig {
        // 独立安装身份：绝不覆盖原 JM 阅览器（com.jmviewer）。
        applicationId = "com.xrcomic.viewer"
        minSdk = 35
        targetSdk = 35
        versionCode = 4
        versionName = "3.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 同时打包 arm64（真机 HTP NPU）和 x86_64（模拟器 CPU 深度推理，模拟器进程为原生 x86_64）。
        ndk { abiFilters.addAll(listOf("arm64-v8a", "x86_64")) }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // ZipDepth 只使用 HTP V81（B3110 / XR2 Gen2），按 BiCoBiCo 排除其余后端库减小 APK 体积。
            excludes += "**/libQnnGpu.so"
            excludes += "**/libQnnDsp*.so"
            for (version in listOf(68, 69, 73, 75, 79, 85)) {
                excludes += "**/libQnnHtpV${version}*.so"
            }
        }
    }
    androidResources {
        // 已预编译的 SHARP/QNN 权重不需要 aapt 再压缩，直接原样存入 APK。
        noCompress += "bin"
    }

    // VibeLab 由创作者平台统一签名：仓库内不配置 release 签名，也不引用任何 keystore。
    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    sourceSets {
        getByName("main") {
            // 运行时仍从 assets/models/v81/<slot>.bin 读取；这些文件只存在于构建目录，不入 Git。
            assets.srcDir(bundledModelAssetsDir.get().asFile)
        }
    }
}

tasks.named("preBuild") { dependsOn(mergeBundledModels) }
tasks.matching {
    it.name != "mergeBundledModels" && (
        (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
            (it.name.startsWith("compress") && it.name.endsWith("Assets")) ||
            it.name.contains("lint", ignoreCase = true)
        )
}.configureEach {
    dependsOn(mergeBundledModels)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.foundation)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    // 自由规则漫画源：Venera 兼容 JS 运行环境与 HTML 解析。
    implementation(libs.quickjs.kt)
    implementation(libs.jsoup)
    // 与 BiCoBiCo 对齐：ZipDepth ONNX Base + QNN HTP NPU（V81）+ CPU 回退。
    // arm64 使用带 QNN EP 接口的本地 ORT AAR；x86_64（模拟器）取官方 ORT 的 x86_64 so 合并进来（见下方 mergeX86Ort 任务）。
    implementation(files("libs/onnxruntime-zipdepth-1.30.0.aar"))
    implementation("com.qualcomm.qti:onnxruntime-android-qnn:2.9.0") {
        exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
    }
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
