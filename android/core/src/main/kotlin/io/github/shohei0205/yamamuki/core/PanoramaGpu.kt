// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.core

import kotlin.math.cos
import kotlin.math.sin

/**
 * 眺望を GPU で描くときに渡す値。[TerrainPanorama.render] と同じ絵を描くため、格子・地表・色・画像の範囲を平らな配列にする。
 * GPU は倍精度を使えない端末が多いので単精度にする。求められない標高(NaN)は [MISSING_M] にする(シェーダーでの NaN の
 * 扱いは端末によって違うため)。並びは [PanoramaGpuShader] のシェーダーと iOS の Metal のシェーダーに合わせる。
 *
 * - [ints]: 画像の幅・高さ、段の数、地表の有無、3 つの段彩の数、海・かすみ・空(地平線・天頂)の色、地図の画像の数と、
 *   その値の [ints]・[floats] の中の始まり([INT_HEADER] 個)、段ごとの点の数と [heights] の中の始まり、段彩の色(標高だけ・
 *   森林でない地面・森林の順)、地図の画像ごとの一辺と始まり([cover] に続けて [texture] の画像を狭い順に並べた中での位置)。
 * - [floats]: 画像の上端の仰角、1 画素の角度、目の高さ、描く最も遠い距離、陰影の強さ、稜線の濃さ、地図に掛ける陰影の強さ、
 *   画像の左端の方位([FLOAT_HEADER] 個)、段ごとの半径と点の間隔、段彩の標高([ints] の色と同じ順)、地図の画像ごとの半径。
 * - [heights]: 段ごとの点の標高(m)を細かい段から順につないだもの。
 * - [cover]: [heights] と同じ並びの地表。下位 8 ビットが森林、次の 8 ビットが水域の濃さ(0〜255)。地表が無ければ 0 を 1 つ。
 * - [texture]: 地面に貼る地図。シェーダーから使えるバッファの数が少ない端末があるので、[cover] と同じバッファに続けて入れる。
 */
class PanoramaGpuInput {
    val width: Int
    val height: Int
    val ints: IntArray
    val floats: FloatArray
    val heights: FloatArray
    val cover: IntArray
    val texture: PanoramaTexture?

    /** 色を生成済みなら、格子・地表・地図は転送せず、未使用のバッファには 1 要素だけ渡す。 */
    constructor(view: PanoramaView, ridgeShade: Double) {
        width = view.width
        height = view.height
        ints = IntArray(INT_HEADER)
        ints[0] = width
        ints[1] = height
        floats = FloatArray(FLOAT_HEADER)
        floats[5] = ridgeShade.toFloat()
        heights = floatArrayOf(0f)
        cover = intArrayOf(0)
        texture = null
    }

    /** 同じ眺望で範囲だけを変える。標高・地表・地図の配列を作り直さない。 */
    constructor(source: PanoramaGpuInput, view: PanoramaView) {
        width = view.width
        height = view.height
        ints = source.ints.copyOf()
        ints[0] = width
        ints[1] = height
        floats = source.floats.copyOf()
        floats[0] = view.topDeg.toFloat()
        floats[1] = view.degPerPx.toFloat()
        floats[7] = view.leftDeg.toFloat()
        heights = source.heights
        cover = source.cover
        texture = source.texture
    }

