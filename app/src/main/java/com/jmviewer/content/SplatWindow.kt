package com.jmviewer.content

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.ui.Action
import com.jmviewer.ui.WindowName
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.GaussianSplattingComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.GaussianSplattingResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTransformGesture
import com.pico.spatial.ui.foundation.layout.depth
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

const val EXTRA_SPLAT_PATH = "splatPlyPath"
const val EXTRA_SPLAT_PANEL_INDEX = "splatPanelIndex"
const val EXTRA_SPLAT_Z_NEAR = "splatZNear"
const val EXTRA_SPLAT_CENTER_X = "splatCenterX"
const val EXTRA_SPLAT_CENTER_Y = "splatCenterY"
const val EXTRA_SPLAT_WIDTH = "splatFrontWidth"
const val EXTRA_SPLAT_HEIGHT = "splatFrontHeight"
const val EXTRA_SPLAT_VERTICES = "splatVertexCount"
const val EXTRA_SPLAT_Z_FAR = "splatZFar"
const val EXTRA_SPLAT_RADIUS = "splatRadius"
const val EXTRA_SPLAT_HALF_X = "splatHalfX"
const val EXTRA_SPLAT_HALF_Y = "splatHalfY"
const val EXTRA_SPLAT_HALF_Z = "splatHalfZ"

/** 分镜生成线程移交给独立查看器的唯一产物；窗口加载完 PLY 后负责删除缓存文件。 */
internal data class SplatPayload(
    val file: File,
    val bounds: SplatBounds,
    val panelIndex: Int,
)

private data class LoadedSplat(val resource: GaussianSplattingResource)

/**
 * 独立 3DGS 查看器。窗口里只有 GaussianSplattingComponent，没有漫画平面、照片投影网格
 * 或任何透明叠层，因此旧页面不可能遮住点云。打开时自动居中适配，之后可自由旋转缩放。
 */
@Composable
internal fun WindowContainerScope.SplatWindow() {
    PicoTheme {
        val args = bundle ?: android.os.Bundle.EMPTY
        val path = args.getString(EXTRA_SPLAT_PATH).orEmpty()
        val index = args.getInt(EXTRA_SPLAT_PANEL_INDEX, -1)
        val zNear = args.getFloat(EXTRA_SPLAT_Z_NEAR, 1f)
        val frontW = args.getFloat(EXTRA_SPLAT_WIDTH, 1f)
        val frontH = args.getFloat(EXTRA_SPLAT_HEIGHT, 1f)
        val bounds = SplatBounds(
            zNear = zNear,
            frontCx = args.getFloat(EXTRA_SPLAT_CENTER_X, 0f),
            frontCy = args.getFloat(EXTRA_SPLAT_CENTER_Y, 0f),
            frontW = frontW,
            frontH = frontH,
            vertexCount = args.getInt(EXTRA_SPLAT_VERTICES, 0),
            sizeBytes = 0L,
            zFar = args.getFloat(EXTRA_SPLAT_Z_FAR, zNear),
            radius = args.getFloat(
                EXTRA_SPLAT_RADIUS,
                maxOf(maxOf(frontW, frontH), zNear) * 0.5f,
            ).coerceAtLeast(0.08f),
            halfX = args.getFloat(EXTRA_SPLAT_HALF_X, frontW * 0.5f),
            halfY = args.getFloat(EXTRA_SPLAT_HALF_Y, frontH * 0.5f),
            halfZ = args.getFloat(
                EXTRA_SPLAT_HALF_Z,
                (args.getFloat(EXTRA_SPLAT_Z_FAR, zNear) - zNear).coerceAtLeast(0.01f) * 0.5f,
            ),
        )
        WindowName("3DGS 分镜", if (index >= 0) "独立点云视图 · 分镜 ${index + 1}" else "独立点云视图")
        SplatWindowBody(path, index, bounds)
    }
}

