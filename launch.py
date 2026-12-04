#!/usr/bin/env python3
"""Start the Personal Knowledge Graph: check Ollama, download missing models, start the app, open the browser.

Used by "Start Knowledge Graph (Windows).bat"; also works on Mac and Linux:  python3 launch.py
Keep the window open while you use the app; close it (or press Ctrl+C) to stop.
"""
import json
import os
import runpy
import shutil
import socket
import subprocess
import sys
import threading
import time
import urllib.request
import webbrowser

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = int(os.environ.get("PORT", "8765"))
OLLAMA = os.environ.get("OLLAMA_HOST_URL", "http://127.0.0.1:11434")
APP_URL = f"http://localhost:{PORT}"
MODELS = ["qwen3.5:4b", "nomic-embed-text"]
NO_BROWSER = bool(os.environ.get("NO_BROWSER"))


def say(msg=""):
    print(msg, flush=True)


def fail(msg):
    say()
    say("PROBLEM: " + msg)
    say()
    sys.exit(1)


def get_json(url, timeout=3):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.load(r)


def ollama_up():
    try:
        get_json(OLLAMA + "/api/tags", timeout=2)
        return True
    except Exception:
        return False


def start_ollama():
    """Start the Ollama app if it is installed. Returns False if it isn't installed."""
    candidates = []
    if sys.platform == "win32":
        base = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Programs", "Ollama")
        candidates = [[os.path.join(base, "ollama app.exe")], [os.path.join(base, "ollama.exe"), "serve"]]
    elif sys.platform == "darwin":
        for app in ("/Applications/Ollama.app", os.path.expanduser("~/Applications/Ollama.app")):
            if os.path.isdir(app):
                subprocess.Popen(["open", "-a", app])
                return True
    exe = shutil.which("ollama")
    if exe:
        candidates.append([exe, "serve"])
    for cmd in candidates:
        if os.path.exists(cmd[0]):
            flags = 0
            if sys.platform == "win32":
                flags = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP
            subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=flags)
            return True
    return False


def pull(model):
    """Download a model through Ollama's API, printing progress."""
    req = urllib.request.Request(OLLAMA + "/api/pull", data=json.dumps({"model": model}).encode(),
                                 headers={"Content-Type": "application/json"})
    last = ""
    with urllib.request.urlopen(req, timeout=3600) as r:
        for line in r:
            if not line.strip():
                continue
            msg = json.loads(line)
            if msg.get("error"):
                raise RuntimeError(msg["error"])
            status, total, done = msg.get("status", ""), msg.get("total"), msg.get("completed")
            text = f"  {status} {done * 100 // total}% of {total / 1e9:.1f} GB" if total and done else f"  {status}"
            if text != last:
                print("\r" + text.ljust(60), end="", flush=True)
                last = text
    say()


def port_in_use():
    with socket.socket() as s:
        s.settimeout(1)
        return s.connect_ex(("127.0.0.1", PORT)) == 0


def open_when_ready():
    for _ in range(40):
        try:
            get_json(APP_URL + "/api/graph", timeout=1)
            if not NO_BROWSER:
                webbrowser.open(APP_URL)
            return
        except Exception:
            time.sleep(0.5)


def main():
    os.chdir(HERE)
    say("Personal Knowledge Graph")
    say("========================")

    # 1. Ollama installed and running
    if not ollama_up():
        say("Starting Ollama...")
        if not start_ollama():
            webbrowser.open("https://ollama.com/download")
            fail("Ollama isn't installed. Your browser is opening the download page: install Ollama, "
                 "then start this again.")
        for _ in range(40):
            if ollama_up():
                break
            time.sleep(1)
        else:
            fail("Ollama didn't start. Open the Ollama app yourself, then start this again.")

    # 2. Models: download any that are missing (first time only)
    names = {m["name"] for m in get_json(OLLAMA + "/api/tags").get("models", [])}
    for m in MODELS:
        if m not in names and m + ":latest" not in names:
            say(f"Downloading the {m} model (first time only; this can take a while)...")
            try:
                pull(m)
            except Exception as e:
                hint = " Ollama may be too old for this model: update it from https://ollama.com/download." \
                    if "newer version" in str(e).lower() or "412" in str(e) else ""
                fail(f"Couldn't download {m}: {e}.{hint} Check your internet connection and try again.")

    # 3. Already running? Just open it.
    try:
        get_json(APP_URL + "/api/graph", timeout=2)
        say(f"The app is already running. Opening {APP_URL}")
        if not NO_BROWSER:
            webbrowser.open(APP_URL)
        return
    except Exception:
        pass
    if port_in_use():
        fail(f"Something else is using port {PORT}. Close it and try again.")

    # 4. Start the app (in this window) and open the browser once it answers
    say()
    say(f"Starting the app at {APP_URL}")
    say("Keep this window open while you use it. To stop: close this window or press Ctrl+C.")
    say()
    threading.Thread(target=open_when_ready, daemon=True).start()
    os.environ["PORT"] = str(PORT)
    runpy.run_path(os.path.join(HERE, "server.py"), run_name="__main__")


if __name__ == "__main__":
    if sys.version_info < (3, 8):
        fail("Python 3.8 or newer is needed. Install it from https://www.python.org/downloads/")
    main()
