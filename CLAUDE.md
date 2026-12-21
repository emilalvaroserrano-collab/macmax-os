# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Max OS (`com.maxos.app`) is an Android voice agent that operates the phone through accessibility, with Gemini Live 1 (BidiGenerateContent WebSocket) as the voice model. Single Gradle module `:app`, pure Kotlin + Jetpack Compose. Sources are under `app/src/main/kotlin/com/maxos/app/` (not `java/`); tests mirror that under `app/src/test/kotlin/`.

`AGENTS.md` (read it too) holds the detailed per-component notes and invariants. `TODO.md` is the authoritative spec and roadmap (§1 wire format, §4 tools, §5 coworkers/safety, §6 system instruction, §7 milestones, §8 open questions); tick its checkboxes as milestone work lands. `README.md` covers the user-facing feature set, Termux/OpenCode gateway setup and the debug broadcast hooks.

## Commands

```sh
# Full verification, in CI order (CI: Temurin JDK 21, platforms;android-37.2)
./gradlew :app:ktlintCheck :app:detekt :app:lintDebug :app:testDebugUnitTest :app:assembleDebug

./gradlew :app:testDebugUnitTest --tests "com.maxos.app.core.CaptionerTest"                  # one class
./gradlew :app:testDebugUnitTest --tests "com.maxos.app.core.CaptionerTest.pauseStartsNewRow" # one method
./gradlew :app:ktlintFormat          # auto-fix style
./gradlew :app:assembleStaging       # release code + debug hooks, installs as com.maxos.app.staging (tests R8 output)
scripts/build-release.sh             # signed APKs into dist/; needs the key outside the repo (see README)
node --test app/src/test/js/*.test.mjs   # Studio renderer logic (also in CI)
STUDIO_UPDATE_GOLDEN=1 ./gradlew :app:testDebugUnitTest --tests "com.maxos.app.studio.OfficeWritersTest"  # regenerate OOXML golden files, then review the diff
scripts/build-studio3d.sh            # rebuild the bundled three.js subset (needs npm)
```

- ktlint and detekt are plain CLI configurations declared in `app/build.gradle.kts`, not Gradle plugins. ktlint style: `.editorconfig` (`android_studio`, no max line length). detekt: `config/detekt.yml` holds only deviations from the defaults and runs over `app/src/main`.
- Dependencies go in `gradle/libs.versions.toml`. `local.properties` (SDK path) is gitignored. Daemon JVM is pinned to Java 25 (`gradle/gradle-daemon-jvm.properties`, auto-provisioned); the build itself needs JDK 21 and Android platform 37.2.
- Bump `versionCode` (and `versionName`) in `app/build.gradle.kts` for every release. `-Pabi=arm64-v8a` builds a smaller single-ABI APK; `-PtermuxApkSha256=<hash>` pins the Termux APK checksum (empty disables APK installs).
- No `androidTest` suite. Device behavior is driven manually or via the debug `ToolReceiver` broadcast (`adb shell am broadcast -n com.maxos.app/.debug.ToolReceiver --es tool <name> --es args <base64 json>`, then `adb logcat -s MaxTool`). It lives in `src/debug` and is compiled into `debug` and `staging` only, never `release`.

## Architecture (the parts that span files)

**Session pipeline.** `service/MaxOsForegroundService` owns session lifetime and mirrors state into `core/AgentStateHolder` for the Compose UI. `live/SessionManager` connects `AudioIO` (`audio/AudioEngine`) ↔ `LiveBackend` (`Live1BidiBackend`, wire shapes in `live/WireCodec`) ↔ tools. Transport details stay behind `LiveBackend` so the model can be swapped. Real captured frames are in `docs/wire/`; `WireCodecTest.capturedFramesParse` parses them, so check shapes there before changing the codec.

**Tool path.** Every model tool call goes `AgentTools` → `ToolRouter` → (`SafetyGuard` verdict) → `PhoneController`/skill/coworker. `AgentTools` refuses everything except `end_session` while the accessibility service is down. `ToolRouter` single-flights actuating tools (`ACTUATING`) and blocks direct actuation while the Operator (`coworkers/Operator`, `TaskRunner`) is running. **`agent/ToolDeclarations.kt` is the exact JSON schema sent to the model and must stay in sync with the `ToolRouter` branches**; adding a tool means touching both, `ACTUATING` if it acts, and the safety rules/tests if it can press, send or pay.

