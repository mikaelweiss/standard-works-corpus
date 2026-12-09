package dev.openchatui.ui.composer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.conversation.MenuItem
import dev.openchatui.ui.foundation.FloatingCircleButton
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.PreviewPhotoSample
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.codeBackgroundColor
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.jpegBytes
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.surfaceColor
import dev.openchatui.ui.foundation.userBubbleColor
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Camera drawer that opens directly below the composer card, about keyboard height.
 *
 * With a camera and permission it shows a live CameraX preview. Without one, or when
 * [samplePhoto] is set for demos, it shows a framed sample viewfinder and the shutter attaches a
 * sample photo. When camera access is off it says so and the shutter is disabled.
 */
@Composable
public fun InlineCameraDrawer(
    onCapture: (ChatAttachment) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    samplePhoto: PreviewPhotoSample? = null,
    height: Dp = 320.dp,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val camera = remember { CameraCaptureModel(context.applicationContext) }
    var isFullScreen by remember { mutableStateOf(false) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val closeDistance = with(LocalDensity.current) { 80.dp.toPx() }

    val scope = rememberCoroutineScope()
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        scope.launch { camera.onPermissionResult(granted, lifecycleOwner) }
    }
    LaunchedEffect(samplePhoto) {
        camera.start(samplePhoto != null, lifecycleOwner) { permissionLauncher.launch(Manifest.permission.CAMERA) }
    }
    DisposableEffect(Unit) { onDispose { camera.stop() } }

    Box(
        modifier
            .fillMaxWidth()
            .offset { IntOffset(0, dragOffset.coerceAtLeast(0f).toInt()) }
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> dragOffset += delta },
                onDragStopped = {
                    if (dragOffset > closeDistance) onClose()
                    dragOffset = 0f
                },
            ),
    ) {
        CameraSurface(
            camera = camera,
            samplePhoto = samplePhoto,
            isFullScreen = false,
            showsPreview = !isFullScreen,
            onCapture = onCapture,
            onClose = onClose,
            onFullScreen = { isFullScreen = true },
            modifier = Modifier.fillMaxWidth().height(height),
        )
    }

    if (isFullScreen) {
        Dialog(
            onDismissRequest = { isFullScreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            CameraSurface(
                camera = camera,
                samplePhoto = samplePhoto,
                isFullScreen = true,
                showsPreview = true,
                onCapture = {
                    onCapture(it)
                    isFullScreen = false
                },
                onClose = { isFullScreen = false },
                onFullScreen = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Viewfinder plus floating controls, shared by the drawer and its full-screen mode. */
@Composable
private fun CameraSurface(
    camera: CameraCaptureModel,
    samplePhoto: PreviewPhotoSample?,
    isFullScreen: Boolean,
    showsPreview: Boolean,
    onCapture: (ChatAttachment) -> Unit,
    onClose: () -> Unit,
    onFullScreen: (() -> Unit)?,
    modifier: Modifier,
) {
    val theme = LocalChatTheme.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var menuOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        when (camera.status) {
            CameraStatus.Live -> if (showsPreview) {
                AndroidView(
                    factory = { viewContext ->
                        PreviewView(viewContext).apply {
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        }
                    },
                    update = { view -> camera.preview.surfaceProvider = view.surfaceProvider },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SimulatedViewfinder(caption = null)
            }
            CameraStatus.Starting -> SimulatedViewfinder(caption = null)
            CameraStatus.Simulated -> SimulatedViewfinder(caption = "Sample camera")
            CameraStatus.Denied -> SimulatedViewfinder(caption = "Camera access is off in Settings")
        }

        Column(Modifier.fillMaxSize().then(if (isFullScreen) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier)) {
            if (!isFullScreen) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 8.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(theme.primaryTextColor.copy(alpha = 0.35f)),
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = if (isFullScreen) 16.dp else 6.dp)) {
                FloatingCircleButton(OpenChatIcons.Close, if (isFullScreen) "Exit full screen" else "Close camera", onClose, size = 36.dp)
                Spacer(Modifier.weight(1f))
                Box {
                    FloatingCircleButton(OpenChatIcons.More, "Camera options", { menuOpen = true }, size = 36.dp)
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = theme.elevatedSurfaceColor) {
                        MenuItem("Flip camera", OpenChatIcons.FlipCamera, onClick = {
                            menuOpen = false
                            camera.flip(lifecycleOwner)
                        }, enabled = camera.status == CameraStatus.Live)
                        MenuItem(if (camera.isFlashOn) "Flash off" else "Flash on", OpenChatIcons.Flash, onClick = {
                            menuOpen = false
                            camera.toggleFlash()
                        }, enabled = camera.status == CameraStatus.Live)
                        if (onFullScreen != null) {
                            MenuItem("Full screen", OpenChatIcons.FullScreen, onClick = {
                                menuOpen = false
                                onFullScreen()
                            })
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            ShutterButton(
                isBusy = camera.isCapturing,
                enabled = camera.canCapture,
                onClick = {
                    scope.launch { camera.capture(samplePhoto)?.let(onCapture) }
                },
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = if (isFullScreen) 48.dp else 22.dp),
            )
        }
    }
}

@Composable
private fun ShutterButton(isBusy: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val theme = LocalChatTheme.current
    val innerScale by animateFloatAsState(if (isBusy) 0.85f else 1f, label = "shutter")
    Box(
        modifier
            .size(64.dp)
            .clip(CircleShape)
            .border(3.dp, theme.primaryTextColor.copy(alpha = if (enabled) 1f else 0.4f), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "Take photo"
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(52.dp).scale(innerScale).clip(CircleShape).background(theme.primaryTextColor.copy(alpha = if (enabled) 1f else 0.4f)))
    }
}

/** Dark studio viewfinder with corner framing marks and, when there's no live preview, one short caption at the top. */
@Composable
private fun SimulatedViewfinder(caption: String?) {
    val theme = LocalChatTheme.current
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(theme.elevatedSurfaceColor, theme.codeBackgroundColor)))) {
        val color = theme.primaryTextColor.copy(alpha = 0.45f)
        Canvas(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 64.dp)) {
            val length = minOf(size.width, size.height) * 0.14f
            val stroke = 2.dp.toPx()
            val corners = listOf(
                Triple(Offset(0f, 0f), 1f, 1f),
                Triple(Offset(size.width, 0f), -1f, 1f),
                Triple(Offset(0f, size.height), 1f, -1f),
                Triple(Offset(size.width, size.height), -1f, -1f),
            )
            for ((corner, dx, dy) in corners) {
                drawLine(color, Offset(corner.x, corner.y + dy * length), corner, stroke, StrokeCap.Round)
                drawLine(color, corner, Offset(corner.x + dx * length, corner.y), stroke, StrokeCap.Round)
            }
        }
        if (caption != null) {
            Text(caption, style = theme.captionStyle.copy(color = theme.mutedTextColor), maxLines = 1, modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp))
        }
    }
}

