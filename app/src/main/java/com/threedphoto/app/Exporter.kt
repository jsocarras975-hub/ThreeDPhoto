package com.threedphoto.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** Saves images into the device gallery under Pictures/3DPhoto. */
object Exporter {

    private const val ALBUM = "3DPhoto"

    fun saveBitmap(
        context: Context, bitmap: Bitmap, baseName: String,
        format: Bitmap.CompressFormat, mime: String, ext: String,
    ): Uri? = save(context, "$baseName.$ext", mime) { out ->
        bitmap.compress(format, 100, out)
    }

    fun saveBytes(
        context: Context, bytes: ByteArray, baseName: String,
        mime: String, ext: String,
    ): Uri? = save(context, "$baseName.$ext", mime) { out ->
        out.write(bytes)
    }

    private fun save(
        context: Context, fileName: String, mime: String,
        write: (OutputStream) -> Unit,
    ): Uri? {
        return if (Build.VERSION.SDK_INT >= 29) {
            saveModern(context, fileName, mime, write)
        } else {
            saveLegacy(context, fileName, mime, write)
        }
    }

    private fun saveModern(
        context: Context, fileName: String, mime: String,
        write: (OutputStream) -> Unit,
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/" + ALBUM,
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { write(it) }
                ?: throw IllegalStateException("no output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context, fileName: String, mime: String,
        write: (OutputStream) -> Unit,
    ): Uri? {
        return try {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ALBUM,
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            FileOutputStream(file).use { write(it) }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.DATA, file.absolutePath)
            }
            context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            )
        } catch (e: Exception) {
            null
        }
    }
}