**Safety is deterministic code, not prompt text.** `SafetyGuard` evaluates `res/raw/safety_rules.json` (block beats hold). Each rule id needs its own test in `SafetyRulesTest`. `ConfirmationBroker` is the security boundary: a held action passes only if the app's own recent user transcript contains an explicit yes (never trust model-supplied `user_words`); payments additionally need the on-screen Approve tap; confirmations expire after 30 s. Screen/notification/calendar text is untrusted data. Do not weaken these without updating TODO §5 and the tests.

**Phone control (`access/`).** `MaxOsAccessibilityService` + `NodeAdapter` produce `UiNode` trees; `coworkers/ScreenFormatter` renders them to the compact `n12 btn "Send" clk` lines the model sees. Typing goes through `TextTyper` (SET_TEXT → IME → paste → optional Shizuku `PowerInput`, verifying after each). Every actuating tool records before/after screens and reports `failed` on no change. `do_steps` batches up to 8 guarded steps under one lock.

**Brains and gateway.** `coworkers/GeminiTextBrain` is the built-in operator/text brain. `brains/` adds the optional OpenCode model gateway (Termux `RUN_COMMAND` → `opencode serve` on 127.0.0.1:4096, bootstrap script in `assets/termux/`); when unreachable the gateway brain must fall back to `GeminiTextBrain` automatically. Roles route via `BrainRole`/`ModelRoles`.

**Max Studio (`studio/`).** Kotlin owns the work: `StudioSession` (50-step undo, edits by id) checks specs (`StudioValidator`, `DocValidator`) and emits renders to the offline WebView page in `assets/studio/` via `StudioHost`/`ui/StudioScreen`. The model sends JSON only; the page draws checked JSON with DOM APIs and never runs model text. Files are written on the phone by `studio/office/` (DOCX/XLSX/PPTX/PDF/CSV) and `SvgWriter`; `studio_image` goes through `GeminiImageMaker` and the spending cap; Drive uploads use `connectors/DriveClient`. Studio tools are skills, never `ACTUATING`.

**Other feature modules.** `skills/` (Android-API tools: each `Skill.prepare` returns a `Step`; return `Step.Ask` for anything reaching other people, throw `NeedsAccess` for missing permissions), `browser/` (multi-WebView `BrowserSession` with injected `agent.js` bridge), `connectors/` (Gmail OAuth/PKCE, attachment staging), `code/` (coding sandboxes/Studio exports), `storage/` (Keystore-backed encrypted stores: API key, memory notes, `ConversationStore`).

## Conventions that bite

- Classes with time dependence take `clock: () -> Long` (`Captioner`, `IdleEnder`, `Ledger`, `ConfirmationBroker`) so tests are deterministic. Prefer small fakes (`AudioIO`, `LiveBackend`, `PhoneController`) over Robolectric; `SessionManagerTest` uses `runTest(UnconfinedTestDispatcher())`. Available: JUnit4, coroutines-test, MockK, Turbine, Robolectric, OkHttp mockwebserver3.
- White-label rule: nothing user-visible says "Gemini", "Google" or "API key" except disclosure/legal/accessibility strings that must name the provider (enforced by `BrandTest`). Voice names, provider voice IDs and personas live only in `voice/Voice`.
- The API key goes only in the `x-goog-api-key` header, never URLs or logs. `Ledger` stores redacted args (tool name + length); keep that redaction when adding tools.
- `look_at_screen`/`watch` frames pass the §5.7 refusals (secure, password, banking, wallet, health screens, Max OS settings) before OCR or sending; keep that ordering.
- Memory notes are saved only on the user's explicit request, never secrets or conversations.
- Commit style in history: `feat(0.7): …` / `fix(0.7): …` / `docs(0.7): …`; active work for 0.7 is spec'd in TODO §M7.
