package com.anas.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where a shot ends up: both files go to Pictures/AnasCamera, the untouched original and
 * the enhanced copy side by side, so nothing he takes is ever lost or overwritten.
 */
object Store {

    private const val RELATIVE = "Pictures/AnasCamera"

    class Saved(val uri: Uri, val name: String)

    fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** The camera's own JPEG, byte for byte. */
    fun saveOriginal(ctx: Context, jpeg: ByteArray, stamp: String): Saved =
        write(ctx, jpeg, "ANA_" + stamp + "_original.jpg")

    /** The processed photo at quality 95, with the original's capture tags carried over. */
    fun saveEnhanced(ctx: Context, bmp: Bitmap, stamp: String, originalJpeg: ByteArray?): Saved {
        val buf = ByteArrayOutputStream(1 shl 21)
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, buf)
        val bytes = buf.toByteArray()
        val saved = write(ctx, bytes, "ANA_" + stamp + "_enhanced.jpg")
        if (originalJpeg != null) carryTags(ctx, saved.uri, originalJpeg)
        return saved
    }

    private fun write(ctx: Context, bytes: ByteArray, name: String): Saved {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("no media store entry")
        resolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException("no output stream")
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
        return Saved(uri, name)
    }

    private fun carryTags(ctx: Context, target: Uri, original: ByteArray) {
        try {
            val src = ExifInterface(original.inputStream())
            val pfd = ctx.contentResolver.openFileDescriptor(target, "rw") ?: return
            pfd.use {
                val dst = ExifInterface(it.fileDescriptor)
                copy(src, dst, ExifInterface.TAG_DATETIME_ORIGINAL)
                copy(src, dst, ExifInterface.TAG_MAKE)
                copy(src, dst, ExifInterface.TAG_MODEL)
                dst.setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL.toString()
                )
                dst.saveAttributes()
            }
        } catch (e: Throwable) {
            // the photo is already saved; losing a tag is not worth failing the shot
        }
    }

    private fun copy(src: ExifInterface, dst: ExifInterface, tag: String) {
        val v = src.getAttribute(tag) ?: return
        dst.setAttribute(tag, v)
    }
}