    constructor(
        grid: PanoramaGrid,
        eyeM: Double,
        view: PanoramaView,
        palette: PanoramaPalette,
        cover: PanoramaCover? = null,
        texture: PanoramaTexture? = null,
    ) {
        width = view.width
        height = view.height
        this.texture = texture
        require(cover == null || cover.rings == grid.rings) { "格子と地表の段が合わない" }
        val rings = grid.rings
        val stopLists = listOf(palette.stops, palette.openStops, palette.forestStops)
        val offsets = rings.runningFold(0) { sum, ring -> sum + ring.samples * ring.samples }
        val layers = texture?.layers.orEmpty()
        val stopCount = stopLists.sumOf { it.size }
        val textureOffsets = layers.runningFold(if (cover == null) 1 else offsets.last()) { sum, layer -> sum + layer.pixels.size }
        ints = (
            listOf(
                width, height, rings.size, if (cover != null) 1 else 0,
                palette.stops.size, palette.openStops.size, palette.forestStops.size,
                palette.sea, palette.haze, palette.skyHorizon,
                layers.size, INT_HEADER + rings.size * 2 + stopCount, FLOAT_HEADER + rings.size * 2 + stopCount,
            ) + rings.indices.flatMap { listOf(rings[it].samples, offsets[it]) } + stopLists.flatMap { s -> s.map { it.second } } +
                layers.indices.flatMap { listOf(layers[it].size, textureOffsets[it]) }
            ).toIntArray()
        floats = (
            listOf(
                view.topDeg, view.degPerPx, eyeM, minOf(TerrainPanorama.MAX_DISTANCE_KM, grid.reachKm),
                palette.shadeStrength, texture?.ridgeShade ?: palette.ridgeShade, texture?.shadeStrength ?: 0.0, view.leftDeg,
            ) + rings.flatMap { listOf(it.halfKm, it.stepKm) } + stopLists.flatMap { s -> s.map { it.first } } + layers.map { it.halfKm }
            ).map { it.toFloat() }.toFloatArray()
        heights = FloatArray(offsets.last())
        for (k in rings.indices) {
            grid.heights[k].forEachIndexed { i, h -> heights[offsets[k] + i] = if (h.isNaN()) MISSING_M else h }
        }
        this.cover = if (cover == null) {
            IntArray(1)
        } else {
            IntArray(offsets.last()).also { out ->
                for (k in rings.indices) {
                    val forest = cover.forest[k]
                    val water = cover.water[k]
                    for (i in forest.indices) out[offsets[k] + i] = (forest[i].toInt() and 0xFF) or ((water[i].toInt() and 0xFF) shl 8)
                }
            }
        }
    }

    /** [cover] と [texture] の画像を続けて並べた長さ。 */
    val coverAndTextureSize: Int get() = cover.size + texture?.layers.orEmpty().sumOf { it.pixels.size }

    companion object {
        /** 求められない標高の代わりの値(m)。 */
        const val MISSING_M = -1.0e9f

        /** [ints]・[floats] の、段の値より前に置く値の数。 */
        const val INT_HEADER = 13
        const val FLOAT_HEADER = 8
    }
}

/** 眺望を描く OpenGL ES 3.1 のコンピュートシェーダー。下書きは列ごとに描き、本番は画素ごとに稜線を重ねる。 */
object PanoramaGpuShader {
    /** 1 つのワークグループのスレッドの数(列の数)。 */
    const val LOCAL_SIZE = 64

    /** 入力の SSBO の結び付け先。[PanoramaGpuInput] の ints・floats・heights・cover(続けて texture)の順で、画像の画素は [BINDING_PIXELS]。 */
    const val BINDING_INTS = 0
    const val BINDING_FLOATS = 1
    const val BINDING_HEIGHTS = 2
    const val BINDING_COVER = 3
    const val BINDING_PIXELS = 4

    /** シェーダーに埋め込む定数。iOS の Metal のシェーダーも同じ値を使う。 */
    fun constants(): List<Pair<String, Double>> {
        val azimuth = Math.toRadians(TerrainPanorama.LIGHT_AZIMUTH)
        val altitude = Math.toRadians(TerrainPanorama.LIGHT_ALTITUDE)
        return listOf(
            "START_KM" to TerrainPanorama.DRAW_START_KM,
            "NEAR_STEP_RATIO" to TerrainPanorama.NEAR_STEP_RATIO,
            "STEP_RATIO" to TerrainPanorama.STEP_RATIO,
            "MIN_STEP_KM" to TerrainPanorama.MIN_STEP_KM,
            "HAZE_KM" to TerrainPanorama.HAZE_KM,
            "MAX_REFLECTION" to TerrainPanorama.MAX_REFLECTION,
            "REFLECTION_DEG" to TerrainPanorama.REFLECTION_DEG,
            "RIDGE_RATIO" to TerrainPanorama.RIDGE_RATIO,
            "RIDGE_MIN_KM" to TerrainPanorama.RIDGE_MIN_KM,
            "EARTH_RADIUS_M" to GeoMath.EARTH_RADIUS_KM * 1000,
            "REFRACTION" to GeoMath.REFRACTION_COEFFICIENT,
            "WATER_LOW" to PanoramaCover.WATER_LOW,
            "WATER_HIGH" to PanoramaCover.WATER_HIGH,
            "LIGHT_X" to sin(azimuth) * cos(altitude),
            "LIGHT_Y" to cos(azimuth) * cos(altitude),
            "LIGHT_Z" to sin(altitude),
            "MISSING_M" to PanoramaGpuInput.MISSING_M.toDouble(),
        )
    }

