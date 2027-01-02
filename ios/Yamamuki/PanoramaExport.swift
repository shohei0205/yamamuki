// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if PROMO_EXPORT
import AVFoundation
import SwiftUI
import YamamukiCore

/// 3D の横画面プレビューを、山頂ごとに一定の速さで回した動画に書き出す仕組み。
/// 動画の素材を作るときだけ使うので、ビルド条件 `PROMO_EXPORT` を付けたときだけコンパイルし、配布版にもふだんの開発版にも入れない。
/// 画面を録画するとコマが飛び、解像度も端末の画面で決まるので、1 コマずつ 4K で描いて書き出す。
/// `ios/scripts/export-panorama.sh` が、この条件を付けてビルドし、次の起動時の引数を付けて起動する。
/// - `-panoramaExport <一覧>`: 1 行に 1 つ、`ファイル名・山名・始めの方位・秒数・角度・緯度・経度・日時・終わりの日時` をタブで区切ったもの。
///   緯度と経度、日時は空でもよい。日時は日本時間で `2026-11-09T21:50` のように書く
/// - `-panoramaExportStars <星表>`: 日時を指定した動画の夜空に描く星(`StarSky`)
/// - `-panoramaExportDir <フォルダ>`・`-panoramaExportFps <毎秒のコマ数>`
/// - `-panoramaExportSurface <地図>`: 地面に貼る地理院タイル(`OnlineSurface`)。無ければ地表データの色で塗る
@available(iOS 16, *)
@MainActor enum PanoramaExport {
    /// 描く大きさ(pt)と倍率。3840 × 2160 になる。
    static let size = CGSize(width: 768, height: 432)
    static let scale = 5.0

    struct Job {
        let file: String
        let name: String
        let heading: Double
        let seconds: Double
        /// 回す角度。負なら左回り。
        let degrees: Double
        let coordinate: (latitude: Double, longitude: Double)?
        /// この日時の時間帯の色と、実際の星空で描く。nil なら、アプリの設定の時間帯と飾りの星で描く。
        let start: Date?
        /// 動画の終わりの日時。nil なら時間を進めない。
        let end: Date?

        init?(line: String) {
            let f = line.components(separatedBy: "\t")
            guard f.count == 9, let heading = Double(f[2]), let seconds = Double(f[3]), seconds > 0, let degrees = Double(f[4]) else { return nil }
            file = f[0]
            name = f[1]
            self.heading = heading
            self.seconds = seconds
            self.degrees = degrees
            if let lat = Double(f[5]), let lon = Double(f[6]) { coordinate = (lat, lon) } else { coordinate = nil }
            start = Self.dateFormat.date(from: f[7])
            end = Self.dateFormat.date(from: f[8])
            // 2 月 30 日のように、無い日時は読めない。
            guard f[7].isEmpty || start != nil, f[8].isEmpty || end != nil else { return nil }
        }

        private static let dateFormat: DateFormatter = {
            let format = DateFormatter()
            format.locale = Locale(identifier: "en_US_POSIX")
            format.calendar = Calendar(identifier: .gregorian)
            format.timeZone = TimeZone(secondsFromGMT: 9 * 3600)
            format.dateFormat = "yyyy-MM-dd'T'HH:mm"
            format.isLenient = false
            return format
        }()

        func heading(at progress: Double) -> Double { Heading.normalize(heading + degrees * progress) }

        /// 動画の割合 `progress` での日時。
        func date(at progress: Double) -> Date? {
            guard let start, let end else { return start }
            return start.addingTimeInterval(end.timeIntervalSince(start) * progress)
        }
    }

    static var isRequested: Bool { UserDefaults.standard.string(forKey: "panoramaExport") != nil }
    private static var started = false

    /// 地面に貼る地図。
    static var surface: OnlineSurface? { UserDefaults.standard.string(forKey: "panoramaExportSurface").flatMap(OnlineSurface.init) }

    /// 起動時の引数で渡された星表を読む。
    static func starSky() throws -> StarSky {
        guard let path = UserDefaults.standard.string(forKey: "panoramaExportStars"),
              let csv = try? String(contentsOfFile: path, encoding: .utf8), let sky = StarSky(csv: csv) else {
            throw Failure(description: "星表を読めません") // 文言チェック対象外
        }
        return sky
    }

    /// 写真を貼ったときに添える出典。遠くにはズーム 9〜13 の衛星画像を使うので、国土地理院が求めるデータソースも書く。
    /// https://maps.gsi.go.jp/development/ichiran.html
    static let photoAttribution = "地理院タイル（全国最新写真・標高タイル）を加工" // 文言チェック対象外
    static let photoSources = "データソース：Landsat8画像（GSI,TSIC,GEO Grid/AIST）, Landsat8画像（courtesy of the U.S. Geological Survey）, 海底地形（GEBCO）" // 文言チェック対象外

    /// 動画の素材に入れる出典。画面より小さく、下地を敷かずに出す。小さくても読めるよう、影を付ける。
    struct Credit: View {
        /// 地面に貼った地図。
        let surface: OnlineSurface?
        /// 地表データの色で地面を塗ったか。
        let withCover: Bool
        /// 山データの出典。
        let peaks: String

