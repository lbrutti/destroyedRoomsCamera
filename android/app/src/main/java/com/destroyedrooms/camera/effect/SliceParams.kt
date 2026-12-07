package com.destroyedrooms.camera.effect

import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

/**
 * User-facing effect settings.
 *
 * Band width is in "reference pixels": the effect is always evaluated as if the image were
 * [REFERENCE_WIDTH] pixels wide (the web version's preview width). That makes the live
 * preview, the recorded video and the full-resolution still look identical, whatever their
 * real resolution.
 */
data class SliceParams(
    val bandWidth: Int = 80,
    val overlapPercent: Int = 25,
    /** Column starting offset, as a fraction [0, 1) of the image width. */
    val columnOffset: Float = 0f,
    /** Row starting offset, as a fraction [0, 1) of the image height. */
    val rowOffset: Float = 0f,
) {
    /** Resolves the settings for an image with the given width / height ratio. */
    fun resolve(aspect: Float): ResolvedSlice {
        val logicalWidth = REFERENCE_WIDTH
        val logicalHeight = REFERENCE_WIDTH / aspect
        val tile = minOf(bandWidth.toFloat(), logicalWidth, logicalHeight)
        val overlap = floor(tile * overlapPercent / 100f)
        val step = max(1f, tile - overlap)
        return ResolvedSlice(
            logicalWidth = logicalWidth,
            logicalHeight = logicalHeight,
            tile = tile,
            step = step,
            startX = columnOffset * logicalWidth,
            startY = rowOffset * logicalHeight,
        )
    }

    companion object {
        const val REFERENCE_WIDTH = 900f
        const val MIN_BAND = 20
        const val MAX_BAND = 400
        const val MAX_OVERLAP = 80

        fun random(random: Random = Random.Default) = SliceParams(
            bandWidth = random.nextInt(MIN_BAND, MAX_BAND + 1),
            overlapPercent = random.nextInt(0, MAX_OVERLAP + 1),
            columnOffset = random.nextFloat(),
            rowOffset = random.nextFloat(),
        )
    }
}

/**
 * The effect in logical-pixel space. For each axis, output coordinate p maps to source
 * coordinate (start + c * step + (p - c * tile)) mod size, where c = floor(p / tile):
 * every tile copies a tile-sized window of the source, and consecutive windows advance by
 * `step`, so they overlap by tile - step. Rows and columns are independent, which lets the CPU
 * path use two 1-D lookup tables and the GPU path evaluate it with a handful of ALU ops.
 */
data class ResolvedSlice(
    val logicalWidth: Float,
    val logicalHeight: Float,
    val tile: Float,
    val step: Float,
    val startX: Float,
    val startY: Float,
)
