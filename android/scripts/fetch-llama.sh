#!/bin/sh
# Downloads the official llama.cpp Android Snapdragon build (CPU + Adreno + Hexagon NPU) and copies the
# parts llama-server needs into app/src/main/jniLibs/arm64-v8a. Run once before building.
set -eu
BUILD="${LLAMA_BUILD:-b13107}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$HERE/app/src/main/jniLibs/arm64-v8a"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

echo "Downloading llama.cpp $BUILD (Android, Snapdragon)..."
curl -fL --progress-bar -o "$TMP/llama.tar.gz" \
  "https://github.com/ggml-org/llama.cpp/releases/download/$BUILD/llama-$BUILD-bin-android-arm64-snapdragon.tar.gz"
tar xzf "$TMP/llama.tar.gz" -C "$TMP"
SRC="$TMP/llama-$BUILD"

rm -rf "$OUT" && mkdir -p "$OUT"
cp "$SRC/bin/llama-server" "$OUT/libllama_server_exe.so"
for lib in libllama-server-impl libllama-common libmtmd libllama libggml libggml-base libggml-cpu \
           libggml-rpc libggml-opencl libggml-hexagon \
           libggml-htp-v73 libggml-htp-v75 libggml-htp-v79 libggml-htp-v81 libggml-htp-v85; do
  cp "$SRC/lib/$lib.so" "$OUT/"
done
echo "$BUILD" > "$HERE/app/src/main/assets/llama-build.txt"
echo "Done: $(ls "$OUT" | wc -l | tr -d ' ') files in $OUT"