internal enum class CameraStatus { Starting, Live, Simulated, Denied }

/** Owns the CameraX use cases. All calls happen on the main thread. */
internal class CameraCaptureModel(private val context: Context) {
    var status: CameraStatus by mutableStateOf(CameraStatus.Starting)
        private set
    var isCapturing: Boolean by mutableStateOf(false)
        private set
    var isFlashOn: Boolean by mutableStateOf(false)
        private set

    val preview: Preview = Preview.Builder().build()
    private val imageCapture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
    private var provider: ProcessCameraProvider? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private val log = OpenChatLog("UI.Camera")

    val canCapture: Boolean
        get() = when (status) {
            CameraStatus.Live, CameraStatus.Simulated -> !isCapturing
            CameraStatus.Starting, CameraStatus.Denied -> false
        }

    private val hasCamera: Boolean
        get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /** Uses the sample viewfinder for demos and devices without a camera, otherwise asks for access and binds. */
    suspend fun start(useSample: Boolean, owner: LifecycleOwner, requestPermission: () -> Unit) {
        if (useSample || !hasCamera) {
            status = CameraStatus.Simulated
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            bind(owner)
        } else {
            requestPermission()
        }
    }

    suspend fun onPermissionResult(granted: Boolean, owner: LifecycleOwner) {
        if (granted) bind(owner) else status = CameraStatus.Denied
    }

