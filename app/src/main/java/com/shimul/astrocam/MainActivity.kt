package com.shimul.astrocam

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private enum class AstroMode(val title: String, val frames: Int, val gapMs: Long, val hint: String) {
    MILKY_WAY("Milky Way", 12, 500L, "Dark sky • tripod • wide lens recommended"),
    STAR_FIELD("Star Field", 8, 300L, "Multi-frame low-light detail blend"),
    STAR_TRAILS("Star Trails", 18, 900L, "Composite bright star paths across frames"),
    NIGHTSCAPE("Nightscape", 8, 450L, "Balanced night scene blend"),
    MOON("Moon & Planet", 5, 250L, "Short sequence for bright subjects")
}

private enum class AppPage { CAMERA, GALLERY, SETTINGS }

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
    val scope = rememberCoroutineScope()
    val executor = remember { ContextCompat.getMainExecutor(context) }
    val prefs = remember { context.getSharedPreferences("astrocam_settings", Context.MODE_PRIVATE) }
    var hasCamera by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    var selectedMode by remember { mutableStateOf(AstroMode.valueOf(prefs.getString("mode", AstroMode.MILKY_WAY.name) ?: AstroMode.MILKY_WAY.name)) }
    var page by remember { mutableStateOf(AppPage.CAMERA) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var status by remember { mutableStateOf("Ready for the night sky") }
    var remaining by remember { mutableStateOf("--:--") }
    var savedUri by remember { mutableStateOf<Uri?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var gallery by remember { mutableStateOf(listOf<Pair<String, Uri>>()) }
    var darkTheme by remember { mutableStateOf(prefs.getBoolean("amoled", true)) }
    var saveOriginals by remember { mutableStateOf(prefs.getBoolean("originals", false)) }
    var autoEnhance by remember { mutableStateOf(prefs.getBoolean("enhance", true)) }
    var deviceInfo by remember { mutableStateOf("Checking camera capabilities…") }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val json = JSONObject().put("version", 1)
                        .put("mode", selectedMode.name).put("amoled", darkTheme)
                        .put("saveOriginals", saveOriginals).put("autoEnhance", autoEnhance)
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json.toString(2)) }
                    status = "Settings backup exported"
                }.onFailure { status = "Backup failed: ${it.localizedMessage}" }
            }
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val json = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Empty backup")
                val data = JSONObject(json)
                selectedMode = runCatching { AstroMode.valueOf(data.optString("mode")) }.getOrDefault(AstroMode.MILKY_WAY)
                darkTheme = data.optBoolean("amoled", true)
                saveOriginals = data.optBoolean("saveOriginals", false)
                autoEnhance = data.optBoolean("autoEnhance", true)
                prefs.edit().putString("mode", selectedMode.name).putBoolean("amoled", darkTheme)
                    .putBoolean("originals", saveOriginals).putBoolean("enhance", autoEnhance).apply()
                status = "Settings restored successfully"
            }.onFailure { status = "Restore failed: ${it.localizedMessage}" }
        }
    }

    fun refreshGallery() {
        scope.launch(Dispatchers.IO) {
            val rows = mutableListOf<Pair<String, Uri>>()
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            val selection = "${MediaStore.Images.Media.RELATIVE_PATH}=?"
            val args = arrayOf("Pictures/AstroCam/")
            context.contentResolver.query(collection, projection, if (Build.VERSION.SDK_INT >= 29) selection else null, if (Build.VERSION.SDK_INT >= 29) args else null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (c.moveToNext()) rows.add(c.getString(nameCol) to Uri.withAppendedPath(collection, c.getLong(idCol).toString()))
            }
            withContext(Dispatchers.Main) { gallery = rows }
        }
    }

    LaunchedEffect(Unit) {
        refreshGallery()
        deviceInfo = withContext(Dispatchers.IO) { readCameraCapabilities(context) }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF9B8CFF), secondary = Color(0xFF55D6C2),
        background = Color(0xFF050712), surface = Color(0xFF11172A)
    )) {
        Scaffold(
            containerColor = Color(0xFF050712),
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF0C1222)) {
                    NavigationBarItem(selected = page == AppPage.CAMERA, onClick = { page = AppPage.CAMERA }, icon = { Icon(Icons.Default.CameraAlt, null) }, label = { Text("Camera") })
                    NavigationBarItem(selected = page == AppPage.GALLERY, onClick = { page = AppPage.GALLERY; refreshGallery() }, icon = { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("Gallery") })
                    NavigationBarItem(selected = page == AppPage.SETTINGS, onClick = { page = AppPage.SETTINGS }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
                }
            }
        ) { padding ->
            when (page) {
                AppPage.CAMERA -> CameraPage(
                    padding = padding,
                    hasCamera = hasCamera,
                    permissionLauncher = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    selectedMode = selectedMode,
                    onMode = { selectedMode = it; prefs.edit().putString("mode", it.name).apply() },
                    busy = busy,
                    progress = progress,
                    status = status,
                    remaining = remaining,
                    saved = savedUri != null,
                    cameraError = cameraError,
                    previewReady = { c, cam -> imageCapture = c; camera = cam },
                    onCapture = {
                        val capture = imageCapture
                        if (capture == null) { status = "Camera is not ready yet"; return@CameraPage }
                        busy = true; progress = 0f; savedUri = null
                        scope.launch {
                            val files = mutableListOf<File>()
                            val start = System.currentTimeMillis()
                            try {
                                val frameCount = selectedMode.frames
                                status = "Preparing capture"
                                val expState = camera?.cameraInfo?.exposureState
                                val expRange = expState?.exposureCompensationRange
                                val desiredComp = when (selectedMode) {
                                    AstroMode.MOON -> -2
                                    AstroMode.MILKY_WAY, AstroMode.STAR_FIELD, AstroMode.NIGHTSCAPE -> 1
                                    AstroMode.STAR_TRAILS -> 0
                                }
                                if (expRange != null && desiredComp in expRange) {
                                    camera?.cameraControl?.setExposureCompensationIndex(desiredComp)
                                }
                                repeat(frameCount) { index ->
                                    val file = File(context.cacheDir, "astro_${System.currentTimeMillis()}_${index}.jpg")
                                    captureToFile(capture, file, executor)
                                    files.add(file)
                                    progress = (index + 1).toFloat() / (frameCount + 1)
                                    val elapsed = ((System.currentTimeMillis() - start) / 1000).toInt()
                                    val avg = (elapsed.toFloat() / (index + 1)).toInt().coerceAtLeast(2)
                                    val eta = avg * (frameCount - index - 1) + 8
                                    remaining = String.format(Locale.US, "%02d:%02d", eta / 60, eta % 60)
                                    status = "Capturing frame ${index + 1} of $frameCount"
                                    if (index < frameCount - 1) delay(selectedMode.gapMs)
                                }
                                status = if (selectedMode == AstroMode.STAR_TRAILS) "Compositing bright pixels" else "Blending and enhancing frames"
                                val bitmap = withContext(Dispatchers.IO) { composeFrames(files, selectedMode, autoEnhance) }
                                progress = 0.94f
                                val uri = withContext(Dispatchers.IO) { saveBitmap(context, bitmap) }
                                savedUri = uri
                                bitmap.recycle()
                                if (saveOriginals) {
                                    withContext(Dispatchers.IO) {
                                        files.forEachIndexed { i, f -> copyOriginal(context, f, "AstroCam_Original_${System.currentTimeMillis()}_$i.jpg") }
                                    }
                                }
                                progress = 1f; remaining = "00:00"; status = "Photo saved to Pictures/AstroCam"
                                refreshGallery()
                            } catch (e: Exception) {
                                status = "Capture failed: ${e.localizedMessage ?: "camera error"}"; remaining = "--:--"
                            } finally {
                                files.forEach { it.delete() }
                                camera?.cameraControl?.setExposureCompensationIndex(0)
                                busy = false
                            }
                        }
                    }
                )
                AppPage.GALLERY -> GalleryPage(padding, gallery, onRefresh = { refreshGallery() })
                AppPage.SETTINGS -> SettingsPage(
                    padding, darkTheme, { darkTheme = it; prefs.edit().putBoolean("amoled", it).apply() },
                    saveOriginals, { saveOriginals = it; prefs.edit().putBoolean("originals", it).apply() },
                    autoEnhance, { autoEnhance = it; prefs.edit().putBoolean("enhance", it).apply() },
                    deviceInfo, onBackup = { backupLauncher.launch("AstroCam_Settings_Backup.json") },
                    onRestore = { restoreLauncher.launch(arrayOf("application/json")) },
                    onReset = {
                        selectedMode = AstroMode.MILKY_WAY; darkTheme = true; saveOriginals = false; autoEnhance = true
                        prefs.edit().clear().apply(); status = "Preferences reset"
                    }
                )
            }
        }
    }
}

