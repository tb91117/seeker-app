package app.tailguard.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.tailguard.domain.TargetParser
import app.tailguard.qr.QrDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Scan a QR code with the camera (CameraX + ZXing), or import a picture of one (screenshots, and emulators,
 * whose camera shows a virtual scene). The code's text goes through the same parser as pasted text.
 */
@Composable
fun QrScanScreen(onResult: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var message by remember { mutableStateOf<String?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var lastRejected by remember { mutableStateOf<String?>(null) }

    fun handle(text: String?, fromPicture: Boolean) {
        if (done) return
        when {
            text == null -> if (fromPicture) message = "No QR code found in that picture. Try a sharper or closer one."
            TargetParser.parse(text) == null -> if (fromPicture || text != lastRejected) {
                lastRejected = text
                message = "That QR code holds no Solana token address or supported link: “${text.take(80)}”"
            }
            else -> {
                done = true
                onResult(text)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) message = "Without the camera you can still import a picture of the QR code."
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                importing = true
                val text = withContext(Dispatchers.Default) { runCatching { decodePicture(context, uri) }.getOrNull() }
                importing = false
                handle(text, fromPicture = true)
            }
        }
    }
    LaunchedEffect(Unit) {
        if (hasCamera && !granted) permission.launch(Manifest.permission.CAMERA)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            TextButton(onClick = onClose) { Text("‹ Back") }
            Text("Scan a QR code", style = MaterialTheme.typography.titleMedium)
        }
        Box(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp).background(Color.Black, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                !hasCamera -> Text("This device has no camera.", color = Color.White, modifier = Modifier.padding(24.dp))
                !granted -> Text("Camera permission is needed to scan live.", color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                cameraError != null -> Text(cameraError!!, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                else -> {
                    CameraQrPreview(
                        onText = { handle(it, fromPicture = false) },
                        onError = { cameraError = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Aiming square.
                    Box(Modifier.size(220.dp).border(BorderStroke(3.dp, Color.White.copy(alpha = 0.85f)), RoundedCornerShape(20.dp)))
                }
            }
            if (importing) CircularProgressIndicator()
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                message ?: "Point the camera at a token's QR code: a mint address, a GeckoTerminal, DexScreener or pump.fun link, or a Solana Pay request.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text("Import a picture")
                }
                if (hasCamera && !granted) Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            }
            Text("Decoded on this phone. Only the address it finds is looked up.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.padding(4.dp))
        }
    }
}

@Composable
private fun CameraQrPreview(onText: (String) -> Unit, onError: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val latestOnText by rememberUpdatedState(onText)
    val latestOnError by rememberUpdatedState(onError)

    DisposableEffect(lifecycleOwner) {
        val analyzerThread = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            try {
                val cameras = future.get().also { provider = it }
                val selector = when {
                    cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    cameras.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> {
                        latestOnError("No camera found. Import a picture of the QR code instead.")
                        return@addListener
                    }
                }
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            .build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analyzerThread) { image ->
                    val text = try {
                        decodeFrame(image)
                    } catch (e: RuntimeException) {
                        null
                    } finally {
                        image.close()
                    }
                    if (text != null) main.execute { if (!disposed) latestOnText(text) }
                }
                cameras.unbindAll()
                cameras.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            } catch (e: Exception) {
                latestOnError("The camera couldn't start (${e.message ?: e.javaClass.simpleName}). Import a picture of the QR code instead.")
            }
        }, main)
        onDispose {
            disposed = true
            provider?.unbindAll()
            analyzerThread.shutdown()
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

/** The Y (luminance) plane of a YUV_420_888 frame is all ZXing needs. */
private fun decodeFrame(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val width = image.width
    val height = image.height
    if (width <= 0 || height <= 0 || bytes.size < plane.rowStride * (height - 1) + width) return null
    return QrDecoder.decodeFrame(bytes, width, height, plane.rowStride)
}

/** Decodes an imported picture, scaled down to at most 2048 px on its longer side. */
private fun decodePicture(context: Context, uri: Uri): String? {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    val bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    return try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        QrDecoder.decodePixels(pixels, bitmap.width, bitmap.height)
    } finally {
        bitmap.recycle()
    }
}
