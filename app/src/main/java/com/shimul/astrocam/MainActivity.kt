package com.shimul.astrocam

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.util.Size
import android.view.MotionEvent
import java.util.concurrent.TimeUnit
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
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
import org.json.JSONArray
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

private data class CaptureSession(val mode: String, val timestamp: Long, val frames: Int, val alignedFrames: Int, val photoName: String)
private data class ManualCameraRanges(val supported: Boolean, val minIso: Int, val maxIso: Int, val minExposureNs: Long, val maxExposureNs: Long, val maxFocusDiopters: Float)
private fun sessionsToJson(items: List<CaptureSession>): String {
    val array = JSONArray()
    items.forEach { item -> array.put(JSONObject().put("mode", item.mode).put("timestamp", item.timestamp).put("frames", item.frames).put("alignedFrames", item.alignedFrames).put("photoName", item.photoName)) }
    return array.toString()
}
private fun sessionsFromJson(raw: String?): List<CaptureSession> = runCatching {
    val array = JSONArray(raw ?: "[]")
    (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        CaptureSession(item.optString("mode"), item.optLong("timestamp"), item.optInt("frames"), item.optInt("alignedFrames"), item.optString("photoName"))
    }.sortedByDescending { it.timestamp }.take(200)
}.getOrDefault(emptyList())

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(5, 7, 18)
        window.navigationBarColor = android.graphics.Color.rgb(5, 7, 18)
        setContent { AstroCamApp() }
    }
}

