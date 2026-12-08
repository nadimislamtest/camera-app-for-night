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
                .put("version", 2)
                .put("mode", prefs.getString("mode", "MILKY_WAY"))
                .put("amoled", prefs.getBoolean("amoled", true))
                .put("originals", prefs.getBoolean("originals", false))
                .put("enhance", prefs.getBoolean("enhance", true))
                .put("sessions", prefs.getString("sessions", "[]"))
            zip.putNextEntry(ZipEntry("settings.json"))
            zip.write(settings.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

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
                            .putString("sessions", json.optString("sessions", "[]"))
                            .apply()
                    }
                    entry.name.startsWith("photos/") || entry.name.startsWith("originals/") -> {
                        val name = entry.name.substringAfterLast('/').filter { it.isLetterOrDigit() || it in "._-" }
                        if (name.isNotBlank()) {
                            val original = entry.name.startsWith("originals/")
                            val values = ContentValues().apply {
                                put(MediaStore.Images.Media.DISPLAY_NAME, "Restored_$name")
                                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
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
