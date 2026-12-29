// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.core.content.ContextCompat
import io.github.shohei0205.yamamuki.R
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

/** 横画面プレビューの撮影の状態。撮る 1 コマのあいだだけ [capturing] にし、バーと案内を描かずに画面を写し取る。 */
class PanoramaCapture(private val layer: GraphicsLayer) {
    var capturing by mutableStateOf(false)
        private set

    /** 撮影か保存の途中。二重に撮らないよう、ボタンを効かなくする。 */
    var busy by mutableStateOf(false)

    /** 保存の結果。しばらく画面の上部に出す。 */
    @get:StringRes
    var message by mutableStateOf<Int?>(null)

    private var drawn: CompletableDeferred<Double>? = null

    /** 今の画面を写し取る。返すのは、画像と、その画像を描いたときの方角。 */
    suspend fun take(): Pair<Bitmap, Double> {
        val frame = CompletableDeferred<Double>()
        drawn = frame
        capturing = true
        try {
            val heading = frame.await()
            return layer.toImageBitmap().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true) to heading
        } finally {
            capturing = false
            drawn = null
        }
    }

    /**
     * 画面全体に付け、撮るコマの描画を写し取る。バーを外した画面とずれないよう、[capturing] は、その画面を組み立てたときの値を
     * 受け取る。方角は、眺望が描くときに読むのに合わせて、写し取るコマで [readHeading] から読む。
     */
    fun modifier(capturing: Boolean, readHeading: () -> Double): Modifier = Modifier.drawWithContent {
        if (!capturing) {
            drawContent()
            return@drawWithContent
        }
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
        drawn?.complete(readHeading())
    }
}

/** 透かしの一辺・角の丸み(dp)と、不透明度。iOS と同じ。 */
private const val WATERMARK_SIZE_DP = 28f
private const val WATERMARK_CORNER_DP = 6f
private const val WATERMARK_ALPHA = 0.6f

/** アプリのアイコンの前景は 108dp 四方で、見える範囲は中央の 72dp。 */
private const val ICON_BLEED = (108f - 72f) / 2 / 72f

/** 山むきで作った画像と分かるよう、右上に半透明のアプリのアイコンを重ねる。[right] と [top] は画像の端からの間(画素)。 */
fun Bitmap.drawWatermark(context: Context, density: Float, right: Float, top: Float) {
    val size = WATERMARK_SIZE_DP * density
    val corner = WATERMARK_CORNER_DP * density
    val box = RectF(width - right - size, top, width - right, top + size)
    val icon = ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground) ?: return
    val bleed = size * ICON_BLEED
    with(Canvas(this)) {
        saveLayerAlpha(box, (WATERMARK_ALPHA * 255).roundToInt())
        clipPath(Path().apply { addRoundRect(box, corner, corner, Path.Direction.CW) })
        drawColor(ContextCompat.getColor(context, R.color.ic_launcher_background))
        icon.setBounds(
            (box.left - bleed).roundToInt(), (box.top - bleed).roundToInt(),
            (box.right + bleed).roundToInt(), (box.bottom + bleed).roundToInt(),
        )
        icon.draw(this)
        restore()
    }
}