@Composable
private fun SplatWindowBody(path: String, panelIndex: Int, bounds: SplatBounds) {
    val context = LocalContext.current
    val appContext = remember { context.applicationContext }
    val navigator = LocalSpatialNavigator.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val session = remember(bounds) { SplatViewSession(bounds) }
    var loaded by remember { mutableStateOf<LoadedSplat?>(null) }
    var error by remember { mutableStateOf("") }
    var disposed by remember { mutableStateOf(false) }

    DisposableEffect(path) {
        disposed = false
        error = ""
        loaded = null
        var cancelled = false
        val thread = Thread({
            try {
                val file = File(path)
                if (!file.isFile || file.length() < 256L) throw IllegalStateException("PLY 文件不存在或为空")
                val mb = file.length() / (1024 * 1024.0)
                Log.i(TAG, "load standalone splat ${file.name} ${"%.1f".format(mb)}MB panel=$panelIndex")
                val resource = try {
                    GaussianSplattingResource.load(file.absolutePath, LoadType.FROM_STORAGE)
                } catch (fromStorage: Throwable) {
                    Log.w(TAG, "FROM_STORAGE failed in SplatWindow, retry memory", fromStorage)
                    val bytes = file.readBytes()
                    val direct = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                    direct.put(bytes)
                    direct.flip()
                    GaussianSplattingResource.loadFromMemory(direct, "ply")
                }
                main.post {
                    if (cancelled || disposed) {
                        runCatching { resource.close() }
                    } else {
                        loaded = LoadedSplat(resource)
                        runCatching { file.delete() }
                        Log.i(TAG, "standalone splat loaded panel=$panelIndex")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "standalone splat load failed", t)
                main.post {
                    if (!cancelled && !disposed) error = t.message?.take(140) ?: "点云加载失败"
                }
            }
        }, "splat-window-load").apply { isDaemon = true; start() }

        onDispose {
            cancelled = true
            disposed = true
            session.release()
            loaded?.let { runCatching { it.resource.close() } }
            loaded = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val ready = loaded
        if (ready == null) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (error.isBlank()) CircularProgressIndicator(modifier = Modifier.size(34.dp))
                Text(
                    text = if (error.isBlank()) "正在加载 3DGS 点云…" else "3DGS 加载失败：$error",
                    color = primary,
                    fontSize = 19.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Action(label = "关闭窗口", onClick = { navigator.closeWindowContainer() })
            }
        } else {
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current
            Column(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    val converter = LocalPhysicalLengthConverter.current
                    val widthMeters = converter.dpToLength(maxWidth, LengthUnit.Meters)
                    val heightMeters = converter.dpToLength(maxHeight, LengthUnit.Meters)
                    val gestureCtx = LocalContext.current
                    SpatialView(
                        modifier = Modifier.fillMaxSize().depth(8.dp).pointerInput(ready, session.hasSplat) {
                            val target = session.gestureTarget ?: return@pointerInput
                            if (!session.hasSplat) return@pointerInput
                            val pinch = HandPinchTracker(gestureCtx, scope)
                            pinch.start()
                            var latchedMode = 0 // 0=未定, 1=移动, 2=旋转, 3=缩放
                            fun decideSingleHandMode(): Int {
                                val (l, r) = pinch.snapshot()
                                val left = l.isFinite() && l < 0.052f
                                val right = r.isFinite() && r < 0.052f
                                return when {
                                    left && (!right || l + 0.004f < r) -> 2
                                    right -> 1
                                    else -> 0
                                }
                            }
                            try {
                                detectSpatialTransformGesture(
                                    context = gestureCtx,
                                    targetedToEntity = TargetEntity.hit(target),
                                    constraintsRotationAxis = null,
                                    onTransformBegin = { latchedMode = decideSingleHandMode() },
                                    onTransformEnd = { latchedMode = 0 },
                                    onTransformCancel = { latchedMode = 0 },
                                    onTransform = { value ->
                                        if (!session.hasSplat) return@detectSpatialTransformGesture
                                        val d = value.dragAmount
                                        val factor = value.scaleValue
                                        val hasScale = factor.isFinite() && factor != 1f && factor in 0.5f..2f && abs(factor - 1f) > 0.004f
                                        if (hasScale || (latchedMode == 3 && factor.isFinite() && factor != 1f && factor in 0.5f..2f)) {
                                            latchedMode = 3
                                            session.scaleBy(factor)
                                        } else if (latchedMode != 3) {
                                            if (latchedMode == 0) latchedMode = decideSingleHandMode().takeIf { it != 0 } ?: 1
                                            val dx = if (d.x.isFinite()) converter.run { dpToLength(d.x.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f) else 0f
                                            val dy = if (d.y.isFinite()) -converter.run { dpToLength(d.y.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f) else 0f
                                            val dz = if (d.z.isFinite()) converter.run { dpToLength(d.z.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f) else 0f
                                            if (latchedMode == 2) {
                                                session.rotate(dx + dz, -dy, SPLAT_ROTATE_RADIANS_PER_METER)
                                            } else if (abs(dx) > 0.0005f || abs(dy) > 0.0005f || abs(dz) > 0.0005f) {
                                                session.translateBy(dx, dy, dz)
                                            }
                                        }
                                    },
                                )
                            } finally {
                                pinch.stop()
                            }
                        },
                        initial = { content, _ ->
                            session.bind({ e -> content.addEntity(e) }, { e -> content.removeEntity(e) }, widthMeters, heightMeters)
                            session.attach(ready.resource)
                        },
                    )
                    LaunchedEffect(widthMeters, heightMeters) { session.resize(widthMeters, heightMeters) }

                    // 触屏/模拟器：单指拖动旋转，双指拖动平移，双指捏合缩放；与手势射线并存。
                    Box(
                        modifier = Modifier.fillMaxSize().pointerInput(ready, session.hasSplat) {
                            if (!session.hasSplat) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var prev = down.position
                                var prevSpan = 0f
                                var prevMid: Offset? = null
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size >= 2) {
                                        val a = pressed[0].position
                                        val b = pressed[1].position
                                        val span = (a - b).getDistance()
                                        val mid = (a + b) * 0.5f
                                        if (prevSpan > 0f && span > 0f && prevSpan != span) {
                                            val f = span / prevSpan
                                            if (f.isFinite() && abs(f - 1f) > 0.004f) session.scaleBy(f)
                                        }
                                        prevSpan = span
                                        prevMid?.let { pm ->
                                            val pan = mid - pm
                                            val dx = converter.run { dpToLength(pan.x.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f)
                                            val dy = -converter.run { dpToLength(pan.y.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f)
                                            if (abs(dx) > 0.0005f || abs(dy) > 0.0005f) session.translateBy(dx, dy, 0f)
                                        }
                                        prevMid = mid
                                        prev = mid
                                    } else {
                                        val pos = pressed[0].position
                                        if (pos != prev) {
                                            val pan = pos - prev
                                            val dx = converter.run { dpToLength(pan.x.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f)
                                            val dy = -converter.run { dpToLength(pan.y.toDp(), LengthUnit.Meters) }.coerceIn(-0.4f, 0.4f)
                                            if (abs(dx) > 0.0005f || abs(dy) > 0.0005f) {
                                                session.rotate(dx, dy, SPLAT_ROTATE_RADIANS_PER_METER)
                                            }
                                        }
                                        prev = pos
                                        prevSpan = 0f
                                        prevMid = null
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                        .height(58.dp).clip(RoundedCornerShape(20.dp))
                        .backgroundMaterial(style = Material.Thick)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Action(label = "复位视角", onClick = { session.resetPose() })
                    Action(label = "左转", onClick = { session.rotateStep(-SPLAT_ROTATE_BUTTON_DEG) })
                    Action(label = "右转", onClick = { session.rotateStep(SPLAT_ROTATE_BUTTON_DEG) })
                    Action(label = "关闭", onClick = { navigator.closeWindowContainer() })
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "单指拖动旋转 · 双指移动/捏合缩放",
                        color = secondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 独立窗口内的 3DGS 姿态与世界变换；坐标统一为一个 DisplayEntityUnit。 */
private class SplatViewSession(bounds: SplatBounds) {
    private val bounds = bounds
    private var pivot: Entity? = null
    private var hitBox: Entity? = null
    private var addToScene: ((Entity) -> Unit)? = null
    private var removeFromScene: ((Entity) -> Unit)? = null
    private var viewW = 1f
    private var viewH = 1f
    private var baseScale = 1f
    private var userScale = 1f
    private var yawDeg = 0f
    private var pitchDeg = 0f
    private var offsetX = 0f
    private var offsetY = 0f
    private var offsetZ = 0f

    var hasSplat by mutableStateOf(false)
        private set

    val gestureTarget: Entity? get() = hitBox

    fun bind(add: (Entity) -> Unit, remove: (Entity) -> Unit, width: Float, height: Float) {
        addToScene = add
        removeFromScene = remove
        viewW = width.coerceAtLeast(0.05f)
        viewH = height.coerceAtLeast(0.05f)
        // 新 Content 需要接管同一个交互根；实体本身不变，资源也不重复加载。
        pivot?.let { pv -> runCatching { add(pv) } }
    }

    fun resize(width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        viewW = width
        viewH = height
        if (hasSplat) {
            baseScale = fitScale()
            applyPose()
        }
    }

    private fun fitScale(): Float {
        return frameSplat(viewW, viewH, bounds).baseScale
    }

    fun attach(resource: GaussianSplattingResource) {
        if (hasSplat) return
        baseScale = fitScale()
        val pv = Entity()
        pv.setName("StandaloneSplatPivot")
        val pvTr = transform(pv)
        val initial = frameSplat(viewW, viewH, bounds)
        pvTr.setPosition(Vector3(0f, 0f, initial.centerZ))
        pvTr.setQuaternion(EulerAngles(0f, 0f, 0f).toQuat())
        pvTr.setScaleVector(Vector3(initial.appliedScale))

        // SHARP 是相机坐标：X180 翻正 Y/Z，再平移三维包围盒中心（含深度中心）。
        // 新点云的平面、深度中心在 (centerX+, centerY+, (zNear+zFar)/2)，翻转后重心正落在枢轴上。
        val flip = Entity()
        flip.setName("StandaloneSplatFlip")
        transform(flip).apply {
            setPosition(Vector3(0f))
            setQuaternion(EulerAngles(180f, 0f, 0f).toQuat())
            setScaleVector(Vector3(1f))
        }
        flip.setParent(pv)

        val splat = Entity()
        splat.setName("StandaloneGaussianSplat")
        splat.components.set(GaussianSplattingComponent().apply {
            gaussianSplattingResource = resource
            enablePerformanceMode = false
        })
        transform(splat).apply {
            setPosition(Vector3(-bounds.frontCx, -bounds.frontCy, -(bounds.zNear + bounds.zFar) * 0.5f))
            setQuaternion(EulerAngles(0f, 0f, 0f).toQuat())
            setScaleVector(Vector3(1f))
        }
        splat.setParent(flip)

        // 命中体跟随真实点云中心（翻转后的 +zNear），比旧阅读格命中盒更可靠。
        val box = Entity()
        box.setName("StandaloneSplatHitBox")
        runCatching {
            // 包围球始终覆盖主体；交互射线从任意旋转角度都能抓到点云。
            val diameter = (bounds.radius.coerceAtLeast(0.04f) * 2.05f)
            val size = Vector3(diameter, diameter, diameter)
            box.components.set(CollisionComponent(listOf(ShapeResource.createBox(size)), PhysicsMaterialResource(0.5f, 0.5f, 0f)))
            box.components.set(InteractableComponent())
        }.onFailure { Log.w(TAG, "standalone hitbox create failed", it) }
        transform(box).apply {
            setPosition(Vector3(0f, 0f, 0f))
            setQuaternion(EulerAngles(0f, 0f, 0f).toQuat())
            setScaleVector(Vector3(1f))
        }
        box.setParent(pv)

        pivot = pv
        hitBox = box
        hasSplat = true
        addToScene?.invoke(pv)
        applyPose()
        Log.i(TAG, "standalone splat attached view=${viewW}x${viewH} fitScale=$baseScale bounds=$bounds")
    }

    /** dx/dy 为米；灵敏度为弧度/米，转换为角度后更新姿态。 */
    fun rotate(dx: Float, dy: Float, radiansPerMeter: Float) {
        if (!hasSplat) return
        val factor = radiansPerMeter.coerceIn(0.1f, 12f) * RAD_TO_DEG
        if (dx.isFinite()) yawDeg = (yawDeg - dx * factor).coerceIn(-MAX_YAW_DEG, MAX_YAW_DEG)
        if (dy.isFinite()) pitchDeg = (pitchDeg + dy * factor).coerceIn(-MAX_PITCH_DEG, MAX_PITCH_DEG)
        applyPose()
    }

    /** 工具栏的固定角度旋转，也方便触摸用户不依赖手势完成查看。 */
    fun rotateStep(yawDelta: Float) {
        if (!hasSplat || !yawDelta.isFinite()) return
        yawDeg = (yawDeg + yawDelta).coerceIn(-MAX_YAW_DEG, MAX_YAW_DEG)
        applyPose()
    }

    fun translateBy(dx: Float, dy: Float, dz: Float) {
        if (!hasSplat) return
        if (dx.isFinite()) offsetX = (offsetX + dx * TRANSLATE_DAMPING).coerceIn(-8f, 8f)
        if (dy.isFinite()) offsetY = (offsetY + dy * TRANSLATE_DAMPING).coerceIn(-2f, 4f)
        if (dz.isFinite()) offsetZ = (offsetZ + dz * TRANSLATE_DAMPING).coerceIn(-8f, 8f)
        applyPose()
    }

    fun scaleBy(factor: Float) {
        if (!hasSplat || !factor.isFinite() || factor <= 0f) return
        userScale = (userScale * factor).coerceIn(MIN_USER_SCALE, MAX_USER_SCALE)
        applyPose()
    }

    fun resetPose() {
        yawDeg = 0f; pitchDeg = 0f; userScale = 1f
        offsetX = 0f; offsetY = 0f; offsetZ = 0f
        applyPose()
    }

    private fun applyPose() {
        val pv = pivot ?: return
        val tr = transform(pv)
        val grounding = frameSplat(viewW, viewH, bounds, userScale, pitchDeg, yawDeg)
        baseScale = grounding.baseScale
        tr.setQuaternion(EulerAngles(pitchDeg, yawDeg, 0f).toQuat())
        // 按当前朝向把主体完整放在可见深度内；到边界时缩放让位，不再把点云推到相机外丢失。
        tr.setPosition(Vector3(offsetX, offsetY, grounding.centerZ + offsetZ))
        tr.setScaleVector(Vector3(grounding.appliedScale))
    }

    fun release() {
        hasSplat = false
        val old = pivot
        pivot = null
        hitBox = null
        runCatching { if (old != null) removeFromScene?.invoke(old) }
        runCatching { old?.destroy(true) }
        addToScene = null
        removeFromScene = null
    }

    private fun transform(e: Entity): TransformComponent =
        e.components[TransformComponent::class.java] ?: TransformComponent().also { e.components.set(it) }

    companion object {
        const val MAX_YAW_DEG = 180f
        const val MAX_PITCH_DEG = 55f
        const val MIN_USER_SCALE = 0.25f
        const val MAX_USER_SCALE = 8f
        const val TRANSLATE_DAMPING = 0.72f
        const val RAD_TO_DEG = 57.29578f
    }
}

private const val SPLAT_ROTATE_RADIANS_PER_METER = 4.5f
private const val SPLAT_ROTATE_BUTTON_DEG = 15f
private const val TAG = "SplatWindow"
