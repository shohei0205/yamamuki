// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.shohei0205.yamamuki.R

/**
 * 方位盤の下の角に置く丸いボタン。白地に影を付け、地図の上でも見分けやすくする。屋外で押しやすいよう 56dp にする。
 * アイコンはボタンごとに色を変える([iconColor])。
 */
@Composable
fun RoundMapButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconColor: Color = MAP_BUTTON_ICON_COLOR,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = Color.White,
        contentColor = iconColor,
        shadowElevation = 6.dp,
        modifier = modifier.size(MAP_BUTTON_SIZE),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** 丸いボタンのアイコンの色(灰色)。 */
val MAP_BUTTON_ICON_COLOR = Color(0xFF5F6368)

/** 設定ボタンのアイコンの色(緑)。 */
val SETTINGS_BUTTON_ICON_COLOR = Color(0xFF43A047)

/** 山データの更新などを知らせるラベルのアイコンの色(橙)。 */
val PEAK_DATA_LABEL_ICON_COLOR = Color(0xFFFB8C00)

/** 山の検索ボタンのアイコンの色(紫)。 */
val SEARCH_BUTTON_ICON_COLOR = Color(0xFF8E24AA)

/** モード切替ボタンのアイコンの色(青)。 */
internal val MODE_BUTTON_ICON_COLOR = Color(0xFF1A73E8)

/** 現在地・方位への追従と手動操作を切り替える。[searching] は検索位置モード(手動位置モードの一種で、押すと現在地のヘディングアップに戻る)。 */
@Composable
fun MapModeButton(manual: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, searching: Boolean = false) {
    val state = stringResource(
        when {
            searching -> R.string.map_mode_search
            manual -> R.string.map_mode_manual
            else -> R.string.map_mode_heading_up
        },
    )
    val action = stringResource(
        when {
            searching || manual -> R.string.map_mode_to_heading_up
            else -> R.string.map_mode_to_manual
        },
    )
    RoundMapButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics {
            stateDescription = state
            contentDescription = action
        },
    ) {
        ModeIcon(manual, enabled)
    }
}

/** 山を映した端末のアイコン。[landscape] なら横長、違えば縦長。iOS と同じ形。 */
@Composable
private fun PhoneIcon(iconSize: Dp, landscape: Boolean) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        val (left, top) = if (landscape) 2f to 6f else 6f to 2f
        drawRoundRect(
            MODE_BUTTON_ICON_COLOR,
            topLeft = Offset(left * u, top * u),
            size = Size((28 - 2 * left) * u, (28 - 2 * top) * u),
            cornerRadius = CornerRadius(3 * u),
            style = Stroke(2 * u),
        )
        val points = if (landscape) {
            listOf(5f to 19f, 11f to 10f, 14.5f to 15f, 17f to 12f, 23f to 19f)
        } else {
            listOf(8.5f to 20f, 12.5f to 11.5f, 14.8f to 15.5f, 16.3f to 13.5f, 19.5f to 20f)
        }
        val mountains = Path().apply {
            points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u) }
            close()
        }
        drawPath(mountains, MODE_BUTTON_ICON_COLOR)
    }
}

/** 左右の矢印のアイコン(左右のスワイプで向きを変える手動モード)。iOS と同じ形。 */
@Composable
private fun SwipeIcon(iconSize: Dp) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        drawLine(MODE_BUTTON_ICON_COLOR, Offset(8 * u, 14 * u), Offset(20 * u, 14 * u), strokeWidth = 2.5f * u)
        val left = Path().apply {
            moveTo(2 * u, 14 * u)
            lineTo(10 * u, 8 * u)
            lineTo(10 * u, 20 * u)
            close()
        }
        val right = Path().apply {
            moveTo(26 * u, 14 * u)
            lineTo(18 * u, 8 * u)
            lineTo(18 * u, 20 * u)
            close()
        }
        drawPath(left, MODE_BUTTON_ICON_COLOR)
        drawPath(right, MODE_BUTTON_ICON_COLOR)
    }
}

