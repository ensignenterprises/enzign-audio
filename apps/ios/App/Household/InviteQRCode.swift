import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation
import SwiftUI

/** One integer number of screen pixels per QR module, with a four-module quiet zone. */
struct InviteQRCode: View, Equatable {
    let link: String
    @Environment(\.displayScale) private var displayScale

    private static let context = CIContext()

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.link == rhs.link }

    var body: some View {
        if let code = image() {
            let module = max(1, (240 * displayScale / CGFloat(code.width + 8)).rounded(.down)) / displayScale
            Image(code, scale: displayScale, label: Text("Pairing QR code"))
                .interpolation(.none)
                .resizable()
                .frame(width: CGFloat(code.width) * module, height: CGFloat(code.height) * module)
                .padding(4 * module)
                .background(.white)
        }
    }

    private func image() -> CGImage? {
        let generator = CIFilter.qrCodeGenerator()
        generator.message = Data(link.utf8)
        generator.correctionLevel = "M"
        guard let output = generator.outputImage else { return nil }
        return Self.context.createCGImage(output, from: output.extent)
    }
}