@OptIn(ExperimentalCamera2Interop::class)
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
    var sessions by remember { mutableStateOf(sessionsFromJson(prefs.getString("sessions", "[]"))) }
    var darkTheme by remember { mutableStateOf(prefs.getBoolean("amoled", true)) }
    var saveOriginals by remember { mutableStateOf(prefs.getBoolean("originals", false)) }
    var autoEnhance by remember { mutableStateOf(prefs.getBoolean("enhance", true)) }
    var lastHistogram by remember { mutableStateOf<AstroAdvancedProcessor.Histogram?>(null) }
    var editorSettings by remember { mutableStateOf(EditorSettings(
        denoise = prefs.getFloat("editor_denoise", 0.25f),
        sharpening = prefs.getFloat("editor_sharpen", 0.20f),
        contrast = prefs.getFloat("editor_contrast", 1.05f),
        saturation = prefs.getFloat("editor_saturation", 1.08f),
        blackPoint = prefs.getFloat("editor_black", 0f),
        whitePoint = prefs.getFloat("editor_white", 255f),
        radialDistortion = prefs.getFloat("editor_radial", 0f),
        skyProtection = prefs.getFloat("editor_sky", 0f),
        curveShadows = prefs.getFloat("curve_shadows", 64f),
        curveDarks = prefs.getFloat("curve_darks", 128f),
        curveLights = prefs.getFloat("curve_lights", 192f),
        curveHighlights = prefs.getFloat("curve_highlights", 240f)
    )) }
    var deviceInfo by remember { mutableStateOf("Checking camera capabilities…") }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var exposureIndex by remember { mutableIntStateOf(0) }
    var torchEnabled by remember { mutableStateOf(false) }
    var captureFrames by remember { mutableIntStateOf(prefs.getInt("capture_frames", 12).coerceIn(3, 30)) }
    var timerSeconds by remember { mutableIntStateOf(prefs.getInt("timer_seconds", 0).coerceIn(0, 10)) }
    var showGrid by remember { mutableStateOf(prefs.getBoolean("show_grid", true)) }
    var frameIntervalMs by remember { mutableIntStateOf(prefs.getInt("frame_interval_ms", 500).coerceIn(250, 2000)) }
    var rawCaptureEnabled by remember { mutableStateOf(prefs.getBoolean("raw_capture", false)) }
    var rawAvailable by remember { mutableStateOf(false) }
    var manualEnabled by remember { mutableStateOf(prefs.getBoolean("manual_sensor", false)) }
    var manualIso by remember { mutableIntStateOf(prefs.getInt("manual_iso", 800)) }
    var manualExposureNs by remember { mutableLongStateOf(prefs.getLong("manual_exposure_ns", 2_000_000_000L)) }
    var manualFocusDiopters by remember { mutableFloatStateOf(prefs.getFloat("manual_focus_diopters", 0f)) }
    var whiteBalance by remember { mutableStateOf(prefs.getString("white_balance", "AUTO") ?: "AUTO") }
    var manualRanges by remember { mutableStateOf<ManualCameraRanges?>(null) }
    fun refreshGallery() {
        scope.launch(Dispatchers.IO) {
            val rows = mutableListOf<Pair<String, Uri>>()
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            val selection = if (Build.VERSION.SDK_INT >= 29) "${MediaStore.Images.Media.RELATIVE_PATH}=?" else "${MediaStore.Images.Media.DATA} LIKE ?"
            val args = if (Build.VERSION.SDK_INT >= 29) arrayOf("Pictures/AstroCam/") else arrayOf("%/Pictures/AstroCam/%")
            context.contentResolver.query(collection, projection, selection, args, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (c.moveToNext()) rows.add(c.getString(nameCol) to Uri.withAppendedPath(collection, c.getLong(idCol).toString()))
            }
            withContext(Dispatchers.Main) { gallery = rows }
        }
    }

    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { AstroBackup.export(context, uri, prefs) } }
                .onSuccess { status = "Full backup exported (settings + sessions + AstroCam photos)" }
                .onFailure { status = "Backup failed: ${it.localizedMessage}" }
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { AstroBackup.restore(context, uri, prefs) } }
                .onSuccess { count ->
                    selectedMode = runCatching { AstroMode.valueOf(prefs.getString("mode", AstroMode.MILKY_WAY.name) ?: AstroMode.MILKY_WAY.name) }.getOrDefault(AstroMode.MILKY_WAY)
                    darkTheme = prefs.getBoolean("amoled", true)
                    saveOriginals = prefs.getBoolean("originals", false)
                    autoEnhance = prefs.getBoolean("enhance", true)
                    editorSettings = EditorSettings(
                        prefs.getFloat("editor_denoise", 0.25f), prefs.getFloat("editor_sharpen", 0.20f),
                        prefs.getFloat("editor_contrast", 1.05f), prefs.getFloat("editor_saturation", 1.08f),
                        prefs.getFloat("editor_black", 0f), prefs.getFloat("editor_white", 255f),
                        prefs.getFloat("editor_radial", 0f), prefs.getFloat("editor_sky", 0f),
                        prefs.getFloat("curve_shadows", 64f), prefs.getFloat("curve_darks", 128f), prefs.getFloat("curve_lights", 192f),
                        prefs.getFloat("curve_highlights", 240f)
                    )
                    rawCaptureEnabled = prefs.getBoolean("raw_capture", false)
                    manualEnabled = prefs.getBoolean("manual_sensor", false)
                    manualIso = prefs.getInt("manual_iso", 800)
                    manualExposureNs = prefs.getLong("manual_exposure_ns", 2_000_000_000L)
                    manualFocusDiopters = prefs.getFloat("manual_focus_diopters", 0f)
                    whiteBalance = prefs.getString("white_balance", "AUTO") ?: "AUTO"
                    sessions = sessionsFromJson(prefs.getString("sessions", "[]"))
                    status = "Restore complete: $count photos restored"
                    refreshGallery()
                }
                .onFailure { status = "Restore failed: ${it.localizedMessage}" }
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
                    showGrid = showGrid, onShowGrid = { showGrid = it; prefs.edit().putBoolean("show_grid", it).apply() },
                    frameIntervalMs = frameIntervalMs, onFrameInterval = { frameIntervalMs = it; prefs.edit().putInt("frame_interval_ms", it).apply() },
                    rawCaptureEnabled = rawCaptureEnabled, rawAvailable = rawAvailable,
                    onRawCapture = { rawCaptureEnabled = it; prefs.edit().putBoolean("raw_capture", it).apply() },
                    manualEnabled = manualEnabled, manualIso = manualIso, manualExposureNs = manualExposureNs,
                    manualRanges = manualRanges,
                    onManualEnabled = { enabled ->
                        manualEnabled = enabled
                        prefs.edit().putBoolean("manual_sensor", enabled).apply()
                        val cam = camera
                        val ranges = manualRanges
                        if (cam != null && enabled && ranges?.supported == true) {
                            val options = CaptureRequestOptions.Builder()
                                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manualIso.coerceIn(ranges.minIso, ranges.maxIso))
                                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manualExposureNs.coerceIn(ranges.minExposureNs, ranges.maxExposureNs))
                                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awbModeFor(whiteBalance))
                                .apply {
                                    if (ranges.maxFocusDiopters > 0f) {
                                        setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                                        setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocusDiopters.coerceIn(0f, ranges.maxFocusDiopters))
                                    }
                                }
                                .build()
                            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options)
                        } else if (cam != null) {
                            Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
                        }
                    },
                    onManualIso = { manualIso = it; prefs.edit().putInt("manual_iso", it).apply() },
                    onManualExposure = { manualExposureNs = it; prefs.edit().putLong("manual_exposure_ns", it).apply() },
                    manualFocusDiopters = manualFocusDiopters,
                    onManualFocus = { manualFocusDiopters = it; prefs.edit().putFloat("manual_focus_diopters", it).apply() },
                    whiteBalance = whiteBalance,
                    onWhiteBalance = { whiteBalance = it; prefs.edit().putString("white_balance", it).apply() },
                    onCaptureDarkFrame = {
                        val cap = imageCapture
                        if (!manualEnabled || cap == null) {
                            status = "Enable and apply Manual ISO/shutter first"
                        } else {
                            busy = true
                            scope.launch {
                                try {
                                    status = "Cover the lens completely, capturing dark frame…"
                                    delay(1200)
                                    if (rawAvailable && rawCaptureEnabled) {
                                        val darkDng = File(context.filesDir, "astro_dark_frame.dng")                                        val tempJpeg = File(context.cacheDir, "astro_dark_preview.jpg")
                                        captureToRawJpegFiles(cap, darkDng, tempJpeg, executor)
                                        tempJpeg.delete()
                                        prefs.edit().putBoolean("dark_is_raw", true).putInt("dark_iso", manualIso).putLong("dark_exposure_ns", manualExposureNs).apply()
                                        status = "RAW dark frame saved for sensor calibration"
                                    } else {
                                        val dark = File(context.filesDir, "astro_dark_frame.jpg")
                                        captureToFile(cap, dark, executor)
                                        prefs.edit().putBoolean("dark_is_raw", false).putInt("dark_iso", manualIso).putLong("dark_exposure_ns", manualExposureNs).apply()
                                        status = "JPEG dark frame saved"
                                    }
                                } catch (e: Exception) {
                                    status = "Dark frame failed: ${e.localizedMessage}"
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    onApplyManual = {
                        val cam = camera
                        val ranges = manualRanges
                        if (cam != null && ranges?.supported == true && manualEnabled) {
                            val iso = manualIso.coerceIn(ranges.minIso, ranges.maxIso)
                            val exposure = manualExposureNs.coerceIn(ranges.minExposureNs, ranges.maxExposureNs)
                            val options = CaptureRequestOptions.Builder()
                                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
                                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
                                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awbModeFor(whiteBalance))
                                .apply {
                                    if (ranges.maxFocusDiopters > 0f) {
                                        setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                                        setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocusDiopters.coerceIn(0f, ranges.maxFocusDiopters))
                                    }
                                }
                                .build()
                            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options)
                            status = "Manual ISO ${iso} • ${formatExposure(exposure)} applied"
                        } else if (cam != null) {
                            Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
                            status = "Automatic exposure restored"
                        }
                    },
                    cameraError = cameraError,
                    zoomRatio = zoomRatio, maxZoom = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f,
                    onZoom = { value -> zoomRatio = value; camera?.cameraControl?.setZoomRatio(value) },
                    exposureIndex = exposureIndex,
                    minExposure = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.lower ?: 0,
                    maxExposure = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.upper ?: 0,
                    onExposure = { value -> exposureIndex = value; camera?.cameraControl?.setExposureCompensationIndex(value) },
                    torchEnabled = torchEnabled,
                    onTorch = { torchEnabled = it; camera?.cameraControl?.enableTorch(it) },
                    captureFrames = captureFrames, onCaptureFrames = { captureFrames = it; prefs.edit().putInt("capture_frames", it).apply() },
                    timerSeconds = timerSeconds, onTimer = { timerSeconds = it; prefs.edit().putInt("timer_seconds", it).apply() },
                    previewReady = { c, cam, supportsRaw ->
                        imageCapture = c; camera = cam; rawAvailable = supportsRaw
                        manualRanges = readManualCameraRanges(context, cam)
                        manualRanges?.let { ranges ->
                            manualIso = manualIso.coerceIn(ranges.minIso, ranges.maxIso)
                            manualExposureNs = manualExposureNs.coerceIn(ranges.minExposureNs, ranges.maxExposureNs)
                            if (manualEnabled && ranges.supported) {
                                val options = CaptureRequestOptions.Builder()
                                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manualIso)
                                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manualExposureNs)
                                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, awbModeFor(whiteBalance))
                                    .apply {
                                        if (ranges.maxFocusDiopters > 0f) {
                                            setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                                            setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocusDiopters.coerceIn(0f, ranges.maxFocusDiopters))
                                        }
                                    }
                                    .build()
                                Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options)
                            }
                        }
                        if (!supportsRaw && rawCaptureEnabled) {
                            rawCaptureEnabled = false
                            prefs.edit().putBoolean("raw_capture", false).apply()
                        }
                        zoomRatio = 1f; exposureIndex = cam.cameraInfo.exposureState.exposureCompensationIndex
                        torchEnabled = false
                    },
                    onCapture = {
                        val capture = imageCapture
                        if (capture == null) { status = "Camera is not ready yet"; return@CameraPage }
                        busy = true; progress = 0f; savedUri = null
                        scope.launch {
                            val files = mutableListOf<File>()
                            val rawFiles = mutableListOf<File>()
                            val start = System.currentTimeMillis()
                            try {
                                val frameCount = if (rawCaptureEnabled && rawAvailable) captureFrames.coerceIn(3, 4) else captureFrames.coerceIn(3, 30)
                                if (timerSeconds > 0) {
                                    for (seconds in timerSeconds downTo 1) {
                                        status = "Self timer: $seconds"
                                        delay(1000)
                                    }
                                }
                                status = "Preparing capture"
                                val expState = camera?.cameraInfo?.exposureState
                                val expRange = expState?.exposureCompensationRange
                                val desiredComp = exposureIndex.coerceIn(expRange?.lower ?: 0, expRange?.upper ?: 0)
                                if (expRange != null) camera?.cameraControl?.setExposureCompensationIndex(desiredComp)
                                repeat(frameCount) { index ->
                                    val stamp = System.currentTimeMillis()
                                    val file = File(context.cacheDir, "astro_${stamp}_${index}.jpg")
                                    if (rawCaptureEnabled && rawAvailable) {
                                        val rawFile = File(context.cacheDir, "astro_${stamp}_${index}.dng")
                                        captureToRawJpegFiles(capture, rawFile, file, executor)
                                        withContext(Dispatchers.IO) { copyRawDng(context, rawFile, "AstroCam_RAW_${stamp}.dng") }
                                        rawFiles.add(rawFile)
                                    } else {
                                        captureToFile(capture, file, executor)
                                    }
                                    files.add(file)
                                    progress = (index + 1).toFloat() / (frameCount + 1)
                                    val elapsed = ((System.currentTimeMillis() - start) / 1000).toInt()
                                    val avg = (elapsed.toFloat() / (index + 1)).toInt().coerceAtLeast(2)
                                    val eta = avg * (frameCount - index - 1) + 8
                                    remaining = String.format(Locale.US, "%02d:%02d", eta / 60, eta % 60)
                                    status = if (rawCaptureEnabled && rawAvailable) "Capturing RAW + JPEG frame ${index + 1} of $frameCount" else "Capturing frame ${index + 1} of $frameCount"
                                    if (index < frameCount - 1) delay(frameIntervalMs.toLong())
                                }
                                status = if (selectedMode == AstroMode.STAR_TRAILS) "Compositing star trails" else "Aligning stars and robust stacking"
                                val darkFile = File(context.filesDir, "astro_dark_frame.jpg")
                                val usableDark = darkFile.takeIf {
                                    manualEnabled && it.exists() &&
                                        prefs.getInt("dark_iso", -1) == manualIso &&
                                        prefs.getLong("dark_exposure_ns", -1L) == manualExposureNs
                                }
                                val rawDark = File(context.filesDir, "astro_dark_frame.dng").takeIf {
                                    rawCaptureEnabled && rawAvailable && prefs.getBoolean("dark_is_raw", false) &&
                                        prefs.getInt("dark_iso", -1) == manualIso &&
                                        prefs.getLong("dark_exposure_ns", -1L) == manualExposureNs
                                }
                                val stackedBitmap = if (rawCaptureEnabled && rawAvailable && rawFiles.size >= 2) {
                                    status = "Developing and stacking Bayer sensor data from DNG frames"
                                    withContext(Dispatchers.IO) { DngSensorStacker.stack(rawFiles, rawDark) }
                                } else {
                                    withContext(Dispatchers.IO) { AstroProcessor.process(files, selectedMode.name, autoEnhance, usableDark).bitmap }
                                }
                                progress = 0.90f
                                status = "Applying denoise, hot-pixel cleanup, levels and detail tuning"
                                val bitmap = withContext(Dispatchers.Default) { AstroImageEditor.apply(stackedBitmap, editorSettings) }
                                stackedBitmap.recycle()
                                progress = 0.94f
                                lastHistogram = withContext(Dispatchers.Default) { AstroAdvancedProcessor.histogram(bitmap) }
                                val uri = withContext(Dispatchers.IO) { saveBitmap(context, bitmap) }
                                savedUri = uri
                                bitmap.recycle()
                                val photoName = queryDisplayName(context, uri) ?: "AstroCam_${System.currentTimeMillis()}.jpg"
                                val session = CaptureSession(selectedMode.name, System.currentTimeMillis(), frameCount, frameCount, photoName)
                                sessions = (listOf(session) + sessions).take(200)
                                prefs.edit().putString("sessions", sessionsToJson(sessions)).apply()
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
                                rawFiles.forEach { it.delete() }
                                camera?.cameraControl?.setExposureCompensationIndex(exposureIndex)
                                camera?.cameraControl?.enableTorch(torchEnabled)
                                busy = false
                            }
                        }
                    }
                )
                AppPage.GALLERY -> GalleryPage(padding, gallery, sessions, onRefresh = { refreshGallery() }, onOpen = { uri ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                }, onShare = { uri ->
                    runCatching {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "image/jpeg"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share AstroCam photo"))
                    }
                }, onDelete = { uri ->
                    scope.launch(Dispatchers.IO) {
                        val deleted = runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                        withContext(Dispatchers.Main) {
                            status = if (deleted) "Photo deleted" else "Could not delete photo"
                            refreshGallery()
                        }
                    }
                })
                AppPage.SETTINGS -> SettingsPage(
                    padding, darkTheme, { darkTheme = it; prefs.edit().putBoolean("amoled", it).apply() },
                    saveOriginals, { saveOriginals = it; prefs.edit().putBoolean("originals", it).apply() },
                    autoEnhance, { autoEnhance = it; prefs.edit().putBoolean("enhance", it).apply() },
                    deviceInfo, editorSettings = editorSettings, histogram = lastHistogram,
                    onEditorSettings = { value ->
                        editorSettings = value
                        prefs.edit()
                            .putFloat("editor_denoise", value.denoise).putFloat("editor_sharpen", value.sharpening)
                            .putFloat("editor_contrast", value.contrast).putFloat("editor_saturation", value.saturation)
                            .putFloat("editor_black", value.blackPoint).putFloat("editor_white", value.whitePoint)
                            .putFloat("editor_radial", value.radialDistortion).putFloat("editor_sky", value.skyProtection)
                            .putFloat("curve_shadows", value.curveShadows).putFloat("curve_darks", value.curveDarks).putFloat("curve_lights", value.curveLights)
                            .putFloat("curve_highlights", value.curveHighlights).apply()
                    },
                    status = status, onBackup = { backupLauncher.launch("AstroCam_Full_Backup.zip") },
                    onRestore = { restoreLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                    onReset = {
                        selectedMode = AstroMode.MILKY_WAY; darkTheme = true; saveOriginals = false; autoEnhance = true
                        rawCaptureEnabled = false; manualEnabled = false; manualIso = 800; manualExposureNs = 2_000_000_000L
                        manualFocusDiopters = 0f; whiteBalance = "AUTO"; editorSettings = EditorSettings()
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
    showGrid: Boolean, onShowGrid: (Boolean) -> Unit,
    frameIntervalMs: Int, onFrameInterval: (Int) -> Unit,
    rawCaptureEnabled: Boolean, rawAvailable: Boolean, onRawCapture: (Boolean) -> Unit,
    manualEnabled: Boolean, manualIso: Int, manualExposureNs: Long, manualRanges: ManualCameraRanges?,
    manualFocusDiopters: Float, whiteBalance: String,
    onManualEnabled: (Boolean) -> Unit, onManualIso: (Int) -> Unit, onManualExposure: (Long) -> Unit,
    onManualFocus: (Float) -> Unit, onWhiteBalance: (String) -> Unit,
    onApplyManual: () -> Unit, onCaptureDarkFrame: () -> Unit,
    zoomRatio: Float, maxZoom: Float, onZoom: (Float) -> Unit,
    exposureIndex: Int, minExposure: Int, maxExposure: Int, onExposure: (Int) -> Unit,
    torchEnabled: Boolean, onTorch: (Boolean) -> Unit,
    captureFrames: Int, onCaptureFrames: (Int) -> Unit,
    timerSeconds: Int, onTimer: (Int) -> Unit,
    previewReady: (ImageCapture, Camera, Boolean) -> Unit, onCapture: () -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("ASTROCAM", color = Color.White, fontSize = 22.sp)
                Text("AUTOMATIC NIGHT-SKY CAMERA", color = Color(0xFF9AA6C4), fontSize = 9.sp)
            }
            Surface(shape = CircleShape, color = Color(0xFF153B35)) { Text("ON-DEVICE", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Color(0xFF65E4C5), fontSize = 10.sp) }
        }
        Box(Modifier.fillMaxWidth().height(300.dp)) {
            if (hasCamera) {
                key(rawCaptureEnabled) {
                    CameraPreview(Modifier.fillMaxSize(), rawCaptureEnabled, previewReady)
                }
                if (showGrid) Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val line = Color.White.copy(alpha = 0.48f)
                    for (i in 1..2) {
                        val x = w * i / 3f
                        val y = h * i / 3f
                        drawLine(line, Offset(x, 0f), Offset(x, h), strokeWidth = 1.dp.toPx())
                        drawLine(line, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
                    }
                    drawCircle(line, radius = 5.dp.toPx(), center = Offset(w / 2f, h / 2f), style = Stroke(width = 1.dp.toPx()))
                }
            }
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
        Button(onClick = onCapture, enabled = hasCamera && !busy, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(18.dp)) {
            Icon(if (busy) Icons.Default.HourglassTop else Icons.Default.CameraAlt, null)
            Spacer(Modifier.width(8.dp)); Text(if (busy) "PROCESSING…" else "TAKE PHOTO • AUTO STACK")
        }
        if (saved) Text("Saved to Photos / AstroCam", color = Color(0xFF65E4C5), fontSize = 12.sp)
        Surface(Modifier.fillMaxWidth(), color = Color(0xFF11172A), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("CAMERA CONTROLS", color = Color(0xFF9AA6C4), fontSize = 10.sp, modifier = Modifier.weight(1f))
                FilterChip(selected = showGrid, onClick = { onShowGrid(!showGrid) }, label = { Text("Grid") })
                    TextButton(onClick = { onZoom(1f); onExposure(0); onTorch(false) }) { Text("Reset") }
                    TextButton(onClick = { onTorch(!torchEnabled) }) { Icon(if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff, null); Text("Torch") }
                }
                Text("Zoom  ${"%.1f".format(Locale.US, zoomRatio)}×", color = Color.White, fontSize = 12.sp)
                Slider(value = zoomRatio.coerceIn(1f, maxZoom.coerceAtLeast(1f)), onValueChange = onZoom, valueRange = 1f..maxZoom.coerceAtLeast(1.01f), enabled = maxZoom > 1.01f)
                Text("Exposure compensation  $exposureIndex EV steps", color = Color.White, fontSize = 12.sp)
                Slider(value = exposureIndex.toFloat().coerceIn(minExposure.toFloat(), maxExposure.toFloat()), onValueChange = { onExposure(it.toInt()) }, valueRange = minExposure.toFloat()..maxExposure.coerceAtLeast(minExposure + 1).toFloat(), enabled = maxExposure > minExposure && !manualEnabled)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("RAW + JPEG / DNG", color = Color.White, fontSize = 12.sp)
                        Text(if (rawAvailable) "RAW sensor stack: 3–4 full-resolution DNG frames (memory-safe)" else "RAW not reported by active camera", color = Color(0xFF9AA6C4), fontSize = 10.sp)
                    if (rawAvailable && rawCaptureEnabled) Text("Each DNG is preserved as an original; star alignment and stacking use the paired JPEG frames. Native DNG-domain stacking is not claimed.", color = Color(0xFF8792AF), fontSize = 10.sp)                    }
                    Switch(checked = rawCaptureEnabled, onCheckedChange = onRawCapture, enabled = rawAvailable && !busy)
                }
                if (manualRanges?.supported == true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Manual ISO + shutter", color = Color.White, fontSize = 12.sp)
                            Text(if (manualEnabled) "Manual sensor active" else "Automatic exposure", color = Color(0xFF9AA6C4), fontSize = 10.sp)
                        }
                        Switch(checked = manualEnabled, onCheckedChange = onManualEnabled, enabled = !busy)
                    }
                    if (manualEnabled) {
                        Text("ISO  $manualIso  (${manualRanges.minIso}–${manualRanges.maxIso})", color = Color.White, fontSize = 12.sp)
                        Slider(value = manualIso.toFloat(), onValueChange = { onManualIso(it.toInt().coerceIn(manualRanges.minIso, manualRanges.maxIso)) }, valueRange = manualRanges.minIso.toFloat()..manualRanges.maxIso.toFloat())
                        Text("Shutter  ${formatExposure(manualExposureNs)}", color = Color.White, fontSize = 12.sp)
                        Slider(value = exposureToProgress(manualExposureNs, manualRanges.minExposureNs, manualRanges.maxExposureNs), onValueChange = { onManualExposure(progressToExposure(it, manualRanges.minExposureNs, manualRanges.maxExposureNs)) }, valueRange = 0f..100f)
                        if (manualRanges.maxFocusDiopters > 0f) {
                            Text("Manual focus  ${String.format(Locale.US, "%.2f", manualFocusDiopters)} D  (0 = infinity)", color = Color.White, fontSize = 12.sp)
                            Slider(value = manualFocusDiopters.coerceIn(0f, manualRanges.maxFocusDiopters), onValueChange = onManualFocus, valueRange = 0f..manualRanges.maxFocusDiopters)
                        }
                        Text("White balance", color = Color.White, fontSize = 12.sp)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf("AUTO", "DAYLIGHT", "CLOUDY", "INCANDESCENT", "FLUORESCENT").forEach { wb ->
                                FilterChip(selected = whiteBalance == wb, onClick = { onWhiteBalance(wb) }, label = { Text(wb.lowercase().replaceFirstChar { it.uppercase() }, fontSize = 10.sp) })
                            }
                        }
                        OutlinedButton(onClick = onApplyManual, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Apply manual camera settings") }
                        OutlinedButton(onClick = onCaptureDarkFrame, enabled = !busy && !rawCaptureEnabled, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.DarkMode, null); Spacer(Modifier.width(6.dp)); Text("Capture dark frame (cover lens)")
                        }
                        Text("Dark frame subtraction is used only when ISO and shutter exactly match the saved calibration.", color = Color(0xFF8792AF), fontSize = 10.sp)
                    }
                } else {
                    Text("Manual ISO/shutter is not advertised by this active camera.", color = Color(0xFF8792AF), fontSize = 10.sp)
                }
                Text("Frame interval: " + String.format(Locale.US, "%.2f sec", frameIntervalMs / 1000f), color = Color.White, fontSize = 12.sp)
                Slider(value = frameIntervalMs.toFloat(), onValueChange = { onFrameInterval(it.toInt().coerceIn(250, 2000)) }, valueRange = 250f..2000f, steps = 6)
                Text("Frames per stack: $captureFrames", color = Color.White, fontSize = 12.sp)
                Slider(value = captureFrames.toFloat(), onValueChange = { onCaptureFrames(it.toInt().coerceIn(3, 30)) }, valueRange = 3f..30f, steps = 26)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Self timer", color = Color.White, modifier = Modifier.weight(1f), fontSize = 12.sp)
                    listOf(0, 3, 5, 10).forEach { seconds ->
                        FilterChip(selected = timerSeconds == seconds, onClick = { onTimer(seconds) }, label = { Text(if (seconds == 0) "Off" else "${seconds}s") })
                    }
                }
                Text("Zoom and exposure use controls exposed by the active camera. Exposure compensation is not a manual shutter-speed control.", color = Color(0xFF8792AF), fontSize = 10.sp)
            }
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
        Text("Use a tripod and a dark location. Processing quality depends on camera hardware and sky conditions.", color = Color(0xFF8792AF), fontSize = 10.sp, modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable
private fun GalleryPage(padding: PaddingValues, photos: List<Pair<String, Uri>>, sessions: List<CaptureSession>, onRefresh: () -> Unit, onOpen: (Uri) -> Unit, onShare: (Uri) -> Unit, onDelete: (Uri) -> Unit) {
    Column(Modifier.fillMaxSize().padding(padding).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Your Astro Gallery", color = Color.White, fontSize = 22.sp); Text("${photos.size} saved images", color = Color(0xFF9AA6C4), fontSize = 12.sp) }
            IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, null, tint = Color.White) }
        }
        if (photos.isEmpty() && sessions.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.NightsStay, null, tint = Color(0xFF9B8CFF), modifier = Modifier.size(48.dp))
                    Text("No astro photos yet", color = Color.White)
                    Text("Your processed images will appear here.", color = Color(0xFF9AA6C4), fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("PHOTOS", color = Color(0xFF9AA6C4), fontSize = 10.sp) }
                items(photos) { photo -> GalleryPhotoRow(photo, onOpen, onShare, onDelete) }
                if (sessions.isNotEmpty()) {
                    item { Text("CAPTURE HISTORY", color = Color(0xFF9AA6C4), fontSize = 10.sp, modifier = Modifier.padding(top = 8.dp)) }
                    items(sessions) { session ->
                        Surface(color = Color(0xFF11172A), shape = RoundedCornerShape(14.dp)) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AutoAwesome, null, tint = Color(0xFF9B8CFF), modifier = Modifier.size(26.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(session.mode.replace('_', ' '), color = Color.White, fontSize = 13.sp)
                                    Text("${session.frames} frames • ${session.alignedFrames} aligned • ${SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(session.timestamp))}", color = Color(0xFF9AA6C4), fontSize = 10.sp)
                                    Text(session.photoName, color = Color(0xFF8792AF), fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun GalleryPhotoRow(photo: Pair<String, Uri>, onOpen: (Uri) -> Unit, onShare: (Uri) -> Unit, onDelete: (Uri) -> Unit) {
    val context = LocalContext.current
    val thumbnail by produceState<Bitmap?>(initialValue = null, key1 = photo.second) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(photo.second, Size(240, 180), null)
                else context.contentResolver.openInputStream(photo.second)?.use { stream -> BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = 8 }) }
            }.getOrNull()
        }
    }
    Surface(color = Color(0xFF11172A), shape = RoundedCornerShape(14.dp), modifier = Modifier.clickable { onOpen(photo.second) }) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (thumbnail != null) Image(bitmap = thumbnail!!.asImageBitmap(), contentDescription = photo.first, modifier = Modifier.size(76.dp, 58.dp))
            else Icon(Icons.Default.Image, null, tint = Color(0xFF65E4C5), modifier = Modifier.size(54.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(photo.first, color = Color.White, fontSize = 13.sp)
                Text("Tap to open • Pictures/AstroCam", color = Color(0xFF9AA6C4), fontSize = 10.sp)
            }
            IconButton(onClick = { onShare(photo.second) }) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF9AA6C4)) }
            IconButton(onClick = { onDelete(photo.second) }) { Icon(Icons.Default.DeleteOutline, "Delete", tint = Color(0xFFFF8E9B)) }
        }
    }
}

