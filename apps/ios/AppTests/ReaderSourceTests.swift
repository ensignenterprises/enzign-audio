@testable import EnzignArchive
import EnzignCore
import UIKit
import XCTest

final class ReaderSourceTests: XCTestCase {
    @MainActor
    func testPDFTextUsesPageOrder() async throws {
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 320, height: 480))
        let data = renderer.pdfData { context in
            for text in ["One", "Two"] {
                context.beginPage()
                (text as NSString).draw(at: CGPoint(x: 20, y: 20), withAttributes: [.font: UIFont.systemFont(ofSize: 18)])
            }
        }
        let text = try await ReaderSource.extract(data, format: "PDF")
        XCTAssertEqual(try readBookText(text).split(whereSeparator: \.isWhitespace), ["One", "Two"])
    }

    func testCorruptPDFRejected() async {
        do {
            _ = try await ReaderSource.extract(Data("not a PDF".utf8), format: "pdf")
            XCTFail("Invalid PDF accepted")
        } catch {
            XCTAssertEqual(error as? ReaderImportError, .invalidText)
        }
    }
}
