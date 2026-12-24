#!/usr/bin/env python3
"""A stand-in for Gemini Live, so you can run Superfly's tools by hand and without a key.

    ./gradlew installDebug -PliveEndpoint=ws://localhost:8765
    python3 dev/fake_gemini.py

It sets Superfly up on the emulator (see emulator.py) and starts a session. Then type tool calls:

    open_app {"name": "Settings"}
    tap {"label": "Display & touch"}

"say <text>" makes Superfly caption a reply, and "drop" cuts the connection.
"""
import base64
import hashlib
import itertools
import json
import queue
import socket
import struct
import threading
import time


class FakeGemini:
    def __init__(self, port=8765):
        self.setup = None  # what the app sent to configure the session
        self.context = []  # text the app added without asking for an answer
        self.typed = []  # requests the user typed
        self.audio = bytearray()  # everything the microphone sent, 16 kHz 16-bit mono
        self.frames = 0
        self.last_frame = None
        self.connections = 0
        self.setup_delay = 0  # seconds to keep the app waiting before accepting a session
        self._socket = None
        self._ready = threading.Event()
        self._responses = queue.Queue()
        self._ids = itertools.count(1)
        self._lock = threading.Lock()
        server = socket.create_server(("127.0.0.1", port))
        threading.Thread(target=self._serve, args=(server,), daemon=True).start()

    def wait_for_session(self, timeout=10):
        if not self._ready.wait(timeout):
            raise TimeoutError("Superfly didn't connect")

    @property
    def in_session(self):
        return self._ready.is_set()

    def call(self, tool, timeout=75, **args):
        """Runs one of Superfly's tools and returns its response, with the time it took in "ms"."""
        call_id = f"call-{next(self._ids)}"
        started = time.monotonic()
        self.send({"toolCall": {"functionCalls": [{"id": call_id, "name": tool, "args": args}]}})
        while True:
            answer = self._responses.get(timeout=timeout)
            if answer["id"] == call_id:
                return {"ms": round((time.monotonic() - started) * 1000), **answer["response"]}

    def say(self, text, pcm=b""):
        """Speaks to the user: a caption, and 24 kHz 16-bit mono audio if given."""
        content = {"outputTranscription": {"text": text}}
        if pcm:
            data = base64.b64encode(pcm).decode()
            content["modelTurn"] = {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": data}}]}
        self.send({"serverContent": content})

    def hear(self, text):
        """Pretends the user said something."""
        self.send({"serverContent": {"inputTranscription": {"text": text}}})

    def end_turn(self):
        self.send({"serverContent": {"turnComplete": True}})

    def send(self, message):
        self._write(0x2, json.dumps(message).encode())  # Gemini sends its JSON as binary frames

    def drop(self, code=1011, reason="dropped on purpose"):
        self._write(0x8, struct.pack(">H", code) + reason.encode())

    def _serve(self, server):
        while True:
            connection, _ = server.accept()
            threading.Thread(target=self._session, args=(connection,), daemon=True).start()

    def _session(self, connection):
        reader = connection.makefile("rb")
        headers = {}
        reader.readline()
        while (line := reader.readline().strip()):
            name, _, value = line.decode().partition(":")
            headers[name.lower()] = value.strip()
        if "sec-websocket-key" not in headers:
            return connection.close()
        digest = hashlib.sha1((headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode())
        connection.sendall(
            b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
            b"Sec-WebSocket-Accept: " + base64.b64encode(digest.digest()) + b"\r\n\r\n"
        )
        self._socket = connection
        self.connections += 1
        try:
            while (frame := self._read(reader)) is not None:
                opcode, payload = frame
                if opcode == 0x8:
                    break
                if opcode == 0x9:
                    self._write(0xA, payload)
                elif opcode in (0x1, 0x2):
                    self._handle(json.loads(payload))
        except OSError:
            pass
        finally:
            if self._socket is connection:
                self._ready.clear()
            connection.close()

    def _handle(self, message):
        if "setup" in message:
            self.setup = message["setup"]
            time.sleep(self.setup_delay)
            self.send({"setupComplete": {}})
            self.send({"sessionResumptionUpdate": {"newHandle": f"handle-{self.connections}", "resumable": True}})
            self._ready.set()
        for turn in message.get("clientContent", {}).get("turns", []):
            self.context += [part["text"] for part in turn["parts"]]
        heard = message.get("realtimeInput", {})
        if "audio" in heard:
            self.audio += base64.b64decode(heard["audio"]["data"])
        if "video" in heard:
            self.frames += 1
            self.last_frame = base64.b64decode(heard["video"]["data"])
        if "text" in heard:
            self.typed.append(heard["text"])
        for answer in message.get("toolResponse", {}).get("functionResponses", []):
            self._responses.put(answer)

    @staticmethod
    def _read(reader):
        head = reader.read(2)
        if len(head) < 2:
            return None
        size = head[1] & 0x7F
        if size == 126:
            size = struct.unpack(">H", reader.read(2))[0]
        elif size == 127:
            size = struct.unpack(">Q", reader.read(8))[0]
        mask = reader.read(4)
        data = reader.read(size)
        repeated = (mask * (size // 4 + 1))[:size]
        plain = int.from_bytes(data, "big") ^ int.from_bytes(repeated, "big")
        return head[0] & 0x0F, plain.to_bytes(size, "big")

    def _write(self, opcode, payload):
        size = len(payload)
        head = bytes([0x80 | opcode])
        if size < 126:
            head += bytes([size])
        elif size < 65536:
            head += bytes([126]) + struct.pack(">H", size)
        else:
            head += bytes([127]) + struct.pack(">Q", size)
        with self._lock:
            self._socket.sendall(head + payload)


def main():
    from emulator import set_up, toggle_session

    gemini = FakeGemini()
    set_up()
    toggle_session()
    gemini.wait_for_session()
    print("Connected.")
    while True:
        try:
            command, _, rest = input("> ").strip().partition(" ")
        except EOFError:
            return
        try:
            if command == "say":
                gemini.say(rest)
                gemini.end_turn()
            elif command == "drop":
                gemini.drop()
                time.sleep(1)
                gemini.wait_for_session()
                print("Reconnected.")
            elif command:
                answer = gemini.call(command, **json.loads(rest or "{}"))
                screen = answer.pop("screen", "")
                print(json.dumps(answer, ensure_ascii=False))
                print(screen)
        except (ValueError, OSError, queue.Empty) as problem:
            print(f"That didn't work: {problem!r}")


if __name__ == "__main__":
    main()
