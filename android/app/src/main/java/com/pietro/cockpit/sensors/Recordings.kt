package com.pietro.cockpit.sensors

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File

/**
 * The CSV files, first written in the private folder of the app and then copied to
 * Download/VoloCockpit when the recording ends. If the app dies halfway, the copy is
 * made at the next start.
 */
internal class Recordings(private val context: Context, folder: String) {

    private val dir = File(context.filesDir, folder)
    private val exported = context.getSharedPreferences("registrazioni", Context.MODE_PRIVATE)

    fun file(name: String): File = File(dir.apply { mkdirs() }, name)

    fun export(source: File): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val path = if (inDownloads(source.name)) label(source) else copy(source)
        if (path != null) exported.edit().putBoolean(source.name, true).apply()
        return path
    }

    /**
     * Files on disk now, newest first. To be called before a new recording can begin:
     * none of these is still being written.
     */
    fun leftovers(): List<File> = dir.listFiles { f -> f.extension == "csv" }?.sortedByDescending { it.name }.orEmpty()

    /** Copies what was never copied. Returns where the newest file is. */
    fun recover(files: List<File>): String? {
        files.filterNot { exported.contains(it.name) }.forEach { export(it) }
        return files.firstOrNull()?.let { if (exported.contains(it.name)) label(it) else "App/files/${dir.name}/${it.name}" }
    }

    private fun label(source: File) = "Download/VoloCockpit/${source.name}"

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun inDownloads(name: String): Boolean = try {
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name), null,
        )?.use { it.count > 0 } ?: false
    } catch (_: Exception) {
        false
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copy(source: File): String? {
        val resolver = context.contentResolver
        val uri = try {
            resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VoloCockpit")
                },
            )
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
            label(source)
        } catch (_: Exception) {
            // Half a copy would look like a good one
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            null
        }
    }
}
