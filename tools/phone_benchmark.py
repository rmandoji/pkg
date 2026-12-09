#!/usr/bin/env python3
"""Speed test: can this device run the Personal Knowledge Graph's AI?

Sends the app's real requests (same prompts, model and settings) to Ollama and times each one.
Works on an Android phone in Termux, and on Mac/Windows/Linux.

Phone (Termux):
    pkg install python ollama imagemagick
    termux-wake-lock
    ollama serve > /dev/null 2>&1 &
    python phone_benchmark.py                      # text tests
    python phone_benchmark.py --image photo.jpg    # also time a photo description

Nothing is saved except a results file next to this script.
"""
import argparse
import base64
import json
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request

# ---- The app's own prompts, copied verbatim from index.html (v1.3) ----------------------------
PROMPTS = {
    "EXTRACT_SYSTEM": "You convert text into a knowledge graph made of (subject, predicate, object) triples.\n\nRules:\n- Resolve pronouns and references (\"he\", \"she\", \"they\", \"his wife\", \"the kids\") to the named entity they refer to.\n- Each entity is one distinct real-world thing: a person, place, organization, food, thing, concept or event.\n- Use canonical names. Proper nouns as written (\"New York\"); common nouns in Title Case singular (\"Pizza\", \"Beer\").\n- Split lists into separate triples: \"loves pizza and beer\" -> (Tim, loves, Pizza), (Tim, loves, Beer).\n- Capture relationships that the text clearly states or directly implies. Example: \"his wife's name is Anna and they have 2 kids, Michael and Lina\" ->\n  (Tim, married_to, Anna), (Tim, parent_of, Michael), (Tim, parent_of, Lina), (Anna, parent_of, Michael), (Anna, parent_of, Lina).\n- Do NOT create entities for counts or vague groups (\"2 kids\", \"they\"); express them through the individual entities.\n- Predicates are short lowercase snake_case verb phrases read from subject to object: lives_in, loves, married_to, parent_of, works_at, works_in, born_in, located_in.\n- Use the verb the text actually uses. \"works in Austin\" -> works_in, \"grew up in\" -> grew_up_in, \"studied in\" -> studied_in. Only use lives_in when the text says someone lives somewhere.\n- Places inside other places: \"City, State\" or \"City, Country\" is ONE location plus a containment fact. Link the person only to the most specific place, then add (City, located_in, State).\n  Example: \"Anna works in Austin, TX, at Dell\" ->\n  (Anna, works_in, Austin), (Anna, works_at, Dell), (Austin, located_in, Texas).\n  Example: \"Dana was born in Denver, CO\" -> (Dana, born_in, Denver), (Denver, located_in, Colorado).\n  Never produce both (Anna, works_in, Austin) and (Anna, works_in, Texas).\n  Whenever a state, region or country follows a city, you MUST output the (City, located_in, ...) fact; do not drop it.\n- Write abbreviations of places out in full: \"CT\" -> \"Connecticut\", \"NYC\" -> \"New York\", \"SF\" -> \"San Francisco\", \"UK\" -> \"United Kingdom\".\n- Traits of a person (gender, nationality, diet, profession) are facts with a short value as the object:\n  \"Mike and Jose are male, Kathy is female\" -> (Mike, gender, Male), (Jose, gender, Male), (Kathy, gender, Female).\n  \"Lina is a vegetarian nurse\" -> (Lina, diet, Vegetarian), (Lina, profession, Nurse).\n  Never use True, False, Yes or No as an object.\n- Do not invent facts that are not supported by the text.\n- If an entity matches one in the \"Known entities\" list, reuse that exact name.\n- Every subject and object in triples must also appear in entities.",
    "INSIGHT_SYSTEM": "You enrich a personal knowledge graph with interesting, TRUE insights.\nWork through the entities by type and use only these patterns:\n\nPLACES (cities, states, countries):\n- Its containing region: (New York, located_in, New York State), (Austin, located_in, Texas), (Lyon, located_in, France).\n  Skip this if the graph already has a located_in fact for that place.\n- One or two famous things based there: a major sports team or a landmark.\n  (New York Yankees, based_in, New York), (Statue of Liberty, located_in, New York).\n\nORGANIZATIONS (companies, teams, universities):\n- Its industry: (Airbus, industry, Aerospace), (JPMorgan Chase, industry, Investment Banking).\n- Its headquarters city, ONLY if you are certain from general knowledge.\n\nFOOD / THINGS / CONCEPTS:\n- Origin or category: (Pizza, originated_in, Italy), (Beer, made_from, Barley).\n\nPEOPLE: only strict family logic from the existing facts, e.g. two people with the same parent -> (Lina, sibling_of, Michael).\nNever infer where a person lives, works or is based, and never guess tastes, opinions or plans.\n\nRules:\n- World knowledge must be true on its own. The user's facts say nothing about where a company is headquartered or\n  what a place contains, so do NOT let other facts in the graph (e.g. many people living in New York) influence it.\n- Every insight must include at least one entity that is ALREADY in the graph, using that entity's exact name.\n- Never repeat or rephrase an existing fact.\n- Use \"New York State\" / \"Washington State\" for states that share a name with a city.\n- Predicates: short lowercase snake_case (located_in, based_in, headquartered_in, industry, originated_in, made_from, sibling_of, known_for).\n- \"reason\": one short sentence explaining why it is true.\n- Propose at most MAX insights, spread across different entities.",
    "FACT_RULES": "You answer questions using facts from the user's personal knowledge graph.\nRules:\n1. Each fact is only about the people and things it names. Never apply a fact about one person to anyone else,\n   not a spouse, child, sibling or friend. \"Matt visited Italy\" says nothing about Ava; \"Kathy lives in New York\"\n   says nothing about her brother.\n2. Answer only from the listed facts. If no fact states the answer for that exact person, say the graph doesn't say;\n   you may mention a relative's fact, clearly as the relative's.\n3. Every listed fact is true, including those marked (inferred): they come from the user's own facts and photos or from\n   well-known general knowledge. When the answer rests on an inferred fact or a photo, say so briefly.\n4. \"Who's who\" lines were worked out exactly from the family facts: trust them.\n5. When a question is about several people, answer for each of them.\n6. Be concise and write natural sentences. Don't give advice or suggestions. Don't cite fact numbers like [1].",
    "DESCRIBE_PROMPT": "Describe this image so the details can be added to a personal knowledge graph.\nCover, as plain sentences:\n- People: how many, what they are doing, clothing or items that identify a team, brand or place.\n- Objects and food that stand out.\n- Setting: indoors/outdoors, type of place, and the specific place if a sign, landmark or text makes it clear.\n- Any readable text (signs, screens, labels, jerseys, menus), quoted exactly.\n- If it is a screenshot: which app or website it is, and the main information shown.\n  A location shown inside an app or website (delivery address, \"Deliver to\", weather city, map pin, account region)\n  is a setting on the screen, NOT where the image was taken. Report it as \"the page shows a delivery location of …\".\nOnly state what is visible. Say \"unclear\" rather than guessing."
}
ENTITY_TYPES = ["person", "place", "organization", "food", "thing", "concept", "event", "other"]
EXTRACT_SCHEMA = {
    "type": "object",
    "properties": {
        "entities": {"type": "array", "items": {"type": "object",
            "properties": {"name": {"type": "string"}, "type": {"type": "string", "enum": ENTITY_TYPES}},
            "required": ["name", "type"]}},
        "triples": {"type": "array", "items": {"type": "object",
            "properties": {"subject": {"type": "string"}, "predicate": {"type": "string"}, "object": {"type": "string"}},
            "required": ["subject", "predicate", "object"]}},
    },
    "required": ["entities", "triples"],
}
INSIGHT_SCHEMA = {
    "type": "object",
    "properties": {"insights": {"type": "array", "items": {"type": "object",
        "properties": {"subject": {"type": "string"}, "predicate": {"type": "string"}, "object": {"type": "string"},
                       "subject_type": {"type": "string", "enum": ENTITY_TYPES},
                       "object_type": {"type": "string", "enum": ENTITY_TYPES}, "reason": {"type": "string"}},
        "required": ["subject", "predicate", "object", "subject_type", "object_type", "reason"]}}},
    "required": ["insights"],
}

