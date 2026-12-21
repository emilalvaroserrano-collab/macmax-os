import AppKit
import MacTools

// Top-level code starts on the main thread, which is the main actor for AppKit.
MainActor.assumeIsolated {
    let application = NSApplication.shared
    let appDelegate = AppDelegate()
    application.delegate = appDelegate
    application.setActivationPolicy(.accessory)
    application.run()
}
