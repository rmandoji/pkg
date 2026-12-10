# Locally Generated Personal Knowledge Graph

A local web app that turns plain text and photos into a knowledge graph, using models running on your own machine through [Ollama](https://ollama.com). Nothing leaves your computer.

One multimodal model, **qwen3.5:4b**, reads both text and photos, plus a small embedding model for search.

- **Add knowledge:** type something like *"Tim lives in New York, he loves pizza and beer, his wife's name is Anna and they have 2 kids, Michael and Lina."* An LLM breaks it into facts (Tim → lives in → New York, Tim → married to → Anna, …) and they appear as an interactive graph.
- **Drag nodes** anywhere; edges stretch, and positions are saved.
- **Ask the graph:** every fact is embedded, so you can ask questions in plain English. The app retrieves the closest facts and an LLM answers from them only (RAG).
- **✨ Suggest insights:** the LLM proposes new links from general knowledge and logic (e.g. *New York → located in → New York State*, *Lina → sibling of → Michael*). A second pass fact-checks them, and you choose which to keep.
- **📷 Add a photo:** a vision model describes the photo, the description is turned into facts, and the photo becomes a thumbnail node linked to the people and places in it.
- **🧭 Connect travel:** works out where places are (landmark → city → region → country) and who visited where, so *"Has Michael been to Italy?"* works from a photo of Michael in Pisa.

## Requirements

- macOS, Linux or Windows 10/11 with **Python 3.8+** (standard library only, no packages to install; Macs have it once Apple's command line tools are installed)
- **[Ollama](https://ollama.com/download)** 0.30 or newer
- About **4.5 GB of disk** for the models and **8 GB+ of RAM** (16 GB recommended). Expect 6–9 GB in use while the model is loaded; it stays loaded for 10 minutes after the last request, so there's no reload between steps.

## Setup on a Mac (no coding needed)

1. **Install Ollama** from [ollama.com/download](https://ollama.com/download): open the downloaded file, drag Ollama to Applications, and open it once.
2. **Download this app:** on the [Releases page](../../releases), click **Source code (zip)** under the latest version, then double-click the zip to unpack it. Move the folder somewhere permanent, such as Documents.
3. **Double-click `Start Knowledge Graph.command`** in that folder. A Terminal window opens and:
   - starts Ollama if it isn't running,
   - downloads the two models the first time (about 4.5 GB, so give it a while),
   - starts the app and opens it in your browser at **http://localhost:8765**.

   Keep that window open while you use the app. To stop, close the window.

**The first time, macOS may refuse to open the file** ("Apple could not verify…"), because it was downloaded from the internet and isn't signed by an Apple-registered developer. Click **Done**, then open **System Settings → Privacy & Security**, scroll down to the message about *Start Knowledge Graph.command*, click **Open Anyway**, and confirm. You only need to do this once.

**If macOS asks to install "command line developer tools"**, click **Install**, wait for it to finish (5–10 minutes), then double-click the file again. This gives your Mac the Python it needs to run the app.

Next time, just double-click `Start Knowledge Graph.command` again; your graph is right where you left it.

## Setup on Windows (no coding needed)

1. **Install Ollama** from [ollama.com/download](https://ollama.com/download) (Windows version) and run the installer. Ollama 0.30 or newer is needed; if you already have it, update it.
2. **Install Python** from [python.org/downloads/windows](https://www.python.org/downloads/windows/). On the installer's first screen, **tick "Add python.exe to PATH"**, then click Install Now.
3. **Download this app:** on the [Releases page](../../releases), click **Source code (zip)** under the latest version. Right-click the zip, choose **Extract All…**, and put the folder somewhere permanent, such as Documents.
4. **Double-click `Start Knowledge Graph (Windows).bat`** in that folder. A black window opens and:
   - starts Ollama if it isn't running,
   - downloads the two models the first time (about 3.6 GB),
   - starts the app and opens it in your browser at **http://localhost:8765**.

   Keep that window open while you use the app. To stop, close the window.

**If Windows shows "Windows protected your PC"**, click **More info**, then **Run anyway**. This appears because the file was downloaded and isn't signed. You only need to do this once.

The app runs best on a PC with **16 GB of memory**. It also runs without a graphics card, but answers and photo descriptions take noticeably longer.

## Setup from Terminal (Mac, Linux, Windows)

On any system you can also run `python3 launch.py` (Windows: `py launch.py`), which does what the double-click launchers do. Or do it by hand:

1. Install Ollama, then pull the two models:

   ```bash
   ollama pull qwen3.5:4b
   ollama pull nomic-embed-text
   ```

   | Model | Used for | Download |
   |---|---|---|
   | `qwen3.5:4b` | Describing photos, extracting facts, insights, fact-checking, answers | 4.0 GB |
   | `nomic-embed-text` | Embeddings for search | 0.3 GB |

2. Start the app:

   ```bash
   python3 server.py
   ```

3. Open **http://localhost:8765**.

The model dropdowns at the top of the page list whatever you have installed, so you can try other models. Photos need a model that can read images (Ollama lists it with the "vision" capability); the app tells you if the chosen one can't.

## Android app (runs on the phone's NPU)

`android/` holds an Android app that runs the same knowledge graph entirely on the phone, with the model on the **Snapdragon Hexagon NPU** instead of the CPU. It shows the same `index.html` (copied in at build time) and answers its Ollama calls with [llama.cpp](https://github.com/ggml-org/llama.cpp)'s official Snapdragon build, so prompts and results match the desktop app.

- **Phones:** Snapdragon 8 Gen 2 or newer (Hexagon v73+); built and tuned for the Snapdragon 8 Elite. Android 12 or newer. About 4 GB free storage.
- **Models:** the same Qwen3.5 4B in Q4_0 (the NPU computes Q4_0; Ollama's default Q4_K_M would fall back to the CPU), its photo reader, and nomic-embed-text v1.5. 3.1 GB, downloaded by the app on first start or copied over USB.
- **Speed test:** menu > *Speed test (CPU vs NPU)* runs the same requests as `tools/phone_benchmark.py`, on the NPU and optionally on the CPU, and compares them with the Termux results you paste in.
- **Switch NPU/CPU:** menu > *Models & engine*.

Build it on a Mac (JDK 17 and the Android SDK; no NDK or Docker needed):

```bash
cd android
./scripts/fetch-llama.sh            # llama.cpp b13107, Android Snapdragon build
./gradlew assembleRelease           # -> app/build/outputs/apk/release/app-release.apk
./scripts/install-to-phone.sh       # installs it, and copies models from ~/android-dev/models if you have them
```

| File | What it is |
|---|---|
| `android/app/src/main/java/app/pkg/graph/Engine.kt` | Starts llama-server on the NPU (`--device HTP0`) or CPU |
| `android/app/src/main/java/app/pkg/graph/OllamaShim.kt` | Turns the app's Ollama calls into llama-server calls |
| `android/app/src/main/java/app/pkg/graph/AppServer.kt` | The phone's `server.py`: serves the page, saves the graph and photos |
| `android/app/src/main/assets/bench.html` | The CPU vs NPU speed test |
| `android/scripts/gen-bench-data.py` | Copies the prompts from `tools/phone_benchmark.py` into the speed test |

## Where your data lives

| What | Where |
|---|---|
| Entities, facts, embeddings, node positions | `graph.json` (created on first save) |
| Photos you add | `photos/` |

Both stay on your machine and are excluded from git by `.gitignore`. To start over, delete them, or use **Clear graph** in the app.

## Files

| File | What it is |
|---|---|
| `index.html` | The app (single page, no build step) |
| `server.py` | Serves the page, saves `graph.json` and photos, and forwards requests to Ollama |
| `compare.html` | Side-by-side comparison of two vision models on the same images: http://localhost:8765/compare.html |
| `Start Knowledge Graph.command` | Mac launcher: double-click to check Ollama, download models, start the app and open it |
| `Start Knowledge Graph (Windows).bat` | Windows launcher: double-click; runs `launch.py` |
| `launch.py` | Checks Ollama, downloads missing models, starts the app and opens the browser |
| `lib/vis-network.min.js` | Graph drawing library ([vis-network](https://github.com/visjs/vis-network) 9.1.9, Apache-2.0 / MIT), bundled so the app works offline |

## Settings

`server.py` reads these environment variables:

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8765` | Port the app is served on |
| `OLLAMA_HOST_URL` | `http://127.0.0.1:11434` | Where Ollama is running |

The server only accepts connections from your own machine (`127.0.0.1`) and has no login, so don't expose it to a network as is.

## Tips and limits

- **Captions matter for photos.** The vision model can't tell who people are; write who is in the photo and where (e.g. *"Tim and Lina at a Yankees game"*).
- **iPhone HEIC photos** aren't supported by browsers; export them as JPEG first.
- **Review before adding.** Small local models sometimes misread or invent details, especially on dense screenshots. Insights and photo facts are shown as a checklist so you can untick anything wrong.
- **Inferred facts** are drawn as dashed gold edges ✨, and facts from photos as dotted teal edges 📷, so you can tell them apart from what you typed.