# ---- Sample data shaped like a real graph ------------------------------------------------------
KNOWN = ["Tim", "Anna", "Michael", "Lina", "New York", "New York State", "Pizza", "Beer", "Barley", "Italy",
         "Austin", "Texas", "Dell", "New York Yankees", "Jose", "Mexico City", "Kathy", "Boeing", "Stamford",
         "Connecticut"]
FACTS = ["Tim lives in New York", "Tim loves Pizza", "Tim loves Beer", "Tim married to Anna", "Tim parent of Michael",
         "Tim parent of Lina", "Anna parent of Michael", "Anna parent of Lina", "Anna works in Austin",
         "Austin located in Texas", "Anna works at Dell", "Lina supports New York Yankees", "Jose sibling of Anna",
         "Jose lives in Mexico City", "Kathy works at Boeing", "Kathy works in Stamford",
         "Stamford located in Connecticut"]
EMBED_TEXTS = FACTS + ["Tim lives in New York, he loves pizza and beer.", "Jose is Anna's brother."]

# "Fine" and "too slow" limits in seconds, and what a 2024 M4 Mac mini (16 GB) took.
TARGETS = {
    "Answer a question":     (10, 20, "1.5 s"),
    "Extract facts":         (30, 60, "13-14 s"),
    "Suggest insights":      (120, 180, "28 s"),
    "Embed 19 sentences":    (5, 15, "0.2 s"),
    "Describe a photo":      (120, 180, "10 s"),
}


