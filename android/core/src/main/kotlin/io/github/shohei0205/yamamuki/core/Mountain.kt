// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import java.util.Locale
import kotlin.math.abs

/**
 * 山頂 1 件。
 * [nameReading] から下は、yamamuki-data の地点データ版 5 の項目。版 4 までのデータから取り込んだ山には無い。
 */
data class Mountain(
    /**
     * 山データの種類の中で一意な地点の ID。地点データの id のほか、OSM の山頂(osm-peaks)では
     * ノード番号から作った「osm:<番号>」。
     */
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /** 標高(m)。OSM に ele タグが無い、または解釈できない場合は null。 */
    val elevationM: Double?,
    /** 山名の読み仮名。 */
    val nameReading: String? = null,
    /** 別名。 */
    val aliases: List<String> = emptyList(),
    /** Wikipedia の記事の URL(https)。 */
    val wikipediaUrl: String? = null,
    /** Wikidata の項目の URL(https)。 */
    val wikidataUrl: String? = null,
    /** 「日本百名山」などの分類ラベル。 */
    val tags: List<String> = emptyList(),
    /** 地点ごとの画像。 */
    val graphic: PointGraphic? = null,
)

/** 地点ごとの画像(地点データの graphic)。 */
data class PointGraphic(
    /** SVG の本文。 */
    val svg: String,
    /** アプリの標準の大きさに対する表示倍率。 */
    val scale: Double = 1.0,
)

/** 現在地から見た山。距離と方位角(真北基準、時計回り 0〜360°)を持つ。 */
data class NearbyMountain(
    val mountain: Mountain,
    val distanceKm: Double,
    val bearingDeg: Double,
)

/** ([latitude], [longitude]) から見たこの山の距離と方位。 */
fun Mountain.seenFrom(latitude: Double, longitude: Double): NearbyMountain = NearbyMountain(
    mountain = this,
    distanceKm = GeoMath.distanceKm(latitude, longitude, this.latitude, this.longitude),
    bearingDeg = GeoMath.bearingDeg(latitude, longitude, this.latitude, this.longitude),
)

/** 方位盤で山アイコンの色と形を分ける標高の区分。 */
enum class ElevationClass {
    /** 1000m 未満。標高不明もここに含める。 */
    LOW,

    /** 1000m 以上 2000m 未満。 */
    MIDDLE,

    /** 2000m 以上。 */
    HIGH,
}

fun Mountain.elevationClass(): ElevationClass {
    val ele = elevationM ?: return ElevationClass.LOW
    return when {
        ele < 1000.0 -> ElevationClass.LOW
        ele < 2000.0 -> ElevationClass.MIDDLE
        else -> ElevationClass.HIGH
    }
}

/**
 * 詳細表示の標高。「1,212 m」。不明なら null で、「不明」の文言はアプリの文字列リソースで出す。
 * 山と現在地で共通に使う。
 */
fun elevationText(elevationM: Double?): String? {
    val ele = elevationM ?: return null
    return String.format(Locale.US, "%,d m", Math.round(ele))
}

fun Mountain.elevationText(): String? = elevationText(elevationM)

/**
 * 緯度や経度の数値の部分。「35.36056°」。南緯・西経でも正の数にする。[fractionDigits] は小数点以下の桁数。
 * 「北緯」「東経」などの語はアプリの文字列リソースで付ける。
 */
fun degreeText(deg: Double, fractionDigits: Int = 5): String = String.format(Locale.US, "%.${fractionDigits}f°", abs(deg))

/** 詳細表示の距離。1km 未満は「850 m」、以上は「12.3 km」。 */
fun distanceText(distanceKm: Double): String =
    if (distanceKm < 1.0) {
        "${Math.round(distanceKm * 1000)} m"
    } else {
        String.format(Locale.US, "%,.1f km", distanceKm)
    }

/**
 * 標高が [minElevationM] 以上の山だけにする。0 以下なら絞り込まない。
 * 絞り込むときは、標高が不明な山は基準を満たすか分からないので除く。
 */
fun Mountain.meetsMinElevation(minElevationM: Int): Boolean {
    if (minElevationM <= 0) return true
    val ele = elevationM ?: return false
    return ele >= minElevationM
}

/** キャッシュ容量や、ダウンロードするデータの大きさの表示。「820 KB」「1.3 MB」。 */
fun byteSizeText(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${Math.round(bytes / 1024.0)} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/**
 * 現在地が山頂にいるとみなす水平距離。山頂に着いてから使う想定なので狭くとる
 * (屋外の GPS の水平誤差 5〜20m に少し余裕を持たせた値)。標高は GPS の誤差が大きいので判定に使わない。
 */
const val SUMMIT_RADIUS_KM = 0.03

/** 現在地から [radiusKm] 以内にある山のうち、いちばん近いもの。無ければ null。 */
fun summitAt(mountains: List<NearbyMountain>, radiusKm: Double = SUMMIT_RADIUS_KM): NearbyMountain? =
    mountains.filter { it.distanceKm <= radiusKm }.minByOrNull { it.distanceKm }
