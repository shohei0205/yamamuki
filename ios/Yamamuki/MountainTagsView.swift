// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI

/// 山のタグ(「日本百名山」など)の札。幅に収まらなければ折り返す。タグが無ければ何も出さない。Android と同じ。
struct MountainTagsView: View {
    let tags: [String]

    var body: some View {
        if !tags.isEmpty {
            if #available(iOS 16, *) {
                WrappingLayout(spacing: 6) { chips }
            } else {
                // iOS 15 には独自の並べ方(Layout)がないので、1 行に 1 つずつ並べる。
                VStack(alignment: .leading, spacing: 6) { chips }
            }
        }
    }

    private var chips: some View {
        ForEach(tags, id: \.self) { tag in
            Text(tag)
                .font(.caption)
                .foregroundStyle(Color.primary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(Color.accentColor.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
        }
    }
}

/// 左から順に並べ、幅に収まらなくなったら次の行へ折り返す。1 つで幅を超えるものは、幅いっぱいまで縮めて置く。
@available(iOS 16, *)
private struct WrappingLayout: Layout {
    let spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let frames = frames(width: proposal.width ?? .infinity, subviews: subviews)
        return CGSize(width: frames.map(\.maxX).max() ?? 0, height: frames.map(\.maxY).max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        // 幅は大きさを決めたときと同じ値で計算する。bounds の幅は端数の分だけ狭いことがあり、行の分かれ方が変わりうる。
        for (subview, frame) in zip(subviews, frames(width: proposal.width ?? .infinity, subviews: subviews)) {
            subview.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
    }

    private func frames(width: CGFloat, subviews: Subviews) -> [CGRect] {
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0
        return subviews.map { subview in
            var size = subview.sizeThatFits(.unspecified)
            if size.width > width { size = subview.sizeThatFits(ProposedViewSize(width: width, height: nil)) }
            if x > 0, x + size.width > width {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            defer {
                x += size.width + spacing
                rowHeight = max(rowHeight, size.height)
            }
            return CGRect(origin: CGPoint(x: x, y: y), size: size)
        }
    }
}