/** 方位磁針のアイコン。丸い枠の中に、右上を指す針を描き、北の半分を塗る(iOS と同じ形)。 */
@Composable
private fun CompassIcon(iconSize: Dp) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        drawCircle(MODE_BUTTON_ICON_COLOR, radius = 12 * u, style = Stroke(2 * u))
        val north = Path().apply {
            moveTo(20.4f * u, 7.6f * u)
            lineTo(15.8f * u, 15.8f * u)
            lineTo(12.2f * u, 12.2f * u)
            close()
        }
        val south = Path().apply {
            moveTo(7.6f * u, 20.4f * u)
            lineTo(12.2f * u, 12.2f * u)
            lineTo(15.8f * u, 15.8f * u)
            close()
        }
        drawPath(north, MODE_BUTTON_ICON_COLOR)
        drawPath(south, MODE_BUTTON_ICON_COLOR, style = Stroke(1.5f * u))
    }
}

/** カメラのアイコン(画面の撮影)。iOS と同じ形。 */
@Composable
private fun CameraIcon(iconSize: Dp, enabled: Boolean) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        val color = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray
        val body = Path().apply {
            val points = listOf(3f to 8f, 8.5f to 8f, 10.5f to 5f, 17.5f to 5f, 19.5f to 8f, 25f to 8f, 25f to 23f, 3f to 23f)
            points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u) }
            close()
        }
        drawPath(body, color, style = Stroke(2 * u, join = StrokeJoin.Round))
        drawCircle(color, radius = 4.5f * u, center = Offset(14 * u, 15 * u), style = Stroke(2 * u))
    }
}

/** 方位盤の下の角に置く丸いボタンの大きさ。 */
val MAP_BUTTON_SIZE = 56.dp

/** 下部中央のバー([ViewModeBar])の、端のアイコンの大きさ。 */
private val PANORAMA_ICON_SIZE = 22.dp

/** 下部中央のバー([ViewModeBar])の見た目の高さと、押せる範囲の高さ、端のアイコンの幅。 */
val VIEW_MODE_HEIGHT = 36.dp
private val VIEW_MODE_TOUCH_HEIGHT = 48.dp
private val VIEW_MODE_ICON_WIDTH = 48.dp
private val VIEW_MODE_PADDING = 3.dp

/** 「2D」「3D」の片方の幅。 */
private val VIEW_MODE_SEGMENT_WIDTH = 40.dp

/** バーの下地の不透明度。 */
private const val VIEW_MODE_BAR_ALPHA = 0.82f

/** 切り替えの代わりに撮影のアイコンを挟んだとき(横画面プレビュー)のバーの幅。 */
val VIEW_MODE_ICONS_WIDTH = VIEW_MODE_ICON_WIDTH * 3 + VIEW_MODE_PADDING * 2
/** 押せる範囲が、バーの見た目より上下にはみ出す長さ。 */
val VIEW_MODE_TOUCH_MARGIN = (VIEW_MODE_TOUCH_HEIGHT - VIEW_MODE_HEIGHT) / 2

/** モード切替のアイコン。手動なら照準マーク、そうでなければ青い矢印。 */
@Composable
private fun ModeIcon(manual: Boolean, enabled: Boolean) {
    Canvas(Modifier.size(28.dp)) {
        val color = if (!enabled) Color.LightGray else MODE_BUTTON_ICON_COLOR
        val u = size.width / 28f
        if (manual) {
            drawCircle(color, radius = 8 * u, style = Stroke(2 * u))
            for (direction in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
                drawLine(color, center + direction * (8 * u), center + direction * (13 * u), strokeWidth = 2 * u)
            }
        } else {
            val arrow = Path().apply {
                moveTo(14 * u, 2 * u)
                lineTo(24 * u, 25 * u)
                lineTo(14 * u, 20 * u)
                lineTo(4 * u, 25 * u)
                close()
            }
            drawPath(arrow, color)
        }
    }
}

/**
 * 眺望(3D)の右下のボタン。方位盤のモード切替と同じ位置に置き、そのときにできることを 1 つだけ出す。
 * - 作っているあいだ([progress]、0〜1): 進み具合を輪で出し、輪の中に停止の印を描く。押すと作るのをやめる。
 * - 検索した山から見ているとき([searching]): 照準マーク。押すと現在地へ戻る(山は動かないので、作り直す必要が無い)。
 * - 現在地から見ているとき: 丸い矢印。押すと今の現在地から作り直す。
 *
 * 押したときの動きは呼び出し側が決める。
 */
@Composable
fun PanoramaActionButton(progress: Float?, searching: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(
        when {
            progress != null -> R.string.panorama_cancel
            searching -> R.string.panorama_leave_viewpoint
            else -> R.string.panorama_refresh
        },
    )
    RoundMapButton(
        onClick = onClick,
        enabled = enabled,
        iconColor = MODE_BUTTON_ICON_COLOR,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        if (progress != null) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(28.dp),
                    color = MODE_BUTTON_ICON_COLOR,
                    strokeWidth = 3.dp,
                    // 進みの少ないうちも輪の形が見えるよう、下地を描く。
                    trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
                )
                Box(Modifier.size(10.dp).background(MODE_BUTTON_ICON_COLOR, RoundedCornerShape(2.dp)))
            }
        } else if (searching) {
            ModeIcon(manual = true, enabled = enabled)
        } else {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                tint = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * 下部中央(双眼鏡の下)に置く横長のバー。方位盤(2D)と眺望(3D)の切り替えを持ち、眺望では左右に広がって、左端に横画面プレビューを開く
 * アイコン、右端に方位モードと手動モードの切り替えを出す([iconsShown] は広がり具合、0〜1)。左右の丸いボタンを 2D と同じ数に保つため、
 * 眺望だけの操作はここにまとめる。
 *
 * 切り替えは「2D」「3D」を並べ、今の表示を青地に白い字で示し、どこを押しても切り替わる。地形をダウンロードしているあいだは、「3D」の
 * 代わりに進み具合([progress]、0〜1)を輪で出す。[toggleShown] が false なら切り替えを出さない(地形を直接選んでいる開発用のとき)。
 * 横画面プレビュー([PanoramaPreviewBar])にも、切り替えを除いた同じ見た目のバーを出す。
 *
 * 広がったときに [maxWidth] に収まらない狭い画面では、両端のアイコンの幅を縮める。
 * 見た目の高さは 36dp で、押せる範囲は上下に 6dp ずつ広げる。
 */
@Composable
fun ViewModeBar(
    panorama: Boolean,
    toggleShown: Boolean,
    progress: Float?,
    enabled: Boolean,
    onToggle: () -> Unit,
    iconsShown: Float,
    maxWidth: Dp,
    manual: Boolean,
    onOpenLandscape: () -> Unit,
    onToggleMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val iconWidth = ((maxWidth - VIEW_MODE_SEGMENT_WIDTH * 2 - VIEW_MODE_PADDING * 2) / 2).coerceIn(PANORAMA_ICON_SIZE, VIEW_MODE_ICON_WIDTH)
    BarFrame(modifier) {
        OrientationIcon(iconsShown, landscape = false, onOpenLandscape, iconWidth)
        if (toggleShown) ViewModeToggle(panorama, progress, enabled, onToggle)
        PanoramaModeIcon(iconsShown, manual, onToggleMode, iconWidth)
    }
}

/**
 * 横画面プレビューの下部中央に置くバー。縦画面のバーと同じ並びで、左に縦画面へ戻るアイコン、右に方位モードと手動モードの切り替えを出し、
 * 間に撮影のアイコンを置く。[captureEnabled] が false(眺望がまだ無い・保存の途中)なら撮影できない。
 */
@Composable
fun PanoramaPreviewBar(
    manual: Boolean,
    captureEnabled: Boolean,
    onExit: () -> Unit,
    onCapture: () -> Unit,
    onToggleMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BarFrame(modifier) {
        OrientationIcon(shown = 1f, landscape = true, onExit)
        BarIcon(shown = 1f, VIEW_MODE_ICON_WIDTH, stringResource(R.string.panorama_capture), state = null, onCapture, captureEnabled) {
            CameraIcon(PANORAMA_ICON_SIZE, captureEnabled)
        }
        PanoramaModeIcon(shown = 1f, manual, onToggleMode)
    }
}

/** バーの下地。景色や地図に馴染むよう半透明の白にする。影は半透明の下地に透けて濁るので付けない。 */
@Composable
private fun BarFrame(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.height(VIEW_MODE_TOUCH_HEIGHT)) {
        Surface(
            shape = RoundedCornerShape(50),
            color = Color.White.copy(alpha = VIEW_MODE_BAR_ALPHA),
            modifier = Modifier.matchParentSize().padding(vertical = VIEW_MODE_TOUCH_MARGIN),
        ) {}
        Row(Modifier.fillMaxHeight().padding(horizontal = VIEW_MODE_PADDING), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/** 縦画面と横画面プレビューの切り替え。押したあとの画面の向きの端末を描く。[landscape] は今が横画面か。 */
@Composable
private fun OrientationIcon(shown: Float, landscape: Boolean, onClick: () -> Unit, width: Dp = VIEW_MODE_ICON_WIDTH) {
    BarIcon(shown, width, stringResource(if (landscape) R.string.panorama_to_portrait else R.string.panorama_to_landscape), state = null, onClick) {
        PhoneIcon(PANORAMA_ICON_SIZE, landscape = !landscape)
    }
}

/**
 * 方位モード(端末の向きに合わせる。方位磁針)と手動モード(左右のスワイプで向きを変える。左右の矢印)の切り替え。
 * 右下の照準マーク(現在地へ戻る)と見分けられるよう、方位盤のモード切替とは違うアイコンにする。
 */
@Composable
private fun PanoramaModeIcon(shown: Float, manual: Boolean, onClick: () -> Unit, width: Dp = VIEW_MODE_ICON_WIDTH) {
    BarIcon(
        shown,
        width,
        stringResource(if (manual) R.string.panorama_mode_to_compass else R.string.panorama_mode_to_manual),
        state = stringResource(if (manual) R.string.panorama_mode_manual else R.string.panorama_mode_compass),
        onClick,
    ) {
        if (manual) SwipeIcon(PANORAMA_ICON_SIZE) else CompassIcon(PANORAMA_ICON_SIZE)
    }
}

/** [ViewModeBar] の端のアイコン。[shown](0〜1)に合わせて幅を広げながら濃くする。 */
@Composable
private fun BarIcon(
    shown: Float,
    width: Dp,
    action: String,
    state: String?,
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    if (shown <= 0f) return
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .width(width * shown)
            .fillMaxHeight()
            .alpha(shown)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = action
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(30.dp).fillMaxWidth().clip(RoundedCornerShape(50)).indication(interaction, ripple()),
            contentAlignment = Alignment.Center,
        ) { icon() }
    }
}

@Composable
private fun ViewModeToggle(panorama: Boolean, progress: Float?, enabled: Boolean, onClick: () -> Unit) {
    val state = stringResource(if (panorama) R.string.view_mode_3d else R.string.view_mode_2d)
    val action = stringResource(if (panorama) R.string.view_mode_to_dial else R.string.view_mode_to_panorama)
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxHeight()
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                stateDescription = state
                contentDescription = action
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.clip(RoundedCornerShape(50)).indication(interaction, ripple())) {
            ViewModeSegment(stringResource(R.string.view_mode_2d), selected = !panorama, enabled = enabled)
            if (progress != null) {
                Box(Modifier.size(width = VIEW_MODE_SEGMENT_WIDTH, height = 30.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(18.dp),
                        color = MODE_BUTTON_ICON_COLOR,
                        strokeWidth = 2.dp,
                        trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
                    )
                }
            } else {
                ViewModeSegment(stringResource(R.string.view_mode_3d), selected = panorama, enabled = enabled)
            }
        }
    }
}

/** 2D/3D の切り替えの片方。選んでいる方は青地に白い字にする。 */
@Composable
private fun ViewModeSegment(text: String, selected: Boolean, enabled: Boolean) {
    val accent = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray
    Box(
        Modifier
            .size(width = VIEW_MODE_SEGMENT_WIDTH, height = 30.dp)
            .then(if (selected) Modifier.background(accent, RoundedCornerShape(50)) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else MAP_BUTTON_ICON_COLOR,
        )
    }
}