@Composable
private fun CameraPage(
    padding: PaddingValues, hasCamera: Boolean, permissionLauncher: () -> Unit,
    selectedMode: AstroMode, onMode: (AstroMode) -> Unit, busy: Boolean, progress: Float,
    status: String, remaining: String, saved: Boolean, cameraError: String?,
    previewReady: (ImageCapture, Camera) -> Unit, onCapture: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ASTROCAM", color = Color.White, fontSize = 22.sp)
                Text("AUTOMATIC NIGHT-SKY CAMERA", color = Color(0xFF9AA6C4), fontSize = 9.sp)
            }
            Surface(shape = CircleShape, color = Color(0xFF153B35)) { Text("ON-DEVICE", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Color(0xFF65E4C5), fontSize = 10.sp) }
        }
        Box(Modifier.fillMaxWidth().weight(1f).defaultMinSize(minHeight = 220.dp)) {
            if (hasCamera) CameraPreview(Modifier.fillMaxSize(), previewReady)
            else Box(Modifier.fillMaxSize().background(Color(0xFF10182A), RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CameraAlt, null, tint = Color(0xFF9B8CFF), modifier = Modifier.size(42.dp))
                    Text("Camera permission required", color = Color.White)
                    Button(onClick = permissionLauncher) { Text("Allow camera") }
                }
            }
            Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                Text(selectedMode.title, color = Color.White, fontSize = 24.sp)
                Text(selectedMode.hint, color = Color(0xFFD0D5E5), fontSize = 11.sp)
            }
            if (cameraError != null) Text(cameraError, Modifier.align(Alignment.TopCenter).padding(12.dp), color = Color(0xFFFF9C9C))
        }
        Text("CAPTURE MODE", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            AstroMode.entries.forEach { mode ->
                FilterChip(selected = selectedMode == mode, onClick = { if (!busy) onMode(mode) }, label = { Text(mode.title, fontSize = 11.sp) })
            }
        }
        Surface(Modifier.fillMaxWidth(), color = Color(0xFF11172A), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (busy) status else "Automatic capture & photo blend", color = Color.White)
                        Text(if (busy) "Keep your phone steady" else "Capture • Multi-frame blend • Enhance • Save", color = Color(0xFF9AA6C4), fontSize = 11.sp)
                    }
                    Text(remaining, color = Color(0xFF65E4C5), fontSize = 20.sp)
                }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Color(0xFF65E4C5), trackColor = Color(0xFF293149))
            }
        }
        Button(onClick = onCapture, enabled = hasCamera && !busy, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) {
            Icon(if (busy) Icons.Default.HourglassTop else Icons.Default.Camera, null)
            Spacer(Modifier.width(8.dp)); Text(if (busy) "PROCESSING…" else "CAPTURE & AUTO ENHANCE")
        }
        if (saved) Text("Saved to Photos / AstroCam", color = Color(0xFF65E4C5), fontSize = 12.sp)
        Text("Use a tripod and a dark location. Processing quality depends on camera hardware and sky conditions.", color = Color(0xFF8792AF), fontSize = 10.sp, modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable
private fun GalleryPage(padding: PaddingValues, photos: List<Pair<String, Uri>>, onRefresh: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(padding).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Your Astro Gallery", color = Color.White, fontSize = 22.sp); Text("${photos.size} saved images", color = Color(0xFF9AA6C4), fontSize = 12.sp) }
            IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, null, tint = Color.White) }
        }
        if (photos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.NightsStay, null, tint = Color(0xFF9B8CFF), modifier = Modifier.size(48.dp))
                    Text("No astro photos yet", color = Color.White)
                    Text("Your processed images will appear here.", color = Color(0xFF9AA6C4), fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(photos) { photo ->
                    Surface(color = Color(0xFF11172A), shape = RoundedCornerShape(14.dp)) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Image, null, tint = Color(0xFF65E4C5), modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) { Text(photo.first, color = Color.White, fontSize = 13.sp); Text("Pictures/AstroCam", color = Color(0xFF9AA6C4), fontSize = 10.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    padding: PaddingValues, amoled: Boolean, onAmoled: (Boolean) -> Unit,
    originals: Boolean, onOriginals: (Boolean) -> Unit, enhance: Boolean, onEnhance: (Boolean) -> Unit,
    capabilities: String, onBackup: () -> Unit, onRestore: () -> Unit, onReset: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(padding).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", color = Color.White, fontSize = 24.sp)
        Text("PERSONALIZATION", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        SettingSwitch("AMOLED dark interface", "Use a deep black interface", amoled, onAmoled)
        SettingSwitch("Automatic enhancement", "Apply a light output tone adjustment", enhance, onEnhance)
        SettingSwitch("Keep original frames", "Save source JPEG frames alongside the final image", originals, onOriginals)
        Divider(color = Color(0xFF293149))
        Text("DEVICE CAMERA CAPABILITIES", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        Surface(color = Color(0xFF11172A), shape = RoundedCornerShape(14.dp)) {
            Text(capabilities, Modifier.padding(14.dp), color = Color(0xFFD0D5E5), fontSize = 12.sp, lineHeight = 18.sp)
        }
        Text("BACKUP & RESTORE", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBackup, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Upload, null); Spacer(Modifier.width(5.dp)); Text("Export") }
            OutlinedButton(onClick = onRestore, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(5.dp)); Text("Restore") }
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Reset preferences") }
        Text("Backup currently contains app preferences, not photo files. Photos remain in your device gallery.", color = Color(0xFF8792AF), fontSize = 10.sp)
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontSize = 14.sp); Text(subtitle, color = Color(0xFF9AA6C4), fontSize = 10.sp) }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun CameraPreview(modifier: Modifier = Modifier, onReady: (ImageCapture, Camera) -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    AndroidView(modifier = modifier, factory = { ctx ->
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            val view = this
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                runCatching {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                    val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(100).build()
                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    onReady(capture, cam)
                }
            }, ContextCompat.getMainExecutor(ctx))
        }
    })
}

