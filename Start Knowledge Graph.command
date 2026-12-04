#!/bin/bash
# Double-click this file (on a Mac) to start the Personal Knowledge Graph.
# It checks Ollama, downloads any missing models, starts the app and opens it in your browser.
# Keep this window open while you use the app; close it (or press Ctrl+C) to stop.

cd "$(dirname "$0")" || exit 1
PORT="${PORT:-8765}"
OLLAMA_URL="http://127.0.0.1:11434"
MODELS=("qwen3.5:4b" "nomic-embed-text")
APP_URL="http://localhost:$PORT"

say()  { printf '\n\033[1m%s\033[0m\n' "$*"; }
fail() { printf '\n\033[31m%s\033[0m\n\n' "$*"; read -r -p "Press Return to close this window. "; exit 1; }
open_app() { [ -z "$NO_BROWSER" ] && open "$APP_URL"; }

clear
say "Personal Knowledge Graph"

# 1. Python (built into macOS once Apple's command line tools are installed)
if ! python3 -c 'import sys; sys.exit(sys.version_info < (3, 8))' >/dev/null 2>&1; then
  fail "Python 3 isn't ready yet.
- If macOS just asked to install \"command line developer tools\", click Install, wait for it to finish
  (about 5-10 minutes), then double-click this file again.
- Otherwise, install Python from https://www.python.org/downloads/ and try again."
fi

# 2. Ollama: installed and running
if ! curl -s -m 2 "$OLLAMA_URL/api/tags" >/dev/null; then
  if [ -d "/Applications/Ollama.app" ] || [ -d "$HOME/Applications/Ollama.app" ]; then
    say "Starting Ollama…"
    open -a Ollama
    for _ in $(seq 1 30); do curl -s -m 2 "$OLLAMA_URL/api/tags" >/dev/null && break; sleep 1; done
    curl -s -m 2 "$OLLAMA_URL/api/tags" >/dev/null || fail "Ollama didn't start. Open the Ollama app yourself, then double-click this file again."
  else
    open "https://ollama.com/download"
    fail "Ollama isn't installed. Your browser is opening the download page: install Ollama, open it once, then double-click this file again."
  fi
fi
command -v ollama >/dev/null 2>&1 || export PATH="$PATH:/Applications/Ollama.app/Contents/Resources:/usr/local/bin"

# 3. Models: download any that are missing (first time only, about 4.5 GB)
installed="$(curl -s "$OLLAMA_URL/api/tags")"
for m in "${MODELS[@]}"; do
  if ! printf '%s' "$installed" | python3 -c "import sys,json; n=[x['name'] for x in json.load(sys.stdin).get('models',[])]; m=sys.argv[1]; sys.exit(0 if (m in n or m+':latest' in n) else 1)" "$m"; then
    say "Downloading the $m model (first time only; this can take a while)…"
    ollama pull "$m" || fail "Couldn't download $m. Check your internet connection and try again."
  fi
done

# 4. Already running? Just open it.
if curl -s -m 2 "$APP_URL/api/graph" >/dev/null; then
  say "The app is already running. Opening $APP_URL"
  open_app
  exit 0
fi
if lsof -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  fail "Something else is using port $PORT. Close it, or start with another port: open Terminal, drag this file in, and put PORT=8770 in front."
fi

# 5. Start the app and open the browser once it answers
say "Starting the app at $APP_URL"
echo "Keep this window open while you use it. To stop: close this window or press Ctrl+C."
( for _ in $(seq 1 20); do curl -s -m 1 "$APP_URL/api/graph" >/dev/null && { open_app; break; }; sleep 0.5; done ) &
PORT="$PORT" exec python3 server.py
