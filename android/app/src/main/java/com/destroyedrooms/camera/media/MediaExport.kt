package com.destroyedrooms.camera.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Gallery import, MediaStore export and share sheets. No storage permission needed (API 29+). */
object MediaExport {
    private const val ALBUM = "DestroyedRooms"

    fun timestamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    fun newVideoFile(context: Context): File =
        File(context.cacheDir, "videos").apply { mkdirs() }.resolve("destroyed-rooms-${timestamp()}.mp4")

    /** Decodes an image, honouring EXIF orientation, downsampled so its long edge is at most [maxEdge]. */
    suspend fun decodeImage(context: Context, uri: Uri, maxEdge: Int): Bitmap = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // needed for GL upload and getPixels
            val longEdge = maxOf(info.size.width, info.size.height)
            if (longEdge > maxEdge) {
                val scale = maxEdge.toFloat() / longEdge
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
    }

    suspend fun saveImage(context: Context, bitmap: Bitmap): Uri = withContext(Dispatchers.IO) {
        insert(
            context,
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            "destroyed-rooms-${timestamp()}.jpg",
            "image/jpeg",
            "${Environment.DIRECTORY_PICTURES}/$ALBUM",
        ) { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    suspend fun saveVideo(context: Context, file: File): Uri = withContext(Dispatchers.IO) {
        insert(
            context,
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            file.name,
            "video/mp4",
            "${Environment.DIRECTORY_MOVIES}/$ALBUM",
        ) { out -> file.inputStream().use { it.copyTo(out) } }
    }

    suspend fun shareImage(context: Context, bitmap: Bitmap) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            dir.resolve("destroyed-rooms-${timestamp()}.jpg").also { file ->
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            }
        }
        share(context, file, "image/jpeg")
    }

    fun shareVideo(context: Context, file: File) = share(context, file, "video/mp4")

    private fun share(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun insert(
        context: Context,
        collection: Uri,
        name: String,
        mime: String,
        relativePath: String,
        write: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("Could not create $name")
        try {
            resolver.openOutputStream(uri)!!.use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
