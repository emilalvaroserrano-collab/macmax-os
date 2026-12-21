#!/usr/bin/env python3
"""Generate macos/contracts/tool-manifest.json and the embedded Swift copy.

The source declaration list comes from the Android ToolDeclarations.kt so the
manifest cannot silently drift. Every Android declaration needs an explicit
desktop disposition. Deferred, excluded and retired tools can never be enabled.
"""
from __future__ import annotations

import json
import re
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
DECLARATIONS = ROOT / "app/src/main/kotlin/com/maxos/app/agent/ToolDeclarations.kt"
OUT_JSON = ROOT / "macos/contracts/tool-manifest.json"
OUT_SWIFT = ROOT / "macos/Sources/AgentCore/Generated/ToolManifestJSON.swift"


def entry(
    disposition: str,
    mac_name: str | None = None,
    handler: str | None = None,
    permission: str = "none",
    risk: str = "read",
    test_id: str | None = None,
    enabled: bool = False,
    schema: str | None = None,
    note: str | None = None,
) -> dict:
    return {
        "disposition": disposition,
        "macName": mac_name,
        "handler": handler,
        "permission": permission,
        "risk": risk,
        "testID": test_id,
        "enabled": enabled,
        "macSchema": schema,
        "note": note,
    }


# Source declaration name -> desktop disposition (M0.1 inventory).
DISPOSITIONS: dict[str, dict] = {
    # Desktop input (23)
    "read_screen": entry("replace", "inspect", "DesktopExecutor.inspect", "accessibility", "read", "ObservationTests.inspect", True, "inspect"),
    "tap": entry("replace", "click", "DesktopExecutor.click", "accessibility", "input", "DesktopExecutorTests.click", False, None),
    "tap_xy": entry("replace", "click_point", "DesktopExecutor.clickPoint", "screenRecording+accessibility", "input", "DesktopExecutorTests.clickPoint", False, None),
    "type_text": entry("adapt", "type_text", "DesktopExecutor.typeText", "accessibility", "input", "StaleTargetTests.textEditFocusSwitch", False, None),
    "press_key": entry("adapt", "press_key", "DesktopExecutor.pressKey", "accessibility", "input", "DesktopExecutorTests.pressKey", False, None),
    "fill_form": entry("adapt", "fill_form", "DesktopExecutor.fillForm", "accessibility", "input", "DesktopExecutorTests.fillForm", False, None),
    "scroll": entry("adapt", "scroll", "DesktopExecutor.scroll", "accessibility", "input", "DesktopExecutorTests.scroll", False, None),
    "scroll_until": entry("adapt", "scroll_until", "DesktopExecutor.scrollUntil", "accessibility", "input", "DesktopExecutorTests.scrollUntil", False, None),
    "swipe": entry("replace", "scroll_or_navigate", "DesktopExecutor.scrollOrNavigate", "accessibility", "input", "DesktopExecutorTests.scrollOrNavigate", False, None, "Replaced by explicit scroll or navigation; no touch-screen swipe."),
    "drag": entry("adapt", "drag_between", "DesktopExecutor.dragBetween", "accessibility", "input", "DesktopExecutorTests.dragBetween", False, None),
    "double_tap": entry("adapt", "double_click", "DesktopExecutor.click", "accessibility", "input", "DesktopExecutorTests.doubleClick", False, None),
    "long_press": entry("adapt", "context_click", "DesktopExecutor.contextClick", "accessibility", "input", "DesktopExecutorTests.contextClick", False, None, "Only when a context menu is intended."),
    "pinch": entry("adapt", "zoom", "DesktopExecutor.zoom", "accessibility", "input", "DesktopExecutorTests.zoom", False, None),
    "annotate": entry("adapt", "annotate", "DesktopExecutor.annotate", "accessibility", "read", "HighlightTests.annotate", True, "annotate"),
    "draw_path": entry("defer", None, None, "accessibility", "input", None, False, None, "Deferred canvas strokes until adapter and outcome tests pass."),
    "go": entry("retire", None, None, "none", "read", None, False, None, "Launcher navigation retired; use window and app commands."),
    "list_apps": entry("replace", "list_apps", "MacDesktopController.listApps", "none", "read", "DesktopExecutorTests.listApps", False, None),
    "open_app": entry("adapt", "open_app", "DesktopExecutor.openApp", "accessibility", "input", "DesktopExecutorTests.openApp", False, None),
    "navigate_app": entry("adapt", "navigate_app", "DesktopExecutor.navigateApp", "accessibility", "input", "DesktopExecutorTests.navigateApp", False, None),
    "wait_for": entry("adapt", "wait_for", "WindowSettler.waitFor", "accessibility", "read", "WindowSettlerTests.waitFor", False, None),
    "do_steps": entry("adapt", "do_steps", "DesktopExecutor.doSteps", "accessibility", "input", "DesktopExecutorTests.doSteps", False, None),
    "look_at_screen": entry("adapt", "look_at_window", "ScreenCaptureObserver.capture", "screenRecording", "read", "ScreenCaptureTests.capture", False, None),
    "watch": entry("adapt", "watch_window", "ScreenCaptureObserver.watch", "screenRecording", "read", "ScreenCaptureTests.watch", False, None, "Explicit scoped window sharing only, visible indicator."),
    # Session (10)
    "whats_happening": entry("port", "whats_happening", "SessionCoordinator.status", "none", "read", "SessionTests.status", True, "whats_happening"),
    "forget_conversation": entry("port", "forget_conversation", "ConversationStore.forget", "none", "localWrite", "ConversationStoreTests.forget", False, None),
    "run_task": entry("port", "run_task", "GoalRunner.start", "accessibility", "plan", "GoalRunnerTests.start", False, None),
    "task_status": entry("port", "task_status", "GoalRunner.status", "none", "read", "GoalRunnerTests.status", False, None),
    "stop_task": entry("port", "stop_task", "SessionCoordinator.stop", "none", "read", "SessionTests.stop", True, "stop_task"),
    "confirm_action": entry("port", "confirm_action", "AuthorizationBroker.confirm", "none", "approval", "AuthorizationBrokerTests.confirm", False, None),
    "remember_note": entry("port", "remember_note", "MemoryStore.remember", "none", "localWrite", "MemoryStoreTests.remember", False, None),
    "forget": entry("port", "forget", "MemoryStore.forget", "none", "localWrite", "MemoryStoreTests.forget", False, None),
    "routine": entry("port", "routine", "RoutineStore.run", "accessibility", "input", "RoutineStoreTests.run", False, None),
    "end_session": entry("port", "end_session", "SessionCoordinator.end", "none", "read", "SessionTests.end", True, "end_session"),
    # App integrations (9 including draft_sms, which the prose inventory omits)
    "calendar": entry("adapt", "calendar", "EventKitAdapter.calendar", "eventkit", "externalWrite", "EventKitAdapterTests.calendar", False, None),
    "find_contact": entry("adapt", "find_contact", "ContactsAdapter.find", "contacts", "read", "ContactsAdapterTests.find", False, None),
    "phone_call": entry("exclude", None, None, "none", "externalSend", None, False, None, "Telephony excluded on macOS."),
    "draft_sms": entry("exclude", None, None, "none", "externalSend", None, False, None, "SMS excluded; Messages draft needs a separate design."),
    "send_sms": entry("exclude", None, None, "none", "externalSend", None, False, None, "SMS excluded on macOS."),
    "set_alarm": entry("exclude", None, None, "none", "localWrite", None, False, None, "Phone alarm excluded on macOS."),
    "navigate": entry("adapt", "navigate", "MapsHandoff.navigate", "none", "read", "MapsHandoffTests.navigate", False, None, "Optional Maps handoff."),
    "notifications": entry("exclude", None, None, "none", "read", None, False, None, "Android notification access omitted on macOS."),
    "reminder": entry("adapt", "reminder", "EventKitAdapter.reminder", "reminders", "externalWrite", "EventKitAdapterTests.reminder", False, None),
    # Browser (12)
    "web_open": entry("adapt", "web_open", "BrowserBridge.open", "playwright", "read", "BrowserTests.open", False, None),
    "web_read": entry("adapt", "web_read", "BrowserBridge.read", "playwright", "read", "BrowserTests.read", False, None),
    "web_click": entry("adapt", "web_click", "BrowserBridge.click", "playwright", "input", "BrowserTests.click", False, None),
    "web_type": entry("adapt", "web_type", "BrowserBridge.type", "playwright", "input", "BrowserTests.type", False, None),
    "web_fill": entry("adapt", "web_fill", "BrowserBridge.fill", "playwright", "input", "BrowserTests.fill", False, None),
    "web_scroll": entry("adapt", "web_scroll", "BrowserBridge.scroll", "playwright", "input", "BrowserTests.scroll", False, None),
    "web_back": entry("adapt", "web_back", "BrowserBridge.back", "playwright", "input", "BrowserTests.back", False, None),
    "web_tabs": entry("adapt", "web_tabs", "BrowserBridge.tabs", "playwright", "input", "BrowserTests.tabs", False, None),
    "web_look": entry("adapt", "web_look", "BrowserBridge.look", "playwright", "read", "BrowserTests.look", False, None),
    "web_tap": entry("adapt", "web_tap", "BrowserBridge.tap", "playwright", "input", "BrowserTests.tap", False, None),
    "web_drag": entry("adapt", "web_drag", "BrowserBridge.drag", "playwright", "input", "BrowserTests.drag", False, None),
    "web_keys": entry("adapt", "web_keys", "BrowserBridge.keys", "playwright", "input", "BrowserTests.keys", False, None),
    # Optional modules — deferred until adapter and outcome tests pass (32)
    "play_game": entry("defer", None, None, "accessibility", "input", None, False, None),
    "stop_game": entry("defer", None, None, "none", "read", None, False, None),
    "vault_save": entry("defer", None, None, "none", "localWrite", None, False, None),
    "vault_fill": entry("defer", None, None, "accessibility", "input", None, False, None),
    "vault_list": entry("defer", None, None, "none", "read", None, False, None),
    "vault_show": entry("defer", None, None, "none", "read", None, False, None),
    "vault_delete": entry("defer", None, None, "none", "localWrite", None, False, None),
    "email_search": entry("defer", None, None, "network", "read", None, False, None),
    "email_read": entry("defer", None, None, "network", "read", None, False, None),
    "email_draft": entry("defer", None, None, "network", "externalWrite", None, False, None),
    "email_send": entry("defer", None, None, "network", "externalSend", None, False, None),
    "email_save_attachment": entry("defer", None, None, "network", "localWrite", None, False, None),
    "studio_draw": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_edit": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_look": entry("defer", None, None, "filesystem", "read", None, False, None),
    "studio_clear": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_undo": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_scene3d": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_image": entry("defer", None, None, "network", "localWrite", None, False, None),
    "studio_save": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "studio_share": entry("defer", None, None, "none", "localWrite", None, False, None),
    "doc_create": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "doc_edit": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "doc_export": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
    "doc_open": entry("defer", None, None, "filesystem", "read", None, False, None),
    "code_task": entry("defer", None, None, "network", "localWrite", None, False, None),
    "code_run": entry("defer", None, None, "none", "localWrite", None, False, None),
    "code_test": entry("defer", None, None, "none", "read", None, False, None),
    "code_status": entry("defer", None, None, "none", "read", None, False, None),
    "code_stop": entry("defer", None, None, "none", "read", None, False, None),
    "code_show": entry("defer", None, None, "filesystem", "read", None, False, None),
    "code_export": entry("defer", None, None, "filesystem", "localWrite", None, False, None),
}

