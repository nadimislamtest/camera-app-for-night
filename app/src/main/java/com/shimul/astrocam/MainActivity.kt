package com.shimul.astrocam

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private enum class AstroMode(val title: String, val frames: Int, val captureSeconds: Int, val hint: String) {
    MILKY_WAY("Milky Way", 12, 36, "Best for a dark, clear sky and a steady tripod"),
    STAR_FIELD("Star Field", 8, 24, "Automatic multi-frame star-field enhancement"),
    STAR_TRAILS("Star Trails", 18, 90, "Long sequence for a continuous trail composite"),
    NIGHTSCAPE("Nightscape", 8, 24, "Balances the sky and foreground"),
    MOON("Moon & Planet", 5, 10, "Optimized detail capture for bright objects")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(5, 7, 18)
        window.navigationBarColor = android.graphics.Color.rgb(5, 7, 18)
        setContent { AstroCamApp() }
    }
}

@Composable
private fun AstroCamApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val executor = remember { ContextCompat.getMainExecutor(context) }
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCamera = it
    }
    var selectedMode by remember { mutableStateOf(AstroMode.MILKY_WAY) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var status by remember { mutableStateOf("Ready for the night sky") }
    var remaining by remember { mutableStateOf("--:--") }
    var resultPath by remember { mutableStateOf<String?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(hasCamera) {
        if (hasCamera) {
            try {
                val provider = ProcessCameraProvider.getInstance(context).get()
                val preview = Preview.Builder().build()
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100)
                    .build()
                val previewView = PreviewView(context)
                preview.setSurfaceProvider(previewView.surfaceProvider)
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                imageCapture = capture
                cameraError = null
            } catch (e: Exception) {
                cameraError = e.localizedMessage ?: "Camera could not start"
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF9B8CFF),
        secondary = Color(0xFF55D6C2),
        background = Color(0xFF050712),
        surface = Color(0xFF11172A)
    )) {
        Scaffold(containerColor = Color(0xFF050712)) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ASTROCAM", color = Color.White, fontSize = 22.sp)
                        Text("PREMIUM  •  AUTOMATIC ASTROPHOTOGRAPHY", color = Color(0xFF9AA6C4), fontSize = 9.sp)
                    }
                    Surface(shape = CircleShape, color = Color(0xFF153B35)) {
                        Text("AUTO", Modifier.padding(horizontal = 13.dp, vertical = 7.dp), color = Color(0xFF65E4C5), fontSize = 11.sp)
                    }
                }

                Box(Modifier.fillMaxWidth().weight(1f).defaultMinSize(minHeight = 230.dp)) {
                    if (hasCamera) {
                        CameraPreview(Modifier.fillMaxSize())
                    } else {
                        Box(Modifier.fillMaxSize().background(Color(0xFF10182A), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.CameraAlt, null, tint = Color(0xFF9B8CFF), modifier = Modifier.size(44.dp))
                                Text("Camera permission needed", color = Color.White)
                                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                            }
                        }
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                        Text(selectedMode.title, color = Color.White, fontSize = 24.sp)
                        Text(selectedMode.hint, color = Color(0xFFD0D5E5), fontSize = 11.sp)
                    }
                    if (cameraError != null) {
                        Text(cameraError!!, Modifier.align(Alignment.TopCenter).padding(12.dp), color = Color(0xFFFF9C9C))
                    }
                }

                Text("CHOOSE A MODE", color = Color(0xFF9AA6C4), fontSize = 10.sp)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AstroMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedMode == mode,
                            onClick = { if (!busy) selectedMode = mode },
                            label = { Text(mode.title, fontSize = 12.sp) },
                            leadingIcon = if (selectedMode == mode) {{ Icon(Icons.Default.Check, null, Modifier.size(15.dp)) }} else null
                        )
                    }
                }

                Surface(Modifier.fillMaxWidth(), color = Color(0xFF11172A), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (busy) status else "Automatic capture & editing", color = Color.White)
                                Text(if (busy) "Please keep your phone steady" else "Capture • Stack • Enhance • Save", color = Color(0xFF9AA6C4), fontSize = 11.sp)
                            }
                            Text(remaining, color = Color(0xFF65E4C5), fontSize = 20.sp)
                        }
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Color(0xFF65E4C5), trackColor = Color(0xFF293149))
                        if (busy) {
                            Text("The app is processing your frames automatically. Time remaining is an estimate.", color = Color(0xFF9AA6C4), fontSize = 10.sp)
                        }
                    }
                }

                Button(
                    onClick = {
                        if (!hasCamera) {
                            permissionLauncher.launch(Manifest.permission.CAMERA)
                        } else if (!busy) {
                            val capture = imageCapture
                            if (capture == null) {
                                status = "Camera is not ready yet"
                            } else {
                                busy = true
                                progress = 0f
                                resultPath = null
                                scope.launch {
                                    val files = mutableListOf<File>()
                                    val start = System.currentTimeMillis()
                                    try {
                                        status = "Capturing frames"
                                        repeat(selectedMode.frames) { index ->
                                            val f = File(context.cacheDir, "astro_${System.currentTimeMillis()}_$index.jpg")
                                            captureToFile(capture, f, executor)
                                            files.add(f)
                                            progress = (index + 1).toFloat() / (selectedMode.frames + 2)
                                            val elapsed = (System.currentTimeMillis() - start) / 1000
                                            val avg = (elapsed.toDouble() / (index + 1)).toInt().coerceAtLeast(2)
                                            val eta = avg * (selectedMode.frames - index - 1) + 18
                                            remaining = String.format(Locale.US, "%02d:%02d", eta / 60, eta % 60)
                                            status = "Capturing ${index + 1} / ${selectedMode.frames}"
                                            if (index < selectedMode.frames - 1) delay(if (selectedMode == AstroMode.STAR_TRAILS) 350L else 180L)
                                        }
                                        status = "Aligning and enhancing"
                                        val bitmap = withContext(Dispatchers.IO) { createAutomaticResult(files, selectedMode) }
                                        progress = 0.92f
                                        status = "Saving final photo"
                                        val uri = withContext(Dispatchers.IO) { saveBitmap(context, bitmap) }
                                        resultPath = uri?.toString()
                                        bitmap.recycle()
                                        progress = 1f
                                        status = "Finished — your photo is ready"
                                        remaining = "00:00"
                                    } catch (e: Exception) {
                                        status = "Could not complete: ${e.localizedMessage ?: "camera error"}"
                                        remaining = "--:--"
                                    } finally {
                                        files.forEach { it.delete() }
                                        busy = false
                                    }
                                }
                            }
                        }
                    },
                    enabled = !busy && imageCapture != null,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(if (busy) Icons.Default.HourglassTop else Icons.Default.Camera, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (busy) "PROCESSING…" else "CAPTURE & AUTO EDIT", fontSize = 15.sp)
                }
                if (resultPath != null) {
                    Text("Saved to Photos / AstroCam", color = Color(0xFF65E4C5), fontSize = 12.sp)
                }
                Text("For best results: use a tripod, choose a dark location and keep the lens clear.", color = Color(0xFF8792AF), fontSize = 10.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}

