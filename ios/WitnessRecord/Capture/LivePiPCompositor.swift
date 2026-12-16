import CoreImage
import CoreVideo

/// Witness Realtime: builds the single live frame when both cameras record —
/// the back camera scaled to the stream size with the front camera as a small
/// inset in the top-right corner.
///
/// It renders straight at the stream's size (720p), so this one GPU pass
/// replaces the encoder's own downscale instead of adding to it. Same
/// colour-safe Core Image setup and output-pool pattern as `FrameCropper`.
final class LivePiPCompositor {
    let width: Int
    let height: Int

    private let context = CIContext(options: [
        .workingColorSpace: NSNull(),
        .outputColorSpace: NSNull(),
    ])
    private var pool: CVPixelBufferPool?
    private var poolFormat = OSType(0)

    /// Inset width as a share of the shorter side of the frame.
    private let insetShare: CGFloat = 0.30
    private let margin: CGFloat = 16
    private let border: CGFloat = 3

    init(width: Int, height: Int) {
        self.width = width
        self.height = height
    }

    /// nil on any failure, so the caller can send the plain back frame.
    func compose(back: CVPixelBuffer, front: CVPixelBuffer?) -> CVPixelBuffer? {
        let format = CVPixelBufferGetPixelFormatType(back)
        if pool == nil || poolFormat != format {
            let attributes: [String: Any] = [
                kCVPixelBufferPixelFormatTypeKey as String: format,
                kCVPixelBufferWidthKey as String: width,
                kCVPixelBufferHeightKey as String: height,
                kCVPixelBufferIOSurfacePropertiesKey as String: [:],
            ]
            var created: CVPixelBufferPool?
            CVPixelBufferPoolCreate(nil, nil, attributes as CFDictionary, &created)
            pool = created
            poolFormat = format
        }
        guard let pool else { return nil }
        var output: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &output)
        guard let output else { return nil }

        let canvas = CGRect(x: 0, y: 0, width: width, height: height)
        var image = Self.fill(CIImage(cvPixelBuffer: back), into: canvas)

        if let front {
            let frontImage = CIImage(cvPixelBuffer: front)
            let fw = frontImage.extent.width, fh = frontImage.extent.height
            if fw > 0, fh > 0 {
                let insetW = (min(canvas.width, canvas.height) * insetShare).rounded()
                let insetH = (insetW * fh / fw).rounded()
                // Core Image's origin is bottom-left: top-right corner means
                // high x and high y.
                let rect = CGRect(x: canvas.width - margin - insetW,
                                  y: canvas.height - margin - insetH,
                                  width: insetW, height: insetH)
                let frame = CIImage(color: CIColor(red: 1, green: 1, blue: 1, alpha: 0.9))
                    .cropped(to: rect.insetBy(dx: -border, dy: -border))
                image = Self.fill(frontImage, into: rect)
                    .composited(over: frame)
                    .composited(over: image)
            }
        }
        context.render(image.cropped(to: canvas), to: output)
        return output
    }

    /// Scales `image` to cover `rect` (aspect fill), centred, cropped to it.
    private static func fill(_ image: CIImage, into rect: CGRect) -> CIImage {
        let e = image.extent
        guard e.width > 0, e.height > 0 else { return image }
        let scale = max(rect.width / e.width, rect.height / e.height)
        let scaled = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let s = scaled.extent
        let dx = rect.midX - s.midX, dy = rect.midY - s.midY
        return scaled.transformed(by: CGAffineTransform(translationX: dx, y: dy)).cropped(to: rect)
    }
}