# New Mac-native tools (not Android declarations). Planned for M1/M2; disabled in the first PR.
NATIVE_TOOLS: dict[str, dict] = {
    "list_windows": entry("new", "list_windows", "DesktopExecutor.listWindows", "accessibility", "read", "MacToolsTests.listWindows", False, "list_windows"),
    "focus_window": entry("new", "focus_window", "DesktopExecutor.focusWindow", "accessibility", "input", "MacToolsTests.focusWindow", False, "focus_window"),
    "arrange_window": entry("new", "arrange_window", "DesktopExecutor.arrangeWindow", "accessibility", "input", "MacToolsTests.arrangeWindow", False, "arrange_window"),
    "inspect_selection": entry("new", "inspect_selection", "DesktopExecutor.inspectSelection", "accessibility", "read", "MacToolsTests.inspectSelection", False, "inspect_selection"),
    "select_menu": entry("new", "select_menu", "DesktopExecutor.selectMenu", "accessibility", "input", "MacToolsTests.selectMenu", False, "select_menu"),
    "shortcut": entry("new", "shortcut", "DesktopExecutor.shortcut", "accessibility", "input", "MacToolsTests.shortcut", False, "shortcut"),
    "hover": entry("new", "hover", "DesktopExecutor.hover", "accessibility", "input", "MacToolsTests.hover", False, "hover"),
    "click": entry("new", "click", "DesktopExecutor.click", "accessibility", "input", "MacToolsTests.click", False, "click"),
    "drag_between": entry("new", "drag_between", "DesktopExecutor.dragBetween", "accessibility", "input", "MacToolsTests.dragBetween", False, "drag_between"),
    "find_files": entry("new", "find_files", "DesktopExecutor.findFiles", "filesystem", "read", "MacToolsTests.findFiles", False, "find_files"),
    "open_file": entry("new", "open_file", "DesktopExecutor.openFile", "filesystem", "input", "MacToolsTests.openFile", False, "open_file"),
    "save_as": entry("new", "save_as", "DesktopExecutor.saveAs", "filesystem", "localWrite", "MacToolsTests.saveAs", False, "save_as"),
    "reveal_file": entry("new", "reveal_file", "DesktopExecutor.revealFile", "filesystem", "read", "MacToolsTests.revealFile", False, "reveal_file"),
    "select_tab": entry("new", "select_tab", "BrowserBridge.selectTab", "playwright", "input", "MacToolsTests.selectTab", False, "select_tab"),
    "inspect_download": entry("new", "inspect_download", "BrowserBridge.inspectDownload", "playwright", "read", "MacToolsTests.inspectDownload", False, "inspect_download"),
}