@Composable
private fun SettingsPage(
    padding: PaddingValues, amoled: Boolean, onAmoled: (Boolean) -> Unit,
    originals: Boolean, onOriginals: (Boolean) -> Unit, enhance: Boolean, onEnhance: (Boolean) -> Unit,
    capabilities: String, editorSettings: EditorSettings, histogram: AstroAdvancedProcessor.Histogram?, onEditorSettings: (EditorSettings) -> Unit,
    status: String, onBackup: () -> Unit, onRestore: () -> Unit, onReset: () -> Unit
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
        Divider(color = Color(0xFF293149))
        Text("IMAGE PROCESSING STUDIO", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        Text("LIVE HISTOGRAM • LAST PROCESSED IMAGE", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        if (histogram != null) HistogramPanel(histogram) else Text("Capture a photo to view its histogram here.", color = Color(0xFF8792AF), fontSize = 10.sp)
        Text("These controls are applied to the final stacked JPEG. Original DNG/JPEG frames remain unchanged.", color = Color(0xFF8792AF), fontSize = 10.sp)
        EditorSlider("Noise reduction", editorSettings.denoise, 0f..1f) { onEditorSettings(editorSettings.copy(denoise = it)) }
        EditorSlider("Star/detail sharpening", editorSettings.sharpening, 0f..1f) { onEditorSettings(editorSettings.copy(sharpening = it)) }
        EditorSlider("Contrast", editorSettings.contrast, 0.5f..1.8f) { onEditorSettings(editorSettings.copy(contrast = it)) }
        EditorSlider("Color saturation", editorSettings.saturation, 0f..2f) { onEditorSettings(editorSettings.copy(saturation = it)) }
        EditorSlider("Black point", editorSettings.blackPoint, 0f..64f) { onEditorSettings(editorSettings.copy(blackPoint = it)) }
        EditorSlider("White point", editorSettings.whitePoint, 191f..255f) { onEditorSettings(editorSettings.copy(whitePoint = it)) }
        Divider(color = Color(0xFF293149))
        Text("TONE CURVE • RGB CHANNELS LINKED", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        EditorSlider("Shadow curve point", editorSettings.curveShadows, 0f..100f) { onEditorSettings(editorSettings.copy(curveShadows = it)) }
        EditorSlider("Dark-tone curve point", editorSettings.curveDarks, 40f..170f) { onEditorSettings(editorSettings.copy(curveDarks = it)) }
        EditorSlider("Mid-highlight curve point", editorSettings.curveLights, 120f..255f) { onEditorSettings(editorSettings.copy(curveLights = it)) }
        EditorSlider("Highlight curve point", editorSettings.curveHighlights, 180f..255f) { onEditorSettings(editorSettings.copy(curveHighlights = it)) }
        Text("OPTICAL & SKY TOOLS", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        EditorSlider("Radial lens correction", editorSettings.radialDistortion, -0.25f..0.25f) { onEditorSettings(editorSettings.copy(radialDistortion = it)) }
        EditorSlider("Sky-only noise protection", editorSettings.skyProtection, 0f..1f) { onEditorSettings(editorSettings.copy(skyProtection = it)) }
        Text("Sky mask is a conservative colour/position heuristic, not AI segmentation. Lens correction is generic radial correction; calibrated lens profiles are not yet included.", color = Color(0xFF8792AF), fontSize = 10.sp)
        OutlinedButton(onClick = { onEditorSettings(EditorSettings()) }, modifier = Modifier.fillMaxWidth()) { Text("Reset image controls") }
        Text("BACKUP & RESTORE", color = Color(0xFF9AA6C4), fontSize = 10.sp)
        Text(status, color = Color(0xFF65E4C5), fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBackup, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Upload, null); Spacer(Modifier.width(5.dp)); Text("Export") }
            OutlinedButton(onClick = onRestore, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(5.dp)); Text("Restore") }
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Reset preferences") }
        Text("ZIP backup includes preferences, capture history, processed photos and saved original frames. Restore adds photos to Pictures/AstroCam.", color = Color(0xFF8792AF), fontSize = 10.sp)
    }
}

@Composable
private fun HistogramPanel(data: AstroAdvancedProcessor.Histogram) {
    Surface(color = Color(0xFF080D19), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(112.dp).padding(8.dp)) {
            val maxCount = (data.luminance.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
            val series = listOf(data.red to Color(0xFFFF7070), data.green to Color(0xFF70E6A0), data.blue to Color(0xFF78A9FF), data.luminance to Color.White)
            for ((values, tint) in series) {
                for (i in 0 until 255) {
                    val x1 = size.width * i / 255f
                    val x2 = size.width * (i + 1) / 255f
                    val y1 = size.height - size.height * values[i] / maxCount
                    val y2 = size.height - size.height * values[i + 1] / maxCount
                    drawLine(tint.copy(alpha = if (tint == Color.White) 0.85f else 0.45f), Offset(x1,y1), Offset(x2,y2), strokeWidth = 1.dp.toPx())
                }
            }
        }
    }
}

@Composable
private fun EditorSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("$title  ${String.format(Locale.US, "%.2f", value)}", color = Color.White, fontSize = 12.sp)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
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
private fun CameraPreview(modifier: Modifier = Modifier, rawCaptureEnabled: Boolean, onReady: (ImageCapture, Camera, Boolean) -> Unit) {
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
                    val backInfo = CameraSelector.DEFAULT_BACK_CAMERA.filter(provider.availableCameraInfos).firstOrNull()
                    val supportedFormats = backInfo?.let { ImageCapture.getImageCaptureCapabilities(it).supportedOutputFormats }.orEmpty()
                    val supportsRaw = ImageCapture.OUTPUT_FORMAT_RAW_JPEG in supportedFormats
                    val outputFormat = if (rawCaptureEnabled && supportsRaw) ImageCapture.OUTPUT_FORMAT_RAW_JPEG else ImageCapture.OUTPUT_FORMAT_JPEG
                    val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(100).setOutputFormat(outputFormat).build()
                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    view.setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_UP) {
                            val point = view.meteringPointFactory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(point)
                                .setAutoCancelDuration(5, TimeUnit.SECONDS)
                                .build()
                            cam.cameraControl.startFocusAndMetering(action)
                        }
                        true
                    }
                    onReady(capture, cam, supportsRaw)
                }
            }, ContextCompat.getMainExecutor(ctx))
        }
    })
}