private suspend fun captureToFile(capture: ImageCapture, file: File, executor: Executor) =
    suspendCancellableCoroutine<Unit> { cont ->
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, executor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) { if (cont.isActive) cont.resume(Unit) }
            override fun onError(exception: ImageCaptureException) { if (cont.isActive) cont.resumeWithException(exception) }
        })
    }

private fun composeFrames(files: List<File>, mode: AstroMode, enhance: Boolean): Bitmap {
    val decoded = files.mapNotNull { file ->
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 })
    }
    require(decoded.isNotEmpty()) { "No image frames were captured" }
    val width = decoded.first().width
    val height = decoded.first().height
    val valid = decoded.filter { it.width == width && it.height == height }
    val arrays = valid.map { bmp -> IntArray(width * height).also { bmp.getPixels(it, 0, width, 0, 0, width, height) } }
    val outPixels = IntArray(width * height)
    val values = IntArray(arrays.size)
    for (i in outPixels.indices) {
        var rs = 0; var gs = 0; var bs = 0
        var maxR = 0; var maxG = 0; var maxB = 0
        for (a in arrays.indices) {
            val p = arrays[a][i]
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            values[a] = (r + g + b) / 3
            rs += r; gs += g; bs += b
            if (r + g + b > maxR + maxG + maxB) { maxR = r; maxG = g; maxB = b }
        }
        val trail = mode == AstroMode.STAR_TRAILS
        val divisor = arrays.size.coerceAtLeast(1)
        var r = if (trail) maxR else rs / divisor
        var g = if (trail) maxG else gs / divisor
        var b = if (trail) maxB else bs / divisor
        if (enhance && mode != AstroMode.MOON) {
            r = ((r - 5).coerceAtLeast(0) * 1.10f).toInt().coerceIn(0, 255)
            g = ((g - 4).coerceAtLeast(0) * 1.08f).toInt().coerceIn(0, 255)
            b = ((b - 3).coerceAtLeast(0) * 1.07f).toInt().coerceIn(0, 255)
        }
        outPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    result.setPixels(outPixels, 0, width, 0, 0, width, height)
    decoded.forEach { it.recycle() }
    return result
}

private fun saveBitmap(context: Context, bitmap: Bitmap): Uri {
    val name = "AstroCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstroCam")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image file")
    context.contentResolver.openOutputStream(uri)?.use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) error("Could not write image") }
        ?: error("Could not open image output")
    return uri
}

private fun copyOriginal(context: Context, file: File, name: String) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstroCam/Originals")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
    context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
}

private fun readCameraCapabilities(context: Context): String {
    return runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val back = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return "No rear camera was reported by Android."
        val c = manager.getCameraCharacteristics(back)
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val exposure = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString { "%.1f mm".format(it) } ?: "Not reported"
        val raw = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps
        "Rear camera detected\nFocal length: $focal\nManual sensor control: ${CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps}\nRAW/DNG capability: $raw\nExposure range: ${exposure?.lower ?: "?"}–${exposure?.upper ?: "?"} ns\nISO range: ${iso?.lower ?: "?"}–${iso?.upper ?: "?"}\n\nActual controls depend on this camera and Android firmware."
    }.getOrElse { "Camera capability information is unavailable on this device: ${it.localizedMessage}" }
}
