// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#include <metal_stdlib>
using namespace metal;

struct PanoramaVertex {
    float4 position [[position]];
    float2 uv;
};

vertex PanoramaVertex panoramaQuad(uint id [[vertex_id]], constant float4 &bounds [[buffer(0)]]) {
    float2 uv = float2(id & 1u, id >> 1u);
    return {float4(mix(bounds.xy, bounds.zw, uv), 0, 1), uv};
}

constexpr sampler linearSampler(coord::normalized, address::clamp_to_edge, filter::linear);

// 地形は透明な空も含めて上書きし、稜線だけをアルファ合成する。
fragment float4 panoramaTile(PanoramaVertex in [[stage_in]], texture2d<float> tile [[texture(0)]],
                             constant float2 &options [[buffer(0)]]) {
    float2 uv = float2(in.uv.x, max(in.uv.y, options.y));
    return tile.sample(linearSampler, uv) * options.x;
}

struct Projection {
    float4 camera;  // 画面の中央、地平線、焦点距離、縦の倍率
    float4 source;  // 正距円筒画像の地平線、ラジアンあたりの画素数、地面の下端、足もとのぼかし幅
    float4 foot;
    float4 tint;
};

// 出力画素から方位と仰角を求め、正距円筒のテクスチャを直接参照する。
fragment float4 panoramaProject(PanoramaVertex in [[stage_in]], texture2d<float> terrain [[texture(0)]],
                                constant Projection &p [[buffer(0)]]) {
    float2 d = in.position.xy - p.camera.xy;
    float az = atan(d.x / p.camera.z);
    float el = atan(d.y / (length(float2(p.camera.z, d.x)) * p.camera.w));
    float2 pos = float2(p.camera.x, p.source.x) + float2(az, el * p.camera.w) * p.source.y;
    float2 size = float2(terrain.get_width(), terrain.get_height());
    float4 color = terrain.sample(linearSampler, pos / size);
    color = mix(color, p.foot, saturate((pos.y - p.source.z) / p.source.w));
    color.rgb = mix(color.rgb, p.tint.rgb * color.a, p.tint.a);
    return color;
}