        var body: some View {
            VStack(alignment: .trailing, spacing: 1) {
                if surface == .gsiPhoto {
                    Text(photoAttribution + "　" + peaks)
                    Text(photoSources)
                } else {
                    Text(Strings.text(withCover ? "surface_attribution" : "terrain_attribution") + "　" + peaks)
                }
            }
            .font(.system(size: 5.5, weight: .medium))
            .foregroundStyle(.white)
            .shadow(color: .black.opacity(0.7), radius: 1)
            .fixedSize()
        }
    }

    /// 一覧を順に書き出し、終わったらアプリを終える。
    static func run(_ export: (Job, URL, Int) async throws -> Void) async {
        guard !started, let list = UserDefaults.standard.string(forKey: "panoramaExport"),
              let dir = UserDefaults.standard.string(forKey: "panoramaExportDir") else { return }
        started = true
        let fps = max(1, UserDefaults.standard.integer(forKey: "panoramaExportFps"))
        let folder = URL(fileURLWithPath: dir)
        let lines = ((try? String(contentsOfFile: list, encoding: .utf8)) ?? "").split(separator: "\n").map(String.init)
        for (i, line) in lines.enumerated() {
            guard let job = Job(line: line) else {
                log("読めない行です: \(line)") // 文言チェック対象外
                continue
            }
            log("\(i + 1)/\(lines.count): \(job.name)")
            do {
                // 途中でやめた動画と見分けられるよう、書き終えてから名前を変える。
                let part = folder.appendingPathComponent("書きかけ-" + job.file) // 文言チェック対象外
                try await export(job, part, fps)
                try FileManager.default.moveItem(at: part, to: folder.appendingPathComponent(job.file))
            } catch {
                log("\(job.name) を書き出せませんでした: \(error)") // 文言チェック対象外
            }
        }
        exit(0)
    }

    static func log(_ message: String) {
        print("[書き出し] \(message)") // 文言チェック対象外
        fflush(stdout)
    }

    struct Failure: Error, CustomStringConvertible {
        let description: String
    }

    /// 1 コマずつ描いた画面を動画のファイルに書く。
    @MainActor final class Movie {
        private let writer: AVAssetWriter
        private let input: AVAssetWriterInput
        private let adaptor: AVAssetWriterInputPixelBufferAdaptor
        private let fps: Int
        private var count = 0

        init(url: URL, fps: Int) throws {
            self.fps = fps
            // 前に途中でやめた書きかけがあれば、書き直す。
            if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
            let width = Int(size.width * scale), height = Int(size.height * scale)
            writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
            input = AVAssetWriterInput(mediaType: .video, outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.hevc, AVVideoWidthKey: width, AVVideoHeightKey: height,
                AVVideoCompressionPropertiesKey: [AVVideoQualityKey: 0.95],
                AVVideoColorPropertiesKey: [
                    AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2,
                    AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                    AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2,
                ],
            ])
            adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey as String: width, kCVPixelBufferHeightKey as String: height,
            ])
            writer.add(input)
            guard writer.startWriting() else { throw Failure(description: "動画を書き始められません: \(String(describing: writer.error))") } // 文言チェック対象外
            writer.startSession(atSourceTime: .zero)
        }

        /// `record` が false のコマは、描くだけで動画に入れない。
        func append(_ view: some View, record: Bool = true) async throws {
            var created: CVPixelBuffer?
            guard let pool = adaptor.pixelBufferPool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &created) == kCVReturnSuccess,
                  let buffer = created else { throw Failure(description: "画像の領域を作れません") } // 文言チェック対象外
            CVPixelBufferLockBaseAddress(buffer, [])
            let context = CGContext(
                data: CVPixelBufferGetBaseAddress(buffer), width: CVPixelBufferGetWidth(buffer),
                height: CVPixelBufferGetHeight(buffer), bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer),
                space: CGColorSpace(name: CGColorSpace.sRGB)!,
                bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)
            let renderer = ImageRenderer(
                content: view.frame(width: size.width, height: size.height).clipped().environment(\.colorScheme, .light))
            // 稜線は画面の倍率(displayScale)の細かさで描くので、4K の倍率を伝える。既定の 1 のままだと、引き伸ばされてギザギザになる。
            renderer.scale = scale
            renderer.render(rasterizationScale: scale) { _, draw in
                guard let context else { return }
                context.scaleBy(x: scale, y: scale)
                draw(context)
            }
            CVPixelBufferUnlockBaseAddress(buffer, [])
            guard record else { return }
            while !input.isReadyForMoreMediaData, writer.status == .writing {
                try await Task.sleep(nanoseconds: 2_000_000)
            }
            guard adaptor.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(count), timescale: CMTimeScale(fps))) else {
                throw Failure(description: "動画に書けません: \(String(describing: writer.error))") // 文言チェック対象外
            }
            count += 1
        }

        func finish() async throws {
            input.markAsFinished()
            writer.endSession(atSourceTime: CMTime(value: CMTimeValue(count), timescale: CMTimeScale(fps)))
            await writer.finishWriting()
            guard writer.status == .completed else { throw Failure(description: "動画を書き終えられません: \(String(describing: writer.error))") } // 文言チェック対象外
        }
    }
}
#endif
