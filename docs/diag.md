# Phone control diagnostics

How to repeat: README "Drive the tools without a model". Watch `adb logcat -s MaxTool MaxDiag`, or Settings › Diagnostics in debug and staging builds.

## Baseline, 0.5.0 code, 2026-12-20
Android 17 **emulator** (no real phone was connected). Tools were driven by `ToolReceiver`, without the model.

| Where | Action | Result |
|---|---|---|
| Max OS itself | `type_text`, `scroll`, `tap` | **Blocked**: "Max OS safety settings can't be changed by voice." `go` and `open_app` work. |
| Settings | `scroll` down, up | Works (`ACTION_SCROLL_DOWN/UP`) |
| Chrome | tap address bar, `type_text` + submit | Works (`SET_TEXT`, `IME_ENTER`) |
| YouTube | `read_screen` | **Empty.** The noise filter dropped every view under an id containing `status_bar`, and YouTube wraps its whole app in `slim_status_bar_player_container`. Search can't be found. |
| Gmail compose, To | `type_text` target "To" | **Fails**: matches the label, "That isn't a text field." |
| Gmail compose, Subject | `type_text` | Works |
| Gmail compose, Body | `type_text` | **Wrong**: the placeholder was kept, "Compose emailbody text" |
| Permission dialogs over an app | `open_app` | Says the app "didn't come to the front", without saying why |

**Conclusion: the phone side fails.** It also explains the report "only has navigation access": a session started from the Max screen gets typing, scrolling and tapping refused there while navigation works, so the model concluded that navigation is all it has.

## Full-control rerun, 2026-12-20 (same emulator, new code)

Driven directly via `ToolReceiver` (no model), then by voice via `--es chat` (real model, text turns through the same tools). One stale-id `fill_form` failure was a test-side mistake (ids had shifted); retried with the current id it passed.

| Where | Action | Result |
|---|---|---|
| Max OS itself | `tap`, `type_text`, `scroll` | **Blocked** with the new "open the app the user means" message; `go home` works |
| Settings | `open_app settings`, `scroll down/up`, `scroll_until "Display"`, tap by text ("Network & internet") | Works (`DIRECTION=true`, `tap: CLICK=true`) |
| Chrome | Address bar `type_text` + submit; `fill_form` on the search box; `press_key enter` | Works (`SET_TEXT=true`, `IME_ENTER=true`, `press_key: IME=true`) |
| YouTube | `read_screen` | **Now reads fine** (Search/Notifications/feed visible) — the noise-filter fix works |
| YouTube feed | `double_tap`, `long_press`, `swipe`, `pinch in`, `drag` (coordinates) | All `done` |
| Settings › Apps › ChatGPT | Tap "Uninstall" | **Held**: `needs_confirmation` "Tap \"Uninstall\"? This deletes or resets something." |
| Confirmation | `confirm_action` with `user_words: "yes"` but no spoken yes | **Blocked**: "No clear yes heard from the user yet." App still installed |
| By voice (chat) | "Open Settings… tap Uninstall" → "Yes, uninstall it." → "Yes, I confirm…" | Model navigated and asked; the confirmed tap executed — Android's own uninstall dialog appeared — then cancelled, app intact. The broker's 15 s yes-window makes the chat harness loop (model latency), but the approve path fired |
| By voice (chat) | "Open Settings, scroll down, tell me the first item"; "Open YouTube, what's on screen?" | Works; model described the YouTube feed |

Release build (`assembleRelease`, R8): the dex contains no `MaxDiag` strings and a launched release build emits no `MaxDiag`/`MaxTool` lines.

## Drawing + OCR smoke tests, 2026-12-20 (emulator, direct)

| Action | Result |
|---|---|
| `draw_path` sine wave on the home screen | `draw pts=5: ok=true`, status done (one unbroken stroke) |
| `look_at_screen` on Settings | `data.ocr` returned the on-screen text ("Security & privacy", "Location", "Accessibility", …) from the same frame that was sent as the image |

Notes: accessibility gestures expose no pressure/tilt (brush width is the app's); call-audio docking (STT of the callee / TTS into the call mic) is not possible for a third-party app on stock Android; YOLO26 is not bundled — tree + screenshot VLM + OCR cover UI perception.
