#!/usr/bin/env python3
"""Exercise the debug APK on an English test emulator with phone control enabled."""
import base64
import json
import re
import subprocess
import sys
import time

if len(sys.argv) != 2 or not re.fullmatch(r"emulator-\d+", sys.argv[1]):
    sys.exit("Usage: python3 scripts/smoke-agent.py emulator-PORT")


def adb(*args):
    return subprocess.check_output(["adb", "-s", sys.argv[1], *args], text=True, timeout=20)


def results():
    return adb("logcat", "-d", "-v", "raw", "-s", "MaxTool:I").splitlines()


def tool(tool_name, expected="done", **args):
    offset = len(results())
    encoded = base64.b64encode(json.dumps(args).encode()).decode()
    started = time.monotonic()
    adb("shell", "am", "broadcast", "-n", "com.maxos.app/.debug.ToolReceiver",
        "--es", "tool", tool_name, "--es", "args", encoded)
    while time.monotonic() - started < 18:
        for line in results()[offset:]:
            if not line.startswith('{"status":'):
                continue
            result = json.loads(line)
            status = result["status"]
            print(f"{tool_name} {status} {time.monotonic() - started:.2f}s")
            if status != expected:
                sys.exit(f"Expected {expected} from {tool_name}, got {status}")
            return result
        time.sleep(0.15)
    sys.exit(f"No response from {tool_name}")


def require(condition, message):
    if not condition:
        sys.exit(message)


adb("shell", "am", "start", "-a", "android.settings.SETTINGS", "-f", "0x10008000")
time.sleep(1)
adb("shell", "input", "keyevent", "KEYCODE_HOME")
time.sleep(2)
tool("open_app", name="Settings")
time.sleep(1)
screen = tool("read_screen")["screen_after"]
require("APP com.android.settings" in screen, "Settings did not open")
target = re.search(r'^(n\d+) .*"Search Settings"', screen, re.M)
require(target, "Expected English Settings search button")
tool("annotate", target=target[1], hint="Search here")
require(tool("read_screen")["screen_after"] == screen, "Annotation changed the screen")
adb("shell", "input", "keyevent", "KEYCODE_HOME")
time.sleep(1)
stale = tool("tap", expected="failed", target=target[1])
require(stale.get("data", {}).get("reason") == "stale_screen", "Stale ID was not refused")
time.sleep(1)
tool("read_screen")
tool("do_steps", steps=[
    {"tool": "open_app", "args": {"name": "Settings"}},
    {"tool": "wait_for", "args": {"text": "Search Settings"}}
])
time.sleep(1)
tool("read_screen")
tool("tap", target="Search Settings")
time.sleep(1)
search = tool("read_screen")["screen_after"]
require(search.startswith(("APP com.android.settings", "APP com.google.android.settings.intelligence")) and " edit" in search, "No editable Settings search field")
tool("tap", target="Back", expect="com.android.settings")
require(tool("read_screen")["screen_after"].startswith("APP com.android.settings"), "Back did not return to Settings")
print("Passed local phone-control smoke checks")
