// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI
import YamamukiCore

/// 山頂でない地点から見た 3D の、左下に出す地点の札。航空機の計器のように、緯度・経度・標高を英字の見出しで 3 段に並べる。
/// 山頂から見たときの札(`PanoramaPreviewOrigin`)と同じ稜線の飾り枠を使う。
/// 「眺望の地点」のような見出しが要るときだけ、`title` を渡すと上に小さく出す。
/// 動いているあいだに数字が変わっても幅や位置が揺れないよう、等幅の文字にする。
/// 横画面プレビューの、現在地から作った眺望と、空撮の動画(`DroneExport`)で使う。Android の PositionCaption と同じ。
struct PositionCaption: View {
    var title: String?
    let latitude: Double
    let longitude: Double
    /// 標高(m)。分からなければ出さない。
    let elevationM: Double?
    var textScale: CGFloat = 1

    var body: some View {
        VStack(alignment: .leading, spacing: 2 * textScale) {
            if let title {
                Text(title).tracking(1)
                    .font(.system(size: 11 * textScale, weight: .semibold))
            }
            row(Strings.text("panorama_position_latitude"), PositionText.latitude(latitude, degrees(latitude)),
                spoken: Strings.format(latitude >= 0 ? "detail_latitude_north" : "detail_latitude_south", degrees(latitude)))
            row(Strings.text("panorama_position_longitude"), PositionText.longitude(longitude, degrees(longitude)),
                spoken: Strings.format(longitude >= 0 ? "detail_longitude_east" : "detail_longitude_west", degrees(longitude)))
            if let elevationM {
                let value = groupedInteger(Int(elevationM.rounded()))
                row(Strings.text("panorama_position_altitude"), Strings.format("panorama_origin_elevation", value),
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
        // 段ごとに読み上げを差し替えるとまとめた要素が文字と扱われなくなるので、文字だと示す。
        .accessibilityAddTraits(.isStaticText)
    }

    /// 1 段。英字の見出しの幅をそろえ、値の左端を縦に並べる。読み上げは日本語の `spoken` にする。
    private func row(_ label: String, _ value: String, spoken: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 0) {
            PositionText.label(label, textScale: textScale)
                .frame(width: 27 * textScale, alignment: .leading)
            Text(value)
                .font(.system(size: 12 * textScale, weight: .medium, design: .monospaced))
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
    }

    /// 動いているときも読めるよう、速く変わる桁を省いて小数点以下 4 桁(約 10m)までにする。
    private func degrees(_ value: Double) -> String { degreeText(value, fractionDigits: 4) }
}

/// 3D の景色に重ねる緯度経度の、計器のような書き方。英字の見出しと等幅の数字にする。Android の positionLine と同じ。
enum PositionText {
    /// 英字の見出しの色。飾り枠の稜線の頂に合わせた、暗い帯の上で読める明るい橙。
    private static let labelColor = Color(hex: 0xFFB066)

    static func latitude(_ value: Double, _ degrees: String) -> String {
        Strings.format(value >= 0 ? "panorama_position_north" : "panorama_position_south", degrees)
    }

    static func longitude(_ value: Double, _ degrees: String) -> String {
        Strings.format(value >= 0 ? "panorama_position_east" : "panorama_position_west", degrees)
    }

    static func label(_ text: String, textScale: CGFloat) -> Text {
        Text(text).tracking(1)
            .font(.system(size: 8.5 * textScale, weight: .semibold, design: .monospaced))
            .foregroundColor(labelColor)
    }

    /// 山名の下に 1 行で出す緯度経度。折り返すときも見出しと数字が別の行に分かれないよう、改行しない空白でつなぐ。読み上げは日本語にする。
    static func line(latitude: Double, longitude: Double, textScale: CGFloat) -> some View {
        func value(_ text: String) -> Text {
            Text(text).font(.system(size: 11 * textScale, weight: .medium, design: .monospaced))
        }
        return (label(Strings.text("panorama_position_latitude"), textScale: textScale)
            + value("\u{00A0}" + Self.latitude(latitude, degreeText(latitude)) + "  ")
            + label(Strings.text("panorama_position_longitude"), textScale: textScale)
            + value("\u{00A0}" + Self.longitude(longitude, degreeText(longitude))))
            .accessibilityLabel(coordinateLabel(latitude: latitude, longitude: longitude, separator: "　"))
    }
}