def main() -> int:
    check_only = "--check" in sys.argv[1:]
    text = DECLARATIONS.read_text(encoding="utf-8")
    names = re.findall(r'\{"name":"([a-z0-9_]+)"', text)
    if len(names) != len(set(names)):
        print("Duplicate declaration names in ToolDeclarations.kt", file=sys.stderr)
        return 1
    missing = [n for n in names if n not in DISPOSITIONS]
    extra = [n for n in DISPOSITIONS if n not in names]
    if missing:
        print(f"Missing dispositions: {missing}", file=sys.stderr)
        return 1
    if extra:
        print(f"Dispositions for unknown declarations: {extra}", file=sys.stderr)
        return 1

    tools = []
    for name in names:
        tools.append({"sourceName": name, **DISPOSITIONS[name]})
    for name, value in NATIVE_TOOLS.items():
        tools.append({"sourceName": f"mac:{name}", **value})

    manifest = {
        "version": 1,
        "source": "app/src/main/kotlin/com/maxos/app/agent/ToolDeclarations.kt",
        "sourceCommit": "b5ee103",
        "sourceDeclarationCount": len(names),
        "note": "The prose inventory in the Mac TODO lists 85 declarations and omits draft_sms; the source has 86. All 86 are tracked here.",
        "tools": tools,
    }

    OUT_JSON.parent.mkdir(parents=True, exist_ok=True)
    OUT_SWIFT.parent.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(manifest, indent=2)
    swift = (
        "// Generated by macos/scripts/generate_tool_manifest.py. Do not edit by hand.\n\n"
        "public enum ToolManifestData {\n"
        "    public static let json = #\"\"\"\n"
        + payload
        + "\n\"\"\"#\n}\n"
    )
    if check_only:
        stale = []
        if not OUT_JSON.exists() or OUT_JSON.read_text(encoding="utf-8") != payload + "\n":
            stale.append(str(OUT_JSON))
        if not OUT_SWIFT.exists() or OUT_SWIFT.read_text(encoding="utf-8") != swift:
            stale.append(str(OUT_SWIFT))
        if stale:
            print("Tool manifest is stale; run macos/scripts/generate_tool_manifest.py", file=sys.stderr)
            for path in stale:
                print(f"  outdated: {path}", file=sys.stderr)
            return 1
        print(f"Tool manifest is up to date ({len(tools)} entries, {len(names)} Android declarations)")
        return 0
    OUT_JSON.write_text(payload + "\n", encoding="utf-8")
    OUT_SWIFT.write_text(swift, encoding="utf-8")
    print(f"wrote {OUT_JSON} ({len(tools)} entries, {len(names)} Android declarations)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
