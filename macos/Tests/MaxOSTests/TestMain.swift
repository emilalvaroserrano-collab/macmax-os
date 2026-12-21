import Foundation

@main
struct MaxOSTestRunner {
    static func main() async {
        var passed = 0
        var failed = 0
        let started = Date()
        print("Running \(TestCatalog.all.count) Max OS contract tests")
        for test in TestCatalog.all {
            let recorder = TestRecorder()
            let testStarted = Date()
            do {
                try await test.body(recorder)
            } catch {
                recorder.fail("Test threw an error: \(error)")
            }
            let failures = recorder.failureMessages
            let elapsed = String(format: "%.3fs", Date().timeIntervalSince(testStarted))
            if failures.isEmpty {
                passed += 1
                print("PASS \(test.name) (\(elapsed))")
            } else {
                failed += 1
                print("FAIL \(test.name) (\(elapsed))")
                for failure in failures {
                    print("     \(failure)")
                }
            }
        }
        let totalElapsed = String(format: "%.3fs", Date().timeIntervalSince(started))
        print("")
        print("RESULT: \(passed) passed, \(failed) failed, \(TestCatalog.all.count) total in \(totalElapsed)")
        if failed > 0 {
            exit(1)
        }
    }
}
