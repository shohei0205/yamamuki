// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import ImageIO
import Photos
import UIKit
import UniformTypeIdentifiers
import YamamukiCore

/// 撮影した眺望を、撮影の情報(EXIF)付きの JPEG で端末の写真に保存する。Android の PanoramaPhotoStore と同じ項目を書く。
enum PanoramaPhoto {
    /// 画像に記録する撮影の情報。`headingDeg` は画面の中央の方角(真北が 0°、時計回り)、`elevationM` は地点の地面の標高。
    struct Info {
        let latitude: Double
        let longitude: Double
        let elevationM: Double
        let headingDeg: Double
        let takenAt: Date
    }

    enum SaveError: Error {
        /// 写真への追加を許可されていない。
        case denied
        case encoding
    }

    /// 透かしの一辺・角の丸み(pt)と、不透明度。Android と同じ。
    private static let watermarkSize: CGFloat = 28
    private static let watermarkCorner: CGFloat = 6
    private static let watermarkAlpha: CGFloat = 0.6

    /// 今の画面を写し取り、山むきで作った画像と分かるよう、右上に半透明のアプリのアイコンを重ねる。
    /// `margin` は、画面の端の余白(カメラの切り欠きなど)から透かしまでの間。画面が無ければ nil。
    @MainActor static func snapshot(margin: CGFloat) -> UIImage? {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        guard let window = windows.first(where: \.isKeyWindow) ?? windows.first else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = window.screen.scale
        format.opaque = true
        format.preferredRange = .standard
        var drawn = false
        let image = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { context in
            drawn = window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
            let box = CGRect(x: window.bounds.maxX - window.safeAreaInsets.right - margin - watermarkSize,
                             y: window.safeAreaInsets.top + margin, width: watermarkSize, height: watermarkSize)
            context.cgContext.interpolationQuality = .high
            UIBezierPath(roundedRect: box, cornerRadius: watermarkCorner).addClip()
            UIImage(named: "Watermark")?.draw(in: box, blendMode: .normal, alpha: watermarkAlpha)
        }
        return drawn ? image : nil
    }

    /// 端末の写真に追加する。初めてのときは OS が許可を聞く。
    static func save(_ image: UIImage, info: Info) async throws {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else { throw SaveError.denied }
        let data = try await Task.detached(priority: .userInitiated) { try jpeg(image, info: info) }.value
        let name = "yamamuki-\(formatter("yyyyMMdd-HHmmss-SSS").string(from: info.takenAt)).jpg"
        try await PHPhotoLibrary.shared().performChanges {
            let options = PHAssetResourceCreationOptions()
            options.originalFilename = name
            options.uniformTypeIdentifier = UTType.jpeg.identifier
            PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: options)
        }
    }

    private static func jpeg(_ image: UIImage, info: Info) throws -> Data {
        let data = NSMutableData()
        guard let cgImage = image.cgImage,
              let destination = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { throw SaveError.encoding }
        let time = formatter("yyyy:MM:dd HH:mm:ss").string(from: info.takenAt)
        let offset = formatter("xxx").string(from: info.takenAt)
        let properties: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: 0.95,
            kCGImagePropertyGPSDictionary: [
                kCGImagePropertyGPSLatitude: abs(info.latitude),
                kCGImagePropertyGPSLatitudeRef: info.latitude >= 0 ? "N" : "S",
                kCGImagePropertyGPSLongitude: abs(info.longitude),
                kCGImagePropertyGPSLongitudeRef: info.longitude >= 0 ? "E" : "W",
                kCGImagePropertyGPSAltitude: abs(info.elevationM),
                kCGImagePropertyGPSAltitudeRef: info.elevationM >= 0 ? 0 : 1,
                kCGImagePropertyGPSImgDirection: Heading.photoDirection(info.headingDeg),
                kCGImagePropertyGPSImgDirectionRef: "T",
            ] as [CFString: Any],
            kCGImagePropertyExifDictionary: [
                kCGImagePropertyExifDateTimeOriginal: time,
                kCGImagePropertyExifDateTimeDigitized: time,
                kCGImagePropertyExifOffsetTimeOriginal: offset,
                kCGImagePropertyExifOffsetTimeDigitized: offset,
            ] as [CFString: Any],
        ]
        CGImageDestinationAddImage(destination, cgImage, properties as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { throw SaveError.encoding }
        return data as Data
    }

    /// 端末の暦(和暦など)や言語によらず、西暦の数字で書く。
    private static func formatter(_ format: String) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.dateFormat = format
        return formatter
    }
}