def post(host, path, body, timeout=900):
    req = urllib.request.Request(host + path, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


def get(host, path):
    with urllib.request.urlopen(host + path, timeout=5) as r:
        return json.load(r)


def chat(host, model, system, user, fmt=None, images=None, num_predict=2048):
    """Same settings the app uses: no thinking, temperature 0, output cap."""
    msg = {"role": "user", "content": user}
    if images:
        msg["images"] = images
    body = {"model": model, "stream": False, "think": False, "keep_alive": "10m",
            "options": {"temperature": 0, "num_predict": num_predict},
            "messages": ([{"role": "system", "content": system}] if system else []) + [msg]}
    if fmt:
        body["format"] = fmt
    t0 = time.time()
    r = post(host, "/api/chat", body)
    r["_wall"] = time.time() - t0
    return r


def rates(r):
    ns = 1e9
    pe, pd = r.get("prompt_eval_count", 0), r.get("prompt_eval_duration", 0) / ns
    ec, ed = r.get("eval_count", 0), r.get("eval_duration", 0) / ns
    return (f"read {pe} tokens at {pe / pd:.0f}/s, wrote {ec} at {ec / ed:.1f}/s" if pd and ed else "")


def valid_json(text, key):
    try:
        return len(json.loads(text).get(key, []))
    except Exception:
        return None


def device_name():
    try:
        out = subprocess.run(["getprop", "ro.product.model"], capture_output=True, text=True, timeout=3).stdout.strip()
        if out:
            return out
    except Exception:
        pass
    return f"{platform.system()} {platform.machine()}"


def prepare_image(path):
    """Shrink to 1024 px like the app does (needs ImageMagick); otherwise send as is."""
    tool = shutil.which("magick") or shutil.which("convert")
    if tool:
        out = os.path.join(tempfile.gettempdir(), "pkg-bench.jpg")
        cmd = [tool, path, "-auto-orient", "-resize", "1024x1024>", "-quality", "88", out]
        if subprocess.run(cmd, capture_output=True).returncode == 0:
            return out, "resized to 1024 px"
    size = os.path.getsize(path) / 1e6
    if size < 0.5:
        return path, "small file, sent as is"
    return path, f"NOT resized ({size:.1f} MB; run 'pkg install imagemagick' for a fair test)"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--host", default=os.environ.get("OLLAMA_HOST_URL", "http://127.0.0.1:11434"))
    ap.add_argument("--model", default="qwen3.5:4b")
    ap.add_argument("--embed", default="nomic-embed-text")
    ap.add_argument("--image", help="a photo to describe (optional)")
    ap.add_argument("--runs", type=int, default=3, help="how many times to repeat fact extraction (heat check)")
    a = ap.parse_args()

    lines = []
    def say(s=""):
        print(s, flush=True)
        lines.append(s)

    try:
        version = get(a.host, "/api/version").get("version", "?")
        names = {m["name"] for m in get(a.host, "/api/tags").get("models", [])}
    except Exception as e:
        sys.exit(f"Can't reach Ollama at {a.host} ({e}).\nStart it first:  ollama serve > /dev/null 2>&1 &")
    missing = [m for m in (a.model, a.embed) if m not in names and m + ":latest" not in names]
    if missing:
        sys.exit("Download the models first:  " + "  &&  ".join(f"ollama pull {m}" for m in missing))
    try:
        major, minor = (int(x) for x in version.split(".")[:2])
        if (major, minor) < (0, 30):
            say(f"WARNING: Ollama {version} may be too old for {a.model} (needs 0.30 or newer).")
    except ValueError:
        pass

    show = post(a.host, "/api/show", {"model": a.model})
    d = show.get("details", {})
    say(f"Device: {device_name()}   Ollama {version}")
    say(f"Model:  {a.model} ({d.get('quantization_level', '?')}, {d.get('format', '?')})   Embeddings: {a.embed}")
    say(f"Date:   {time.strftime('%Y-%m-%d %H:%M')}")
    say("")

    results = {}
    write_speeds = []
    def record(name, secs, detail):
        fine, slow, mac = TARGETS[name]
        verdict = "fine" if secs <= fine else ("slow" if secs <= slow else "TOO SLOW")
        results.setdefault(name, []).append(secs)
        say(f"  {secs:6.1f} s  {verdict:9}  {detail}")

    say("Loading the model (first request includes loading it into memory)...")
    r = chat(a.host, a.model, None, "Say OK.", num_predict=5)
    say(f"  {r['_wall']:6.1f} s  (load {r.get('load_duration', 0) / 1e9:.1f} s)")

    say("\nAnswer a question  (app: 'Ask the graph')")
    r = chat(a.host, a.model, PROMPTS["FACT_RULES"],
             "Facts:\n" + "\n".join(f"[{i + 1}] {f}" for i, f in enumerate(FACTS)) + "\n\nQuestion: Where does Lina's father live?")
    record("Answer a question", r["_wall"], f"{rates(r)}  -> {r['message']['content'].strip()[:70]!r}")

    say(f"\nExtract facts  (app: 'Extract & add to graph'), {a.runs} runs to check for heat slowdown")
    text = "Tim lives in New York, he loves pizza and beer, his wife's name is Anna and they have 2 kids, Michael and Lina."
    for i in range(a.runs):
        r = chat(a.host, a.model, PROMPTS["EXTRACT_SYSTEM"], f"Known entities: {', '.join(KNOWN)}\n\nText:\n{text}", fmt=EXTRACT_SCHEMA)
        n = valid_json(r["message"]["content"], "triples")
        if r.get("eval_duration"):
            write_speeds.append(r["eval_count"] / (r["eval_duration"] / 1e9))
        record("Extract facts", r["_wall"], f"run {i + 1}: {rates(r)}, " + (f"{n} facts" if n is not None else "INVALID JSON"))

    say("\nSuggest insights  (app: 'Suggest insights')")
    r = chat(a.host, a.model, PROMPTS["INSIGHT_SYSTEM"].replace("MAX", "10"),
             "Entities: " + ", ".join(KNOWN) + "\n\nExisting facts:\n" + "\n".join("- " + f for f in FACTS), fmt=INSIGHT_SCHEMA)
    n = valid_json(r["message"]["content"], "insights")
    record("Suggest insights", r["_wall"], f"{rates(r)}, " + (f"{n} ideas" if n is not None else "INVALID JSON"))

    say("\nEmbed 19 sentences  (app: every new fact, and every question)")
    t0 = time.time()
    post(a.host, "/api/embed", {"model": a.embed, "input": ["search_document: " + t for t in EMBED_TEXTS]})
    t0b = time.time()
    post(a.host, "/api/embed", {"model": a.embed, "input": ["search_document: " + t for t in EMBED_TEXTS]})
    record("Embed 19 sentences", time.time() - t0b, f"(first call incl. loading: {t0b - t0:.1f} s)")

    if a.image:
        say("\nDescribe a photo  (app: 'Describe & suggest facts', first step)")
        path, note = prepare_image(os.path.expanduser(a.image))
        with open(path, "rb") as f:
            b64 = base64.b64encode(f.read()).decode()
        r = chat(a.host, a.model, None, PROMPTS["DESCRIBE_PROMPT"], images=[b64], num_predict=1024)
        record("Describe a photo", r["_wall"], f"{note}; {rates(r)}")
        say("  First words: " + r["message"]["content"].strip().replace("\n", " ")[:160])
    else:
        say("\n(Photo test skipped: add --image path/to/photo.jpg to include it.)")

    say("\n" + "=" * 72)
    say(f"{'Task':22} {'This device':>14}  {'Fine if under':>13}  {'Mac mini M4':>12}")
    say("(Mac mini M4, 16 GB, Dec 2026, same script)")
    for name, (fine, slow, mac) in TARGETS.items():
        if name in results:
            v = results[name]
            shown = f"{v[0]:.0f} s" if len(v) == 1 else f"{min(v):.0f}-{max(v):.0f} s"
            say(f"{name:22} {shown:>14}  {str(fine) + ' s':>13}  {mac:>12}")
    ws = write_speeds
    if len(ws) > 1:
        drop = 1 - ws[-1] / ws[0]
        say(f"\nHeat: writing speed went from {ws[0]:.1f} to {ws[-1]:.1f} tokens/s over {len(ws)} runs"
            + (f" ({drop:.0%} slower: the device is throttling)." if drop > 0.2 else " (steady)."))
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), f"benchmark-{device_name().replace(' ', '-')}.txt")
    with open(out, "w") as f:
        f.write("\n".join(lines) + "\n")
    say(f"\nSaved to {out}")


if __name__ == "__main__":
    main()
