"""Sets Superfly up on an emulator for the scripts here, and presses things on it.

Use an emulator rather than your own phone. This replaces the saved key, allows the microphone, and
turns on screen control for Superfly only.
"""
import re
import subprocess
import time

APP = "app.superfly"


def adb(*args, text=""):
    return subprocess.run(["adb", *args], input=text, capture_output=True, text=True, check=True).stdout.strip()


def shell(command, text=""):
    return adb("shell", command, text=text)


def set_up():
    """Does what a user does on the setup screen, with a key that only the stand-in accepts."""
    adb("reverse", "tcp:8765", "tcp:8765")
    shell(f"am force-stop {APP}")
    shell(f"pm grant {APP} android.permission.RECORD_AUDIO")
    shell(
        f"run-as {APP} sh -c 'mkdir -p shared_prefs && cat > shared_prefs/superfly.xml'",
        text='<map><string name="gemini_api_key">stand-in</string></map>',
    )
    shell(f"settings put secure enabled_accessibility_services {APP}/{APP}.SuperflyService")
    time.sleep(2)


def toggle_session():
    """Does what holding the power button does when Superfly is the digital assistant."""
    shell(f"am start -n {APP}/.AssistActivity")


def answer_review(allow):
    """Taps Allow or Don't allow on the approval card."""
    time.sleep(1.2)  # Allow only starts working after a moment.
    density = int(re.findall(r"\d+", shell("wm density"))[-1]) / 160
    panel = next(w for w in shell("dumpsys window windows").split("Window #") if APP in w[:600] and "gr=BOTTOM" in w)
    left, _, right, bottom = map(int, re.search(r" frame=\[(-?\d+),(-?\d+)\]\[(\d+),(\d+)\]", panel).groups())
    x = left + (right - left) * (0.75 if allow else 0.25)
    shell(f"input tap {x:.0f} {bottom - 88 * density:.0f}")


def touch(x, y):
    """A real finger, as far as Android can tell. Superfly ignores touches made by software."""
    adb("emu", "event", "mouse", str(x), str(y), "0", "1")
    adb("emu", "event", "mouse", str(x), str(y), "0", "0")
