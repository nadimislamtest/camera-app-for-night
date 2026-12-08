package com.shimul.astrocam

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import org.json.JSONObject
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object AstroBackup {
    fun export(context: Context, target: Uri, prefs: SharedPreferences) {
        val output = context.contentResolver.openOutputStream(target) ?: error("Cannot open backup destination")
        ZipOutputStream(output.buffered()).use { zip ->
            val settings = JSONObject()
                .put("format", "AstroCamBackup")
                 .put("version", 3)
                .put("mode", prefs.getString("mode", "MILKY_WAY"))
                .put("amoled", prefs.getBoolean("amoled", true))
                .put("originals", prefs.getBoolean("originals", false))
                .put("enhance", prefs.getBoolean("enhance", true))
                .put("editor_denoise", prefs.getFloat("editor_denoise", 0.25f))
                .put("editor_sharpen", prefs.getFloat("editor_sharpen", 0.20f))
                .put("editor_contrast", prefs.getFloat("editor_contrast", 1.05f))
                .put("editor_saturation", prefs.getFloat("editor_saturation", 1.08f))
                .put("editor_black", prefs.getFloat("editor_black", 0f))
                .put("editor_white", prefs.getFloat("editor_white", 255f))
                .put("editor_radial", prefs.getFloat("editor_radial", 0f))
                .put("editor_sky", prefs.getFloat("editor_sky", 0f))
                .put("curve_shadows", prefs.getFloat("curve_shadows", 64f))
                .put("curve_darks", prefs.getFloat("curve_darks", 128f))
                .put("curve_lights", prefs.getFloat("curve_lights", 192f))
                .put("curve_highlights", prefs.getFloat("curve_highlights", 240f))
                .put("sessions", prefs.getString("sessions", "[]"))
                .put("raw_capture", prefs.getBoolean("raw_capture", false))
                .put("manual_sensor", prefs.getBoolean("manual_sensor", false))
                .put("manual_iso", prefs.getInt("manual_iso", 800))
                .put("manual_exposure_ns", prefs.getLong("manual_exposure_ns", 2_000_000_000L))
                .put("manual_focus_diopters", prefs.getFloat("manual_focus_diopters", 0f).toDouble())
                .put("white_balance", prefs.getString("white_balance", "AUTO"))
                .put("dark_iso", prefs.getInt("dark_iso", -1))
                .put("dark_exposure_ns", prefs.getLong("dark_exposure_ns", -1L))
                .put("dark_is_raw", prefs.getBoolean("dark_is_raw", false))
            zip.putNextEntry(ZipEntry("settings.json"))
            zip.write(settings.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            val darkFrame = java.io.File(context.filesDir, "astro_dark_frame.jpg")
            if (darkFrame.exists()) {
                zip.putNextEntry(ZipEntry("calibration/dark_frame.jpg"))
                darkFrame.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            val darkDng = java.io.File(context.filesDir, "astro_dark_frame.dng")
            if (darkDng.exists()) {
                zip.putNextEntry(ZipEntry("calibration/dark_frame.dng"))
                darkDng.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val projection = if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.RELATIVE_PATH) else arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            val selection: String
            val args: Array<String>
            if (Build.VERSION.SDK_INT >= 29) {
                selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
                args = arrayOf("Pictures/AstroCam%")
            } else {
                selection = "${MediaStore.Images.Media.DATA} LIKE ?"
                args = arrayOf("%/Pictures/AstroCam/%")
            }
            context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val pathColumn = if (Build.VERSION.SDK_INT >= 29) cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH) else -1
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn)?.substringAfterLast('/') ?: "photo_$id.jpg"
                    val relative = if (pathColumn >= 0) cursor.getString(pathColumn).orEmpty() else ""
                    val folder = if (relative.contains("Originals")) "originals" else "photos"
                    val photoUri = Uri.withAppendedPath(collection, id.toString())
                    context.contentResolver.openInputStream(photoUri)?.use { input ->
                        zip.putNextEntry(ZipEntry("$folder/$name"))
                        input.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            }
        }
    }

    fun restore(context: Context, source: Uri, prefs: SharedPreferences): Int {
        var restoredPhotos = 0
        val input = context.contentResolver.openInputStream(source) ?: error("Cannot open backup file")
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) { zip.closeEntry(); continue }
                when {
                    entry.name == "settings.json" -> {
                        val text = zip.readBytes().toString(Charsets.UTF_8)
                        val json = JSONObject(text)
                        require(json.optString("format") == "AstroCamBackup") { "This is not an AstroCam backup" }
                        prefs.edit()
                            .putString("mode", json.optString("mode", "MILKY_WAY"))
                            .putBoolean("amoled", json.optBoolean("amoled", true))
                            .putBoolean("originals", json.optBoolean("originals", false))
                            .putBoolean("enhance", json.optBoolean("enhance", true))
                            .putFloat("editor_denoise", json.optDouble("editor_denoise", 0.25).toFloat())
                            .putFloat("editor_sharpen", json.optDouble("editor_sharpen", 0.20).toFloat())
                            .putFloat("editor_contrast", json.optDouble("editor_contrast", 1.05).toFloat())
                            .putFloat("editor_saturation", json.optDouble("editor_saturation", 1.08).toFloat())
                            .putFloat("editor_black", json.optDouble("editor_black", 0.0).toFloat())
                            .putFloat("editor_white", json.optDouble("editor_white", 255.0).toFloat())
                            .putFloat("editor_radial", json.optDouble("editor_radial", 0.0).toFloat())
                            .putFloat("editor_sky", json.optDouble("editor_sky", 0.0).toFloat())
                            .putFloat("curve_shadows", json.optDouble("curve_shadows", 64.0).toFloat())
                            .putFloat("curve_darks", json.optDouble("curve_darks", 128.0).toFloat())
                            .putFloat("curve_lights", json.optDouble("curve_lights", 192.0).toFloat())
                            .putFloat("curve_highlights", json.optDouble("curve_highlights", 240.0).toFloat())
                            .putString("sessions", json.optString("sessions", "[]"))
                            .putBoolean("raw_capture", json.optBoolean("raw_capture", false))
                            .putBoolean("manual_sensor", json.optBoolean("manual_sensor", false))
                            .putInt("manual_iso", json.optInt("manual_iso", 800))
                            .putLong("manual_exposure_ns", json.optLong("manual_exposure_ns", 2_000_000_000L))
                            .putFloat("manual_focus_diopters", json.optDouble("manual_focus_diopters", 0.0).toFloat())
                            .putString("white_balance", json.optString("white_balance", "AUTO"))
                            .putInt("dark_iso", json.optInt("dark_iso", -1))
                            .putLong("dark_exposure_ns", json.optLong("dark_exposure_ns", -1L))
                            .putBoolean("dark_is_raw", json.optBoolean("dark_is_raw", false))
                            .apply()
                    }
                    entry.name == "calibration/dark_frame.jpg" -> {
                        java.io.File(context.filesDir, "astro_dark_frame.jpg").outputStream().use { zip.copyTo(it) }
                    }
                    entry.name == "calibration/dark_frame.dng" -> {
                        java.io.File(context.filesDir, "astro_dark_frame.dng").outputStream().use { zip.copyTo(it) }
                    }
                    entry.name.startsWith("photos/") || entry.name.startsWith("originals/") -> {
                        val name = entry.name.substringAfterLast('/').filter { it.isLetterOrDigit() || it in "._-" }
                        if (name.isNotBlank()) {
                            val original = entry.name.startsWith("originals/")
                            val values = ContentValues().apply {
                                put(MediaStore.Images.Media.DISPLAY_NAME, "Restored_$name")
                                put(MediaStore.Images.Media.MIME_TYPE, if (name.endsWith(".dng", true)) "image/x-adobe-dng" else "image/jpeg")
                                if (Build.VERSION.SDK_INT >= 29) {
                                    put(MediaStore.Images.Media.RELATIVE_PATH, if (original) "Pictures/AstroCam/Originals" else "Pictures/AstroCam")
                                    put(MediaStore.Images.Media.IS_PENDING, 1)
                                }
                            }
                            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            if (uri != null) {
                                context.contentResolver.openOutputStream(uri)?.use { zip.copyTo(it) }
                                if (Build.VERSION.SDK_INT >= 29) {
                                    val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                                    context.contentResolver.update(uri, done, null, null)
                                }
                                restoredPhotos++
                            }
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        return restoredPhotos
    }
}
