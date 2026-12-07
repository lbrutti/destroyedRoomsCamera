package com.destroyedrooms.camera.effect

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Checks the per-pixel remap against a direct port of the web version's tile-copy loop
 * (live.js renderEffect + drawWrappedTile). At reference resolution (900 px wide, scale 1)
 * with integer offsets both must produce exactly the same image.
 */
class SliceParityTest {

    @Test
    fun matchesWebImplementation() {
        val random = Random(42)
        repeat(300) {
            val width = 900
            val height = random.nextInt(200, 1700)
            val bandWidth = random.nextInt(SliceParams.MIN_BAND, SliceParams.MAX_BAND + 1)
            val overlap = random.nextInt(0, SliceParams.MAX_OVERLAP + 1)
            val columnStart = random.nextInt(0, width)
            val rowStart = random.nextInt(0, height)
            val params = SliceParams(bandWidth, overlap, columnStart / width.toFloat(), rowStart / (width.toFloat() * height / width))
            val slice = params.resolve(width.toFloat() / height)

            val mapX = SliceBitmapEffect.axisMap(width, slice.logicalWidth, 1f, slice.tile, slice.step, slice.startX)
            val mapY = SliceBitmapEffect.axisMap(height, slice.logicalHeight, 1f, slice.tile, slice.step, slice.startY)
            val native = IntArray(width * height) { i -> mapY[i / width] * width + mapX[i % width] }

            val web = webRender(width, height, bandWidth, overlap, columnStart, rowStart)
            assertArrayEquals("w=$width h=$height band=$bandWidth overlap=$overlap", web, native)
        }
    }

    /** Output pixel -> source pixel index, exactly as the canvas drawImage calls in live.js. */
    private fun webRender(w: Int, h: Int, bandWidth: Int, overlapPercent: Int, colOffset: Int, rowOffset: Int): IntArray {
        val out = IntArray(w * h) { -1 }
        val tile = minOf(bandWidth, w, h)
        val overlapPx = tile * overlapPercent / 100
        val step = maxOf(1, tile - overlapPx)
        val columnStart = minOf(colOffset, w - 1)
        val rowStart = minOf(rowOffset, h - 1)
        val columns = maxOf(1, (w + step - 1) / step)
        val rows = maxOf(1, (h + step - 1) / step)
        for (r in 0 until rows) {
            val targetY = r * tile
            val tileH = minOf(tile, h - targetY)
            val sourceY = (rowStart + r * step) % h
            if (tileH <= 0) continue
            for (c in 0 until columns) {
                val targetX = c * tile
                val tileW = minOf(tile, w - targetX)
                val sourceX = (columnStart + c * step) % w
                if (tileW <= 0) continue
                var remH = tileH; var sy = sourceY; var ty = targetY
                while (remH > 0) {
                    val sh = minOf(remH, h - sy)
                    var remW = tileW; var sx = sourceX; var tx = targetX
                    while (remW > 0) {
                        val sw = minOf(remW, w - sx)
                        for (dy in 0 until sh) for (dx in 0 until sw) out[(ty + dy) * w + tx + dx] = (sy + dy) * w + sx + dx
                        remW -= sw; tx += sw; sx = (sx + sw) % w
                    }
                    remH -= sh; ty += sh; sy = (sy + sh) % h
                }
            }
        }
        return out
    }
}
