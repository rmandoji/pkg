#!/bin/sh
# Installs the app on a USB-connected phone (USB debugging on) and copies the model files to it, so the
# phone doesn't have to download 3.1 GB itself. Model files are taken from MODELS_DIR (default ~/android-dev/models).
set -eu
HERE="$(cd "$(dirname "$0")/.." && pwd)"
ADB="${ADB:-$(command -v adb || echo "$HOME/android-dev/sdk/platform-tools/adb")}"
MODELS_DIR="${MODELS_DIR:-$HOME/android-dev/models}"
APK="$HERE/app/build/outputs/apk/release/app-release.apk"
PKG=app.pkg.graph
DEST="/sdcard/Android/data/$PKG/files/models"

"$ADB" get-state >/dev/null || { echo "No phone found. Connect it by USB and allow USB debugging."; exit 1; }
echo "Phone: $("$ADB" shell getprop ro.product.model) ($("$ADB" shell getprop ro.soc.model))"
"$ADB" install -r "$APK"
# Start the app once so Android creates its storage folder.
"$ADB" shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
sleep 2
"$ADB" shell mkdir -p "$DEST"
for f in Qwen3.5-4B-Q4_0.gguf mmproj-Qwen3.5-4B-Q8_0.gguf nomic-embed-text-v1.5.Q8_0.gguf; do
  if [ -f "$MODELS_DIR/$f" ]; then
    remote=$("$ADB" shell stat -c %s "$DEST/$f" 2>/dev/null | tr -d '\r' || echo 0)
    if [ "$remote" = "$(stat -f %z "$MODELS_DIR/$f" 2>/dev/null || stat -c %s "$MODELS_DIR/$f")" ]; then
      echo "$f already on the phone"
    else
      echo "Copying $f..."; "$ADB" push "$MODELS_DIR/$f" "$DEST/$f"
    fi
  else
    echo "$f not in $MODELS_DIR: the app will offer to download it."
  fi
done
"$ADB" shell am force-stop $PKG
"$ADB" shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
echo "Done. The app is starting on the phone."