    val GLSL: String by lazy {
        val defines = constants().joinToString("\n") { (name, value) -> "const float $name = ${value.toFloat()};" }
        """
#version 310 es
precision highp float;
precision highp int;
layout(local_size_x = $LOCAL_SIZE) in;
layout(std430, binding = $BINDING_INTS) readonly buffer Ints { int I[]; };
layout(std430, binding = $BINDING_FLOATS) readonly buffer Floats { float F[]; };
layout(std430, binding = $BINDING_HEIGHTS) readonly buffer Heights { float H[]; };
layout(std430, binding = $BINDING_COVER) readonly buffer Cover { uint C[]; };
layout(std430, binding = $BINDING_PIXELS) buffer Pixels { uint P[]; };
$defines
const int IH = ${PanoramaGpuInput.INT_HEADER};
const int FH = ${PanoramaGpuInput.FLOAT_HEADER};

bool missing(float h) { return h < MISSING_M * 0.5; }
vec3 rgb(int c) { return vec3(float((c >> 16) & 255), float((c >> 8) & 255), float(c & 255)); }
vec3 rgbu(uint c) { return vec3(float((c >> 16) & 255u), float((c >> 8) & 255u), float(c & 255u)); }
vec3 roundc(vec3 v) { return clamp(floor(v + 0.5), 0.0, 255.0); }
vec3 blend(vec3 a, vec3 b, float t) { return roundc(a * (1.0 - t) + b * t); }
uint pack(vec3 c) { return 0xFF000000u | (uint(c.r) << 16) | (uint(c.g) << 8) | uint(c.b); }

float heightAt(float e, float n) {
    float r = max(abs(e), abs(n));
    int rings = I[2];
    for (int k = 0; k < rings; k++) {
        float halfKm = F[FH + 2 * k];
        if (r > halfKm) continue;
        float stepKm = F[FH + 2 * k + 1];
        int count = I[IH + 2 * k];
        int offset = I[IH + 2 * k + 1];
        float gx = (e + halfKm) / stepKm;
        float gy = (halfKm - n) / stepKm;
        int a = clamp(int(floor(gx)), 0, count - 2);
        int b = clamp(int(floor(gy)), 0, count - 2);
        float fx = gx - float(a);
        float fy = gy - float(b);
        int i = offset + b * count + a;
        int idx[4] = int[4](i, i + 1, i + count, i + count + 1);
        float ws[4] = float[4]((1.0 - fx) * (1.0 - fy), fx * (1.0 - fy), (1.0 - fx) * fy, fx * fy);
        float sum = 0.0;
        float weight = 0.0;
        bool lacking = false;
        for (int j = 0; j < 4; j++) {
            if (ws[j] <= 0.0) continue;
            float v = H[idx[j]];
            if (missing(v)) { lacking = true; } else { sum += v * ws[j]; weight += ws[j]; }
        }
        if (!lacking) return sum / weight;
        if (k == rings - 1) return weight > 0.0 ? sum / weight : MISSING_M;
    }
    return MISSING_M;
}

float stepAt(float e, float n) {
    float r = max(abs(e), abs(n));
    int rings = I[2];
    for (int k = 0; k < rings; k++) if (r <= F[FH + 2 * k]) return F[FH + 2 * k + 1];
    return F[FH + 2 * (rings - 1) + 1];
}

// 地表の濃さ(0〜1)。shift が 0 なら森林、8 なら水域。格子の外は -1。
float coverAt(float e, float n, uint shift) {
    float r = max(abs(e), abs(n));
    int rings = I[2];
    for (int k = 0; k < rings; k++) {
        float halfKm = F[FH + 2 * k];
        if (r > halfKm) continue;
        float stepKm = F[FH + 2 * k + 1];
        int count = I[IH + 2 * k];
        int offset = I[IH + 2 * k + 1];
        float gx = (e + halfKm) / stepKm;
        float gy = (halfKm - n) / stepKm;
        int a = clamp(int(floor(gx)), 0, count - 2);
        int b = clamp(int(floor(gy)), 0, count - 2);
        float fx = clamp(gx - float(a), 0.0, 1.0);
        float fy = clamp(gy - float(b), 0.0, 1.0);
        int i = offset + b * count + a;
        float v00 = float((C[i] >> shift) & 255u) / 255.0;
        float v10 = float((C[i + 1] >> shift) & 255u) / 255.0;
        float v01 = float((C[i + count] >> shift) & 255u) / 255.0;
        float v11 = float((C[i + count + 1] >> shift) & 255u) / 255.0;
        return (v00 * (1.0 - fx) + v10 * fx) * (1.0 - fy) + (v01 * (1.0 - fx) + v11 * fx) * fy;
    }
    return -1.0;
}

float shade(float e, float n) {
    float s = stepAt(e, n);
    float h1 = heightAt(e + s, n);
    float h2 = heightAt(e - s, n);
    float h3 = heightAt(e, n + s);
    float h4 = heightAt(e, n - s);
    if (missing(h1) || missing(h2) || missing(h3) || missing(h4)) return 1.0;
    float dx = (h1 - h2) / (2.0 * s * 1000.0);
    float dy = (h3 - h4) / (2.0 * s * 1000.0);
    float lambert = (-dx * LIGHT_X - dy * LIGHT_Y + LIGHT_Z) / sqrt(dx * dx + dy * dy + 1.0);
    return clamp(lambert / LIGHT_Z, 0.0, 1.6);
}

// 段彩。fBase・iBase は段彩の標高と色の始まり。
vec3 elevationColor(int fBase, int iBase, int count, float h) {
    if (h <= F[fBase]) return rgb(I[iBase]);
    for (int i = 1; i < count; i++) {
        float h1 = F[fBase + i];
        if (h <= h1) {
            float h0 = F[fBase + i - 1];
            return blend(rgb(I[iBase + i - 1]), rgb(I[iBase + i]), (h - h0) / (h1 - h0));
        }
    }
    return rgb(I[iBase + count - 1]);
}

// 地図の色(0〜255)と透明度(0〜1)。透明なら次に広い画像で求め直し、どこにも無ければ透明度は 0。
vec4 textureAt(float e, float n) {
    float r = max(abs(e), abs(n));
    int layers = I[10];
    for (int k = 0; k < layers; k++) {
        float halfKm = F[I[12] + k];
        if (r > halfKm) continue;
        int size = I[I[11] + 2 * k];
        int offset = I[I[11] + 2 * k + 1];
        float perKm = float(size) / (2.0 * halfKm);
        float gx = (e + halfKm) * perKm - 0.5;
        float gy = (halfKm - n) * perKm - 0.5;
        int a = clamp(int(floor(gx)), 0, size - 2);
        int b = clamp(int(floor(gy)), 0, size - 2);
        float fx = clamp(gx - float(a), 0.0, 1.0);
        float fy = clamp(gy - float(b), 0.0, 1.0);
        float alpha = 0.0;
        vec3 sum = vec3(0.0);
        for (int j = 0; j < 4; j++) {
            uint p = C[offset + (b + j / 2) * size + a + j % 2];
            float w = (j % 2 == 0 ? 1.0 - fx : fx) * (j / 2 == 0 ? 1.0 - fy : fy) * float(p >> 24);
            alpha += w;
            sum += rgbu(p) * w;
        }
        float outAlpha = floor(alpha + 0.5);
        if (outAlpha <= 0.0) continue;
        return vec4(roundc(sum / alpha), outAlpha / 255.0);
    }
    return vec4(0.0);
}

// かすませる前の地面の色。
vec3 ground(float h, float shadeValue, float forest, float water, float reflection) {
    vec3 waterColor = blend(rgb(I[7]), rgb(I[9]), clamp(reflection, 0.0, 1.0));
    if (water >= 1.0) return waterColor;
    int rings = I[2];
    int nStops = I[4];
    int nOpen = I[5];
    int nForest = I[6];
    int fStops = FH + 2 * rings;
    int iStops = IH + 2 * rings;
    vec3 base;
    if (forest < 0.0) {
        base = elevationColor(fStops, iStops, nStops, h);
    } else {
        vec3 open = elevationColor(fStops + nStops, iStops + nStops, nOpen, h);
        vec3 wood = elevationColor(fStops + nStops + nOpen, iStops + nStops + nOpen, nForest, h);
        base = blend(open, wood, clamp(forest, 0.0, 1.0));
    }
    vec3 lit = roundc(base * (1.0 + (shadeValue - 1.0) * F[4]));
    return water > 0.0 ? blend(lit, waterColor, clamp(water, 0.0, 1.0)) : lit;
}

// 稜線の線。いちばん下の行は画面で下へ引き伸ばして足もとを塗り、そのとき 1 つ上の行の色も混ざることがあるので、下の 2 行には線を引かない(線のある列だけが縦の筋になるため)。
float ridgeStrength(float km) {
    float level = km <= 1.0 ? 45.0 :
        km <= 10.0 ? 45.0 - (km - 1.0) * 5.0 / 9.0 :
        km <= 30.0 ? 40.0 - (km - 10.0) * 0.5 :
        km <= 50.0 ? 30.0 - (km - 30.0) * 0.4 :
        km <= 100.0 ? 22.0 - (km - 50.0) * 0.2 :
        km <= 140.0 ? 12.0 - (km - 100.0) * 0.1 : 8.0;
    return floor(level + 0.5) / 45.0;
}

void darkenRows(int x, int width, int top, int height, float y, bool skyEdge, float km) {
    float strength = ridgeStrength(km);
    float f = clamp(floor((y - float(top)) * 64.0 + 0.5), 0.0, 63.0) / 64.0;
    for (int r = top; r < min(top + 3, height); r++) {
        int i = r * width + x;
        float weight = r == top ? (skyEdge ? 1.0 : 1.0 - f) : (r == top + 1 ? 1.0 : f);
        if (r < height - 2 && weight > 0.0) {
            float factor = 1.0 - (1.0 - F[5]) * weight * strength;
            P[i] = pack(roundc(rgbu(P[i]) * factor));
        }
        if (skyEdge && r == top) {
            uint alpha = uint(255.0 * (1.0 - f) + 0.5);
            P[i] = (P[i] & 0xffffffu) | (alpha << 24);
        }
    }
}

// 斜面の距離を補間してから地図を見る。異なる斜面間でテクスチャを補間しない。
uint paintRow(int r, float se, float ce, float previousAngle, float previousKm, float angle, float d) {
    float topDeg = F[0];
    float degPerPx = F[1];
    bool hasCover = I[3] != 0;
    // 1 歩が何行にもなる斜面で同じ色が縦に続いて粗く見えないよう、行ごとの距離を、1 つ手前の点との間で求め、
    // その地点の色で塗る。
    float rowKm = d;
    float rowDeg = angle;
    if (previousAngle > -1.0e29 && angle > previousAngle) {
        rowDeg = clamp(topDeg - (float(r) + 0.5) * degPerPx, previousAngle, angle);
        rowKm = previousKm + (d - previousKm) * (rowDeg - previousAngle) / (angle - previousAngle);
    }
    float e = rowKm * se;
    float n = rowKm * ce;
    float rowRaw = heightAt(e, n);
    float ground0 = missing(rowRaw) ? 0.0 : max(0.0, rowRaw);
    float shadeValue = missing(rowRaw) ? 1.0 : shade(e, n);
    vec4 map = I[10] > 0 ? textureAt(e, n) : vec4(0.0);
    vec3 lit = roundc(map.rgb * (1.0 + (shadeValue - 1.0) * F[6]));
    float haze = 1.0 - exp(-rowKm / HAZE_KM);
    if (map.a == 1.0) return pack(blend(lit, rgb(I[8]), haze));
    float forest = hasCover ? coverAt(e, n, 0u) : -1.0;
    float water = 0.0;
    if (hasCover) {
        float w = coverAt(e, n, 8u);
        if (w >= 0.0) {
            float t = clamp((w - WATER_LOW) / (WATER_HIGH - WATER_LOW), 0.0, 1.0);
            water = t * t * (3.0 - 2.0 * t);
        }
    }
    float reflection = MAX_REFLECTION * exp(-max(0.0, -rowDeg) / REFLECTION_DEG);
    vec3 color = ground(ground0, shadeValue, forest, water, reflection);
    if (map.a > 0.0) color = blend(color, lit, map.a);
    return pack(blend(color, rgb(I[8]), haze));
}

// 本番は稜線の色だけを受け取り、同じ順序で返す。
uniform int ridgeCount;
void main() {
    int x = int(gl_GlobalInvocationID.x);
    if (ridgeCount > 0) {
        if (x >= ridgeCount) return;
        float code = F[FH + x];
        uint value = uint(-int(abs(code)));
        value = pack(roundc(rgbu(value) * F[5]));
        if (code < 0.0) value = pack(roundc(rgbu(value) * F[5]));
        P[x] = value;
        return;
    }
    int width = I[0];
    int height = I[1];
    if (x >= width) return;
    float topDeg = F[0];
    float degPerPx = F[1];
    float eyeM = F[2];
    float maxKm = F[3];

    float bearing = radians(F[7] + (float(x) + 0.5) * degPerPx);
    float se = sin(bearing);
    float ce = cos(bearing);
    // 下書きは列をたどってすぐに描く。
    for (int y = 0; y < height; y++) P[y * width + x] = 0u;
    int top = height;
    float maxAngle = -1.0e30;
    float lastVisibleKm = 0.0;
    float pendingY = -1.0;
    float pendingKm = 0.0;
    float previousKm = 0.0;
    float previousAngle = -1.0e30;
    float d = START_KM;
    while (d <= maxKm) {
        float raw = heightAt(d * se, d * ce);
        float g = (missing(raw) || raw < 0.0) ? 0.0 : raw;
        float dm = d * 1000.0;
        float drop = dm * dm / (2.0 * EARTH_RADIUS_M) * (1.0 - REFRACTION);
        float angle = degrees(atan(g - eyeM - drop, dm));
        if (angle >= maxAngle) {
            int row = int(floor(clamp((topDeg - angle) / degPerPx, -1.0, float(height) + 1.0)));
            if (top < height && pendingY < 0.0 && d - lastVisibleKm > max(RIDGE_MIN_KM, lastVisibleKm * RIDGE_RATIO)) {
                pendingY = (topDeg - maxAngle) / degPerPx;
                pendingKm = lastVisibleKm;
            }
            if (row < top) {
                int start = max(row, 0);
                if (pendingY >= 0.0) {
                    darkenRows(x, width, top, height, pendingY, false, pendingKm);
                    pendingY = -1.0;
                }
                for (int r = start; r < top; r++) {
                    P[r * width + x] = paintRow(r, se, ce, previousAngle, previousKm, angle, d);
                }
                top = start;
            }
            maxAngle = angle;
            lastVisibleKm = d;
            if (top == 0) break;
        }
        previousKm = d;
        previousAngle = angle;
        d += max(min(MIN_STEP_KM, d * NEAR_STEP_RATIO), d * STEP_RATIO);
    }
    if (top >= 1 && top < height) darkenRows(x, width, top, height, (topDeg - maxAngle) / degPerPx, true, lastVisibleKm);
}
""".trimStart()
    }
}
