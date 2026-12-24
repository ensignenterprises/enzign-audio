import EnzignCore
import XCTest

final class LicenseDocumentTests: XCTestCase {
    func testJoinsWrappedLinesAndKeepsListsAndHeadingsApart() {
        let text = """
            MIT License

            Permission is hereby granted, free of charge, to any person obtaining a copy
            of this software and associated documentation files, to deal in the Software
            without restriction.

              * Redistributions of source code must retain the above copyright notice, this
                list of conditions.
              * Neither the name of the project may be used to endorse products derived from
                it.

            """
        XCTAssertEqual(LicenseDocument.paragraphs(text.replacingOccurrences(of: "\n", with: "\r\n")), [
            "MIT License",
            "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and "
                + "associated documentation files, to deal in the Software without restriction.",
            "* Redistributions of source code must retain the above copyright notice, this list of conditions.\n"
                + "* Neither the name of the project may be used to endorse products derived from it.",
        ])
    }

    func testKeepsShortLinesSuchAsModuleNamesOnTheirOwn() {
        XCTAssertEqual(LicenseDocument.paragraphs("github.com/a/b\ngithub.com/c/d\n\n\n"), ["github.com/a/b\ngithub.com/c/d"])
    }
}
