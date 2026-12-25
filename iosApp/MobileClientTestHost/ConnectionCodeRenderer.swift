import CoreImage
import ImageIO
import UniformTypeIdentifiers

/// Serialize image work off the main actor. Never retain a server, a link or a rendered code here.
actor ConnectionCodeRenderer {
    static let shared = ConnectionCodeRenderer()
    private lazy var context = CIContext(options: [.cacheIntermediates: false])

    func image(for link: String) -> CGImage? {
        guard !Task.isCancelled, link.utf8.count <= 2953,
              let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(link.utf8), forKey: "inputMessage")
        filter.setValue("L", forKey: "inputCorrectionLevel")
        guard let code = filter.outputImage else { return nil }

        // Core Image includes one white module. Add the remaining three, in module coordinates.
        let extent = code.extent.insetBy(dx: -3, dy: -3)
        let background = CIImage(color: .white).cropped(to: extent)
        return context.createCGImage(code.composited(over: background), from: extent)
    }

    /// Magnify the displayed modules by an integer. Both destinations receive
    /// the same PNG, with no view capture, address text, metadata or temp file.
    func png(for image: CGImage) -> Data? {
        guard !Task.isCancelled, image.width == image.height,
              (1...1024).contains(image.width) else { return nil }
        let side = image.width * (1024 / image.width)
        guard let canvas = CGContext(data: nil, width: side, height: side, bitsPerComponent: 8,
                                     bytesPerRow: 0, space: CGColorSpaceCreateDeviceGray(),
                                     bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        canvas.interpolationQuality = .none
        canvas.setShouldAntialias(false)
        canvas.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
        let data = NSMutableData()
        guard !Task.isCancelled, let result = canvas.makeImage(),
              let sink = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil)
        else { return nil }
        CGImageDestinationAddImage(sink, result, nil)
        guard CGImageDestinationFinalize(sink) else { return nil }
        return data as Data
    }
}
