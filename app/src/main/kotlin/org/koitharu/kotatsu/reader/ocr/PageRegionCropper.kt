package org.koitharu.kotatsu.reader.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.reader.ui.FastImageRegionDecoder
import org.koitharu.kotatsu.reader.ui.erase.ErasePageTarget
import kotlin.math.max

/**
 * Decodes only the user-selected speech-bubble region from a manga page at full crispness
 * via [FastImageRegionDecoder] (supporting CBZ, AVIF, JXL, WebP, PNG, JPEG, and [org.koitharu.kotatsu.reader.domain.DecodedPageCache]).
 */
object PageRegionCropper {

    data class CroppedRegion(
        val bitmap: Bitmap,
        val sourceLeft: Int,
        val sourceTop: Int,
        val sampleSize: Int,
    )

    private const val MAX_REGION_SIDE_PX = 1600
    private const val MIN_SOURCE_REGION_PX = 12

    suspend fun crop(
        context: Context,
        target: ErasePageTarget,
        screenRect: RectF,
    ): Bitmap? = cropWithOrigin(context, target, screenRect)?.bitmap

    suspend fun cropWithOrigin(
        context: Context,
        target: ErasePageTarget,
        screenRect: RectF,
    ): CroppedRegion? = withContext(Dispatchers.IO) {
        val decoder = FastImageRegionDecoder(Bitmap.Config.ARGB_8888)
        try {
            val size = decoder.init(context, target.imageUri)
            if (size.x <= 0 || size.y <= 0) {
                return@withContext null
            }
            val region = target.screenToRegion(
                left = screenRect.left,
                top = screenRect.top,
                right = screenRect.right,
                bottom = screenRect.bottom,
                width = size.x,
                height = size.y,
            ) ?: return@withContext null

            if (region.width < MIN_SOURCE_REGION_PX || region.height < MIN_SOURCE_REGION_PX) {
                return@withContext null
            }

            val rect = Rect(region.left, region.top, region.right, region.bottom)
            var sampleSize = 1
            val longest = max(rect.width(), rect.height())
            while (longest / sampleSize > MAX_REGION_SIDE_PX) {
                sampleSize *= 2
            }
            val bitmap = decoder.decodeRegion(rect, sampleSize)
            CroppedRegion(
                bitmap = bitmap,
                sourceLeft = rect.left,
                sourceTop = rect.top,
                sampleSize = sampleSize,
            )
        } finally {
            runCatching { decoder.recycle() }
        }
    }
}
