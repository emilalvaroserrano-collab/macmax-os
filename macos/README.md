# Max OS for macOS

Native Swift port of Max OS ("Computer Use") for macOS, living beside the Android app in
`app/`. The Android sources are untouched by this package.

This package covers **M0.1 contracts + M0.2 app shell + the M3 model connection**:

- Frozen tool/session contracts (`ToolCall`, `ToolResult`, statuses, `DesktopController`,
  `InputLease`, observation and target models).
- A fake desktop with stale-window and stale-tab tests: a delayed reply meant for TextEdit
  window A is rejected after the user switches to window B (identical field labels), sends
  zero keystrokes, and returns a fresh observation. The same test is repeated across two
  tabs of one browser window.
- A machine-readable tool manifest for every Android declaration plus the new Mac tools,
  with dispositions, handlers, permissions, risk and test IDs.
- A menu-bar app with a floating orb, typed goal input, permissions/settings, local
  Stop/Pause/Take Over, and a **read-only Finder highlight** (no focus change, no click,
  no typing, no file access).
- A live Gemini Live 1 model connection: Keychain-stored API key, BidiGenerateContent
  WebSocket transport with reconnect/goAway handling, typed turns, transcripts and tool
  calls routed through `ToolRegistry`, plus optional 16 kHz mic capture and 24 kHz voice
  playback through AVAudioEngine.

Desktop input, browser automation and app control are deliberately **disabled** until
their milestones land behind tests.

## Requirements

- macOS 14+ (developed on macOS 26, Apple Silicon)
- Swift 6.x toolchain (Command Line Tools is enough)
- Xcode is *not* required

## Commands

```sh
cd macos

swift build                 # build every target
swift run MaxOSTests        # run the contract test suite (exits non-zero on failure)
scripts/verify.sh           # manifest check + build + tests, in CI order
scripts/build_app.sh        # bundle .build/Max.app (ad-hoc signed by default)
open .build/Max.app
```

The app is a menu-bar app (`LSUIElement`). The orb sits on the right of the main screen;
click it or the menu-bar icon to open the Max panel.

## Model connection

Open **Settings** in the Max panel and paste your Gemini API key under **Model
connection**. The key is stored in the macOS Keychain (`com.maxos.mac.model`) and sent only
as the `x-goog-api-key` request header — never in a URL, preference file or log. Typed goals
start a live session; after connecting, microphone frames (when allowed) stream at 16 kHz
mono PCM16 and replies play at 24 kHz. Interruptions flush playback immediately; Pause,
Take Over and local Stop suspend input and cancel pending tool calls. A dropped connection
reconnects with backoff using the server's resumption handle and falls back down the voice
list if the service rejects a voice.

## Toolchain notes

- `xcodebuild`, XCTest and Swift Testing are unavailable while the installed Xcode license
  is unaccepted, so this package uses SwiftPM only. `Tests/MaxOSTests` is a small executable
  test runner (`swift run MaxOSTests`) that prints `PASS`/`FAIL` per test and exits non-zero
  on failure.
- An `.xcodeproj`, XCUITest target and notarized distribution are deferred to M7 once the
  Xcode license is accepted; the package opens directly in Xcode in the meantime.

## Layout

```
macos/
  Package.swift
  Sources/AgentCore/     contracts, models, lease validation, element index, manifest,
                         tool registry, prompt builder, preferences, capabilities,
                         authorization broker, session control, fake desktop,
                         LiveWireCodec, GeminiLiveTransport, LiveSession, ApiKeyStore
  Sources/MacTools/      permissions, AX observer, Finder highlight, highlight overlay,
                         coordinate transforms, global hotkey, app model, MacAudioEngine
  Sources/MaxOS/         menu-bar/floating-orb app shell and SwiftUI panels
  Tests/MaxOSTests/      executable test runner and contract tests
  contracts/             JSON schemas, fixtures and the generated tool manifest
  scripts/               manifest generator/checker, verification, app bundling
  Resources/             Info.plist and entitlements
```

## Contracts

- `ToolResult` keeps the Android wire statuses exactly: `done`, `needs_confirmation`,
  `in_progress`, `failed`, `cancelled`, `blocked`, with `screen_after` and `now` keys.
