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

- macOS, Linux or Windows with **Python 3.8+** (standard library only, no packages to install)
- **[Ollama](https://ollama.com/download)**, running
- About **4.5 GB of disk** for the models and **8 GB+ of RAM** (16 GB recommended). Expect 6–9 GB in use while the model is loaded; it stays loaded for 10 minutes after the last request, so there's no reload between steps.

## Setup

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