    private suspend fun cameraProvider(): ProcessCameraProvider = suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                continuation.resume(future.get())
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private suspend fun bind(owner: LifecycleOwner) {
        try {
            provider = cameraProvider()
            bindSync(owner)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.error("Camera provider unavailable: $error")
            status = CameraStatus.Simulated
        }
    }

    private fun bindSync(owner: LifecycleOwner) {
        val provider = provider ?: return
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        try {
            provider.unbind(preview, imageCapture)
            provider.bindToLifecycle(owner, selector, preview, imageCapture)
            status = CameraStatus.Live
        } catch (error: IllegalArgumentException) {
            log.error("Camera binding failed: $error")
            status = CameraStatus.Simulated
        } catch (error: IllegalStateException) {
            log.error("Camera binding failed: $error")
            status = CameraStatus.Simulated
        }
    }

    fun stop() {
        provider?.unbind(preview, imageCapture)
    }

    fun flip(owner: LifecycleOwner) {
        if (status != CameraStatus.Live) return
        val previous = lensFacing
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        val hasLens = try {
            provider?.hasCamera(CameraSelector.Builder().requireLensFacing(lensFacing).build()) ?: false
        } catch (error: Exception) {
            log.error("Checking for the other camera failed: $error")
            false
        }
        if (!hasLens) {
            lensFacing = previous
            return
        }
        bindSync(owner)
    }

    fun toggleFlash() {
        isFlashOn = !isFlashOn
        imageCapture.flashMode = if (isFlashOn) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
    }

    /** Takes a photo, or in sample mode returns the sample photo or a rendered sample scene. */
    suspend fun capture(sample: PreviewPhotoSample?): ChatAttachment? {
        if (!canCapture) return null
        isCapturing = true
        try {
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd 'at' HH.mm.ss"))
            if (status == CameraStatus.Live) {
                val data = takePicture() ?: return null
                return ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "Photo $stamp.jpg", mimeType = "image/jpeg", data = data)
            }
            if (sample != null) {
                val extension = if (sample.mimeType == "image/png") "png" else "jpg"
                return ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "Photo $stamp.$extension", mimeType = sample.mimeType, data = sample.data)
            }
            val data = withContext(Dispatchers.Default) { jpegBytes(sampleScene(ChatTheme.DefaultDark)) }
            return ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "Photo $stamp.jpg", mimeType = "image/jpeg", data = data)
        } finally {
            isCapturing = false
        }
    }

    private suspend fun takePicture(): ByteArray? {
        val image = suspendCancellableCoroutine<ImageProxy?> { continuation ->
            imageCapture.takePicture(
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        if (continuation.isActive) continuation.resume(image) else image.close()
                    }

                    override fun onError(exception: ImageCaptureException) {
                        log.error("Photo capture failed: $exception")
                        if (continuation.isActive) continuation.resume(null)
                    }
                },
            )
        } ?: return null
        return withContext(Dispatchers.Default) {
            image.use { proxy ->
                val rotation = proxy.imageInfo.rotationDegrees
                var bitmap = proxy.toBitmap()
                if (rotation != 0) {
                    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                    bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                }
                jpegBytes(bitmap)
            }
        }
    }

    /** A deterministic sample photo drawn from theme colors, used when there's no camera. */
    private fun sampleScene(theme: ChatTheme): Bitmap {
        val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 600f, 800f, theme.userBubbleColor.toArgb(), theme.canvasColor.toArgb(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 600f, 800f, paint)
        paint.shader = null
        paint.color = theme.accentColor.copy(alpha = 0.85f).toArgb()
        canvas.drawCircle(390f, 330f, 110f, paint)
        paint.color = theme.surfaceColor.toArgb()
        canvas.drawRoundRect(RectF(110f, 430f, 370f, 590f), 36f, 36f, paint)
        return bitmap
    }
}

