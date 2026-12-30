// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI
import YamamukiCore

/// 山頂でない地点から見た 3D の、左下に出す地点の札。航空機の計器のように、緯度・経度・標高を英字の見出しで 3 段に並べる。
/// 山頂から見たときの札(`PanoramaPreviewOrigin`)と同じ稜線の飾り枠を使う。
/// 「現在地」のような見出しが要るときだけ、`title` を渡すと上に小さく出す。
/// 動いているあいだに数字が変わっても幅や位置が揺れないよう、等幅の文字にする。
/// 今は空撮の動画(`DroneExport`)だけで使う。横画面プレビューの「現在地」にもそのまま使えるよう、書き出しの仕組みには頼らない。
struct PositionCaption: View {
    /// 英字の見出しの色。飾り枠の稜線の頂に合わせた、暗い帯の上で読める明るい橙。
    private static let labelColor = Color(hex: 0xFFB066)

    var title: String?
    let latitude: Double
    let longitude: Double
    /// 標高(m)。分からなければ出さない。
    let elevationM: Double?
    /// 緯度経度の小数点以下の桁数。動いているときは、読めない速さで変わる桁を省く。
    var fractionDigits = 5
    var textScale: CGFloat = 1

    var body: some View {
        VStack(alignment: .leading, spacing: 2 * textScale) {
            if let title {
                Text(title).tracking(1)
                    .font(.system(size: 11 * textScale, weight: .semibold))
            }
            row("LAT", degrees(latitude) + (latitude >= 0 ? "N" : "S"),
                spoken: Strings.format(latitude >= 0 ? "detail_latitude_north" : "detail_latitude_south", degrees(latitude)))
            row("LON", degrees(longitude) + (longitude >= 0 ? "E" : "W"),
                spoken: Strings.format(longitude >= 0 ? "detail_longitude_east" : "detail_longitude_west", degrees(longitude)))
            if let elevationM {
                let value = groupedInteger(Int(elevationM.rounded()))
                row("ALT", Strings.format("panorama_origin_elevation", value),
                    spoken: Strings.format("dial_altitude", value).trimmingCharacters(in: .whitespaces))
            }
        }
        .lineLimit(1)
        .fixedSize()
        .foregroundStyle(.white)
        .padding(EdgeInsets(top: PreviewOriginFrame.ridgeHeight + 6, leading: 13, bottom: 7, trailing: 8))
        .background(PreviewOriginFrame(ridgeOffset: -56).padding(.trailing, -PreviewOriginFrame.tail).padding(.top, -2))
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
    }

    /// 1 段。英字の見出しの幅をそろえ、値の左端を縦に並べる。読み上げは日本語の `spoken` にする。
    private func row(_ label: String, _ value: String, spoken: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 0) {
            Text(label).tracking(1)
                .font(.system(size: 8.5 * textScale, weight: .semibold, design: .monospaced))
                .foregroundStyle(Self.labelColor)
                .frame(width: 27 * textScale, alignment: .leading)
            Text(value)
                .font(.system(size: 12 * textScale, weight: .medium, design: .monospaced))
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
    }

    private func degrees(_ value: Double) -> String { String(format: "%.\(fractionDigits)f°", abs(value)) }
}