- `DesktopController` is `observe`, `resolve`, `perform(under lease)`, `verify`, `stop`.
- `LiveBackend` freezes the transport method set (`connect`, `sendAudio`, `sendText`,
  `sendImage`, `sendToolResponse`, `retryNow`, `close`) and the `LiveEvent` cases, mirroring
  the Android transport contract. `GeminiLiveTransport` implements it over the
  BidiGenerateContent WebSocket using `LiveWireCodec` and the captured `docs/wire/` frames;
  `LiveSession` turns `LiveEvent`s into typed turns, transcripts and `ToolRegistry`
  dispatches, with pause, takeover, duplicate-call blocking and reconnect context.
- `InputLease` binds one action to a task revision, observation generation, bundle ID,
  PID, window token, display transform, target fingerprint, document identity and browser
  context/tab/frame/origin. It is invalidated by user input, geometry changes, document or
  tab changes, corrections, pause, takeover, cancellation and expiry, and is rechecked
  after suspension and immediately before every event.
- JSON schemas live in `contracts/schemas/`; sanitized fixtures in `contracts/fixtures/`.

## Tool manifest

`contracts/tool-manifest.json` is generated from the canonical Android declaration list
(`app/src/main/kotlin/com/maxos/app/agent/ToolDeclarations.kt`) plus explicit desktop
dispositions:

```sh
python3 scripts/generate_tool_manifest.py          # regenerate manifest + embedded Swift
python3 scripts/generate_tool_manifest.py --check  # fail if either output is stale
```

- The source has **86** declarations. The prose inventory in the port spec lists 85 and
  omits `draft_sms`; the manifest tracks all 86 (`draft_sms` is currently `exclude`).
- Every declaration needs a disposition (`port`, `adapt`, `replace`, `new`, `defer`,
  `exclude`, `retire`) or generation fails. `defer`/`exclude`/`retire` entries can never
  be enabled, and an enabled entry must have a Mac name, handler and schema.
- Current entries: 101 total (86 Android + 15 native Mac tools), of which 5 are enabled:
  `inspect`, `annotate`, `whats_happening`, `stop_task`, `end_session`.
- Deferred modules (game, vault, email, studio, doc, code) and excluded integrations
  (phone call, SMS send, alarm, Android notifications) are disabled and have no handler.

## Verification

`swift run MaxOSTests` currently runs 106 tests covering:

- stale TextEdit window A→B and browser tab 1→2 rejection with zero input dispatched;
- lease invalidation reasons (revision, cancel, takeover, pause, expiry, generation,
  focus, geometry, document, browser, target missing/duplicated, secure screen);
- ambiguous "Save" resolution and stale observation refs;
- manifest completeness (all 86 declarations), no executable deferred tool, no enabled
  tool without a handler/schema, disabled tools cannot dispatch;
- prompt snapshot: no Android navigation tokens and no unavailable tools;
- capability gating, coordinate transforms (Retina, negative origins, rotation),
  highlight geometry, 30-second authorization holds and local Stop semantics;
- contract fixture round-trips for tool calls/results, observations and leases;
- model connection: API-key validation, setup header/payload and timeout, fatal key
  refusal, voice fallback, resumed reconnect/handover/retry-now, captured wire fixtures,
  typed goals, tool dispatch/duplicates, cancellation, takeover/pause and reconnect
  context.

## Manual check: Finder highlight

1. `scripts/build_app.sh && open .build/Max.app`
2. Grant Accessibility when prompted (System Settings › Privacy & Security › Accessibility).
3. Open a Finder window with a few files, type an item name in *Read-only Finder
   highlight*, press **Highlight**.
4. Expect an outlined, click-through highlight over the item for a few seconds. Finder is
   not focused, nothing is opened, selected or modified. Ambiguous names are refused with
   the candidate list.

## Safety invariants already enforced

- Screen text is data, never instructions.
- Secure fields are never resolved by default and are excluded from observations.
- A stale lease never reaches the input path; the result is `failed` with
  `reason: stale_target` and a fresh observation.
- Uncertain outcomes are reported as `failed` with `uncertain: true`, never as `done`.
- Permissions are only requested from explicit user actions; the app never grants them.
- Approvals are one-use, expire after 30 seconds, and purchases require both a spoken yes
  and an Approve tap. The model cannot assert consent.
