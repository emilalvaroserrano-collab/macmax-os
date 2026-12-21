import AgentCore
import Foundation
import MacTools

enum HighlightTests {
    static let tests: [TestDefinition] = [
        TestDefinition(name: "HighlightTests.paddedRectExpandsTarget") { recorder in
            let geometry = HighlightGeometry(
                targetRect: DesktopRect(x: 100, y: 100, width: 200, height: 20),
                label: "Save",
                padding: 6
            )
            recorder.equal(geometry.paddedRect, DesktopRect(x: 94, y: 94, width: 212, height: 32), "padding expands each side")
            recorder.equal(geometry.label, "Save", "label is preserved")
        },

        TestDefinition(name: "HighlightTests.zeroPaddingKeepsRect") { recorder in
            let rect = DesktopRect(x: -50, y: 12, width: 10, height: 10)
            let geometry = HighlightGeometry(targetRect: rect, label: "", padding: 0)
            recorder.equal(geometry.paddedRect, rect, "zero padding keeps the rect, including negative origin")
        },

        TestDefinition(name: "HighlightTests.stylesDistinguishOutlineOnly") { recorder in
            recorder.check(HighlightStyle.outlineOnly != HighlightStyle.full, "outline-only differs from full")
            recorder.equal(HighlightStyle.outlineOnly, .outlineOnly, "outline style is stable")
        },
    ]
}
