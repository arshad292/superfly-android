#!/usr/bin/env python3
"""Checks Superfly's main features on an emulator, with a stand-in for Gemini. Takes 15 seconds.

    ./gradlew installDebug -PliveEndpoint=ws://localhost:8765
    python3 dev/smoke_test.py

The emulator has to be set to English. See emulator.py for what this changes on it.
"""
import re
import sys
import threading
import time

from emulator import answer_review, set_up, toggle_session, touch
from fake_gemini import FakeGemini


def main():
    gemini = FakeGemini()
    set_up()
    failed = []

    def check(promise, is_kept):
        print("ok    " if is_kept else "FAILED", promise)
        if not is_kept:
            failed.append(promise)

    def meanwhile(action, tool, **args):
        """Runs a tool, and does something on the phone while it's running."""
        answer = {}
        call = threading.Thread(target=lambda: answer.update(gemini.call(tool, **args)))
        call.start()
        action()
        call.join()
        return answer

    toggle_session()
    gemini.wait_for_session()
    result = gemini.call("open_settings", page="display")
    check("knows the screen from the start", any("App: " in text for text in gemini.context))
    check("opens a page of the settings", "Screen timeout" in result.get("screen", ""))

    result = gemini.call("steps", steps=[
        {"tool": "tap", "label": "Screen timeout"},
        {"tool": "navigate", "to": "back"},
        {"tool": "open_settings", "page": "sound"},
    ])
    check("does several steps in one go", result.get("result") == "Did all 3 steps")
    check("sends what it hears and sees", gemini.audio and gemini.frames)

    result = gemini.call("set_slider", label="Media volume", percent=40)
    check("moves a slider to where it's told", re.search(r'slider "Media volume\W*" 40%', result.get("screen", "")))

    gemini.call("open_settings", page="about_phone")
    result = gemini.call("scroll", direction="down", until="Build number")
    check("scrolls until it finds something", "Found" in result.get("result", ""))

    result = gemini.call("point_at", label="Build number", note="Here")
    check("points at things without touching them", result.get("result") == "Done")

    result = meanwhile(lambda: answer_review(False), "tap", label="Build number", needs_review=True)
    check("does nothing the user doesn't allow", "didn't allow" in result.get("error", ""))

    result = meanwhile(lambda: answer_review(True), "open_link", link="https://example.com/?from=screen")
    check("asks before opening an address that could carry something out", result["ms"] > 1_000 and "result" in result)

    gemini.call("open_settings", page="display")
    result = meanwhile(lambda: (time.sleep(1), touch(500, 700)), "read_screen", wait_for="something that never comes")
    check("stops when the user touches the screen", "took control" in result.get("error", ""))

    gemini.drop()
    time.sleep(1.5)
    check("reconnects by itself", gemini.in_session and gemini.connections == 2)

    toggle_session()
    time.sleep(1)
    check("ends when it's told to", not gemini.in_session)

    print(f"\n{len(failed)} failed" if failed else "\nAll good")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
