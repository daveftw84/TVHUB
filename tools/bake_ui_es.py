#!/usr/bin/env python3
"""Pre-translates TV Hub's menus into Spanish once, at build time, so the app never needs AI for its own text.

Reads tvapp/app/src/main/assets/ui_strings.json (every English text the app can show) and adds the missing ones to
ui_es.json, translated by Claude Haiku 5.5 (about 3 US cents for the whole app; later runs only translate new text).
Needs ANTHROPIC_API_KEY. CI runs it before each build when the repository has that secret.

    pip install anthropic && ANTHROPIC_API_KEY=... python3 tools/bake_ui_es.py
"""
import json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "tvapp/app/src/main/assets")
STRINGS = os.path.join(ASSETS, "ui_strings.json")
OUT = os.path.join(ASSETS, "ui_es.json")
BATCH = 120

SYSTEM = (
    "You translate the interface of TV Hub, a TV app (live TV, Plex, Trakt, YouTube, games), from English to natural "
    "Latin American Spanish, the way Android TV and streaming apps word their Spanish menus. Return one translation per "
    "input, same order, in the array es. Keep {0}, {1}... placeholders, emoji, symbols (▶ ⋯ ‹ ›), line breaks and product "
    "names (TV Hub, Plex, Trakt, YouTube, Netflix, Xtream Codes, Fire TV, Shield, IMDb, TVDB, Claude, Ring, Moonlight) "
    "exactly. Short English stays short (buttons). Use 'tú'. If an input is code, a URL or not English, return it unchanged."
)
SCHEMA = {"type": "object", "properties": {"es": {"type": "array", "items": {"type": "string"}}},
          "required": ["es"], "additionalProperties": False}
PH = re.compile(r"\{\d+\}")


def main():
    if not os.environ.get("ANTHROPIC_API_KEY"):
        print("ANTHROPIC_API_KEY not set: skipping (the app translates missing menu text on the device).")
        return 0
    import anthropic
    client = anthropic.Anthropic()
    strings = json.load(open(STRINGS, encoding="utf-8"))
    es = json.load(open(OUT, encoding="utf-8")) if os.path.exists(OUT) else {}
    missing = [s for s in strings if s not in es and re.search(r"[A-Za-z]{2}", s)]
    print(f"{len(missing)} texts to translate")
    done = 0
    for i in range(0, len(missing), BATCH):
        batch = missing[i:i + BATCH]
        try:
            r = client.messages.create(
                model="claude-haiku-5-5", max_tokens=32000,
                output_config={"effort": "low", "format": {"type": "json_schema", "schema": SCHEMA}},
                system=SYSTEM, messages=[{"role": "user", "content": json.dumps(batch, ensure_ascii=False)}])
        except anthropic.APIError as e:
            print("batch failed:", e, file=sys.stderr)
            continue
        if r.stop_reason == "refusal":
            continue
        text = "".join(b.text for b in r.content if b.type == "text")
        try:
            out = json.loads(text)["es"]
        except (ValueError, KeyError):
            continue
        if len(out) != len(batch):
            continue
        for en, tr in zip(batch, out):
            # Only keep translations whose placeholders match, so the app can fill them in.
            if tr.strip() and sorted(PH.findall(en)) == sorted(PH.findall(tr)):
                es[en] = tr
                done += 1
        json.dump(es, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=0, sort_keys=True)
    print(f"translated {done}; ui_es.json now has {len(es)} texts")
    return 0


if __name__ == "__main__":
    sys.exit(main())