private suspend fun captureToRawJpegFiles(capture: ImageCapture, rawFile: File, jpegFile: File, executor: Executor) =
    suspendCancellableCoroutine<Unit> { cont ->
        val rawOptions = ImageCapture.OutputFileOptions.Builder(rawFile).build()
        val jpegOptions = ImageCapture.OutputFileOptions.Builder(jpegFile).build()
        capture.takePicture(rawOptions, jpegOptions, executor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                if (cont.isActive) cont.resume(Unit)
            }
            override fun onError(exception: ImageCaptureException) {
                if (cont.isActive) cont.resumeWithException(exception)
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
private fun copyRawDng(context: Context, file: File, name: String) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AstroCam")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create DNG file")
    context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        ?: error("Could not open DNG output")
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

@OptIn(ExperimentalCamera2Interop::class)
private fun readManualCameraRanges(context: Context, camera: Camera): ManualCameraRanges? = runCatching {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val id = Camera2CameraInfo.from(camera.cameraInfo).cameraId
    val c = manager.getCameraCharacteristics(id)
    val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
    val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    val exposure = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    ManualCameraRanges(
        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps && iso != null && exposure != null,
        iso?.lower ?: 100, iso?.upper ?: 3200,
        exposure?.lower ?: 1_000_000L, exposure?.upper ?: 30_000_000_000L,
        c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    )
}.getOrNull()

private fun awbModeFor(value: String): Int = when (value) {
    "DAYLIGHT" -> CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT
    "CLOUDY" -> CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
    "INCANDESCENT" -> CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT
    "FLUORESCENT" -> CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
    else -> CaptureRequest.CONTROL_AWB_MODE_AUTO
}

private fun formatExposure(ns: Long): String {
    val seconds = ns / 1_000_000_000.0
    return if (seconds >= 1.0) String.format(Locale.US, "%.2f s", seconds)
    else "1/${(1.0 / seconds).toInt().coerceAtLeast(1)} s"
}
private fun exposureToProgress(value: Long, min: Long, max: Long): Float {
    val lo = kotlin.math.ln(min.coerceAtLeast(1L).toDouble())
    val hi = kotlin.math.ln(max.coerceAtLeast(min + 1).toDouble())
    return (((kotlin.math.ln(value.coerceIn(min, max).toDouble()) - lo) / (hi - lo)) * 100.0).toFloat().coerceIn(0f, 100f)
}
private fun progressToExposure(progress: Float, min: Long, max: Long): Long {
    val lo = kotlin.math.ln(min.coerceAtLeast(1L).toDouble())
    val hi = kotlin.math.ln(max.coerceAtLeast(min + 1).toDouble())
    return kotlin.math.exp(lo + (hi - lo) * (progress / 100f)).toLong().coerceIn(min, max)
}

private fun readCameraCapabilities(context: Context): String {
    return runCatching {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val rear = manager.cameraIdList.mapNotNull { id ->
            runCatching {
                val c = manager.getCameraCharacteristics(id)
                if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) return@runCatching null
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
                val exposure = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                    ?.joinToString { "%.1f mm".format(Locale.US, it) } ?: "not reported"
                val level = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                    else -> "unknown"
                }
                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpeg = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                val raw = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps
                val manual = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
                val focus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.isNotEmpty() == true
                buildString {
                    append("Camera ID: $id")
                    append("\nCamera2 level: $level")
                    append("\nFocal length: $focal")
                    append("\nManual ISO/shutter: ${if (manual) "SUPPORTED" else "not advertised"}")
                    append("\nRAW/DNG: ${if (raw) "SUPPORTED" else "not advertised"}")
                    append("\nExposure range: ${exposure?.let { "${it.lower}–${it.upper} ns" } ?: "not reported"}")
                    append("\nISO range: ${iso?.let { "${it.lower}–${it.upper}" } ?: "not reported"}")
                    append("\nMaximum JPEG: ${jpeg?.let { "${it.width}×${it.height}" } ?: "not reported"}")
                    append("\nMinimum focus distance: ${focus?.let { "%.2f diopters".format(Locale.US, it) } ?: "not reported"}")
                    append("\nOptical stabilization: ${if (ois) "advertised" else "not advertised"}")
                }
            }.getOrNull()
        }
        if (rear.isEmpty()) "No rear camera was reported by Android."
        else "HONOR / ANDROID CAMERA CAPABILITY SCAN\n\n" + rear.joinToString("\n\n──────────────\n\n") +
            "\n\nOnly features explicitly advertised by each camera are marked supported. RAW and manual controls are separate capabilities; a FULL Camera2 level does not automatically mean RAW is available."
    }.getOrElse { "Camera capability information is unavailable: ${it.localizedMessage}" }
}


private fun queryDisplayName(context: Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) return cursor.getString(0)
    }
    return null
}