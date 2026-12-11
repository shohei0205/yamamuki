// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
        modifier = modifier.size(56.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** 丸いボタンのアイコンの色(灰色)。 */
val MAP_BUTTON_ICON_COLOR = Color(0xFF5F6368)

/** 設定ボタンのアイコンの色(緑)。 */
val SETTINGS_BUTTON_ICON_COLOR = Color(0xFF43A047)

/** 事前ダウンロードのボタンのアイコンの色(橙)。 */
val DOWNLOAD_BUTTON_ICON_COLOR = Color(0xFFFB8C00)

/** 山の検索ボタンのアイコンの色(紫)。 */
val SEARCH_BUTTON_ICON_COLOR = Color(0xFF8E24AA)

/** モード切替ボタンのアイコンの色(青)。 */
private val MODE_BUTTON_ICON_COLOR = Color(0xFF1A73E8)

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
}

/**
 * 眺望を今の現在地から作り直すボタン。モード切替ボタンの代わりに置く。作っているあいだは進み具合([progress]、0〜1)を輪で出す。
 */
@Composable
fun PanoramaRefreshButton(progress: Float?, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    RoundMapButton(onClick = onClick, enabled = enabled, iconColor = MODE_BUTTON_ICON_COLOR, modifier = modifier) {
        if (progress != null) {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(28.dp),
                color = MODE_BUTTON_ICON_COLOR,
                strokeWidth = 3.dp,
                // 進みの少ないうちも輪の形が見えるよう、下地を描く。
                trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
            )
        } else {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.panorama_refresh),
                tint = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