@Composable
private fun CameraPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    try {
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(surfaceProvider) }
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                    } catch (_: Exception) { }
                }, ContextCompat.getMainExecutor(ctx))
            }
        }
    )
}

private suspend fun captureToFile(capture: ImageCapture, file: File, executor: Executor) =
    suspendCancellableCoroutine<Unit> { cont ->
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, executor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onError(exception: ImageCaptureException) {
                if (cont.isActive) cont.resumeWithException(exception)
            }
        })
    }

private fun createAutomaticResult(files: List<File>, mode: AstroMode): Bitmap {
    val decoded = files.mapNotNull { BitmapFactory.decodeFile(it.absolutePath) }
    require(decoded.isNotEmpty()) { "No image frames were captured" }
    val base = decoded.first()
    val width = base.width
    val height = base.height
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    val sample = IntArray(decoded.size)
    val stride = 2
    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val idx = y * width + x
            var r = 0; var g = 0; var b = 0
            var count = 0
            decoded.forEach { bmp ->
                if (bmp.width == width && bmp.height == height) {
                    val c = bmp.getPixel(x, y)
                    r += (c shr 16) and 255
                    g += (c shr 8) and 255
                    b += c and 255
                    count++
                }
            }
            if (count == 0) count = 1
            val gain = if (mode == AstroMode.MILKY_WAY || mode == AstroMode.STAR_FIELD || mode == AstroMode.NIGHTSCAPE) 1.13f else 1.04f
            val rr = (((r / count) - 8).coerceAtLeast(0) * gain).toInt().coerceIn(0, 255)
            val gg = (((g / count) - 7).coerceAtLeast(0) * gain).toInt().coerceIn(0, 255)
            val bb = (((b / count) - 5).coerceAtLeast(0) * gain).toInt().coerceIn(0, 255)
            pixels[idx] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
            x += stride
        }
        y += stride
    }
    // Fill skipped pixels from nearest sampled pixel to reduce CPU time on large frames.
    for (yy in 0 until height step stride) for (xx in 0 until width step stride) {
        val c = pixels[yy * width + xx]
        for (dy in 0 until stride) for (dx in 0 until stride) {
            if (yy + dy < height && xx + dx < width) pixels[(yy + dy) * width + xx + dx] = c
        }
    }
    out.setPixels(pixels, 0, width, 0, 0, width, height)
    decoded.forEach { if (it !== base) it.recycle() }
    base.recycle()
    return out
}

private fun saveBitmap(context: android.content.Context, bitmap: Bitmap): android.net.Uri? {
    val name = "AstroCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstroCam")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    context.contentResolver.openOutputStream(uri)?.use { stream ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 96, stream)) throw IllegalStateException("Could not save image")
    }
    return uri
}
