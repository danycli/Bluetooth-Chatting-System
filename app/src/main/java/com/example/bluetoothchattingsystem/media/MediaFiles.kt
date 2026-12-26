package com.example.bluetoothchattingsystem.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.media.ExifInterface
import com.example.bluetoothchattingsystem.mesh.MediaInfo
import com.example.bluetoothchattingsystem.mesh.safeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MediaProblem(message: String) : Exception(message)

/** Brings outside files into the app's private storage. Nothing here is visible to other apps. */
class MediaFiles(private val context: Context) {
    val root: File get() = File(context.filesDir, "media")

    fun fileFor(id: String, name: String): File = File(File(root, id.filter { it.isLetterOrDigit() || it == '-' }), name.safeFileName())

    class Photo(val file: File, val width: Int, val height: Int)

    /** Shrinks a photo to something Bluetooth can move in seconds, and drops its location data on the way. */
    suspend fun importPhoto(uri: Uri, id: String): Photo = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw MediaProblem("That picture could not be read.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val rough = open(uri).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: throw MediaProblem("That picture could not be read.")
        val turn = runCatching {
            resolver.openInputStream(uri)?.use { rotation(ExifInterface(it)) }
        }.getOrNull() ?: 0
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(rough.width, rough.height))
        val matrix = Matrix().apply { postScale(scale, scale); postRotate(turn.toFloat()) }
        val ready = Bitmap.createBitmap(rough, 0, 0, rough.width, rough.height, matrix, true)
        val file = fileFor(id, "photo.jpg").apply { parentFile?.mkdirs() }
        try {
            file.outputStream().use { ready.compress(Bitmap.CompressFormat.JPEG, 78, it) }
        } catch (e: Exception) {
            file.parentFile?.deleteRecursively()
            throw e
        }
        Photo(file, ready.width, ready.height)
    }

    class Imported(val file: File, val name: String, val mime: String)

    suspend fun importFile(uri: Uri, id: String): Imported = withContext(Dispatchers.IO) {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { uri.scheme == "file" } ?: "file"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) name = it.getString(0)
        }
        name = name.safeFileName()
        val mime = context.contentResolver.getType(uri) ?: mimeOf(name)
        val file = fileFor(id, name).apply { parentFile?.mkdirs() }
        var total = 0L
        try {
            open(uri).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MediaInfo.MAX_SIZE) throw MediaProblem("Files can be up to 100 MB.")
                        output.write(buffer, 0, n)
                    }
                }
            }
            if (total == 0L) throw MediaProblem("That file is empty.")
        } catch (e: Exception) {
            file.parentFile?.deleteRecursively()
            throw e
        }
        Imported(file, name, mime)
    }

    suspend fun export(path: String, target: Uri) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(target) ?: throw IOException("The chosen place cannot be written to.")
        out.use { File(path).inputStream().use { input -> input.copyTo(it) } }
        Unit
    }

    fun delete(path: String) {
        val file = File(path)
        file.delete()
        File("$path.part").delete()
        file.parentFile?.takeIf { it.parentFile == root }?.deleteRecursively()
    }

    fun deleteAll() {
        root.deleteRecursively()
    }

    private fun open(uri: Uri) = context.contentResolver.openInputStream(uri) ?: throw MediaProblem("That file could not be opened.")

    private fun rotation(exif: ExifInterface): Int =
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }

    companion object {
        const val MAX_SIDE = 1280
        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
    }
}
