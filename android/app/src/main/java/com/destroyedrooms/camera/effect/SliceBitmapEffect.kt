package com.destroyedrooms.camera.effect

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.floor

/**
 * Full-resolution CPU implementation of the effect, used for exporting stills.
 *
 * The web version issued one drawImage/copy call per tile (and more for wrapped tiles).
 * Because the remap is separable, here it is two lookup tables and one gather per pixel,
 * split across all CPU cores.
 */
object SliceBitmapEffect {

    suspend fun render(source: Bitmap, params: SliceParams): Bitmap = withContext(Dispatchers.Default) {
        val width = source.width
        val height = source.height
        val slice = params.resolve(width.toFloat() / height)
        val scale = width / slice.logicalWidth
        val mapX = axisMap(width, slice.logicalWidth, scale, slice.tile, slice.step, slice.startX)
        val mapY = axisMap(height, slice.logicalHeight, scale, slice.tile, slice.step, slice.startY)

        val src = IntArray(width * height)
        source.getPixels(src, 0, width, 0, 0, width, height)
        val out = IntArray(width * height)

        val workers = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val rowsPerWorker = (height + workers - 1) / workers
        coroutineScope {
            (0 until workers).map { worker ->
                async {
                    val firstRow = worker * rowsPerWorker
                    val lastRow = minOf(height, firstRow + rowsPerWorker)
                    for (y in firstRow until lastRow) {
                        val srcRow = mapY[y] * width
                        var dst = y * width
                        for (x in 0 until width) {
                            out[dst++] = src[srcRow + mapX[x]]
                        }
                    }
                }
            }.awaitAll()
        }

        Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Same formula as the fragment shader, sampled at pixel centres. */
    internal fun axisMap(size: Int, logicalSize: Float, scale: Float, tile: Float, step: Float, start: Float): IntArray =
        IntArray(size) { i ->
            val p = (i + 0.5f) / scale
            val c = floor(p / tile)
            val s = (start + c * step + (p - c * tile)) % logicalSize
            (s * scale).toInt().coerceIn(0, size - 1)
        }
}
