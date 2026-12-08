#!/usr/bin/env python3
"""Writes tvapp/app/src/main/assets/settings_catalog.json: every setting in TV Hub (from the ChoiceRow / SwitchRow /
MinutesRow calls in the source), with its section, key, default, choices and help text. The assistant knows them all
from this file, and CI regenerates it on every build so it never goes stale."""
import json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "tvapp/app/src/main/java/com/example/tvhub")
OUT = os.path.join(ROOT, "tvapp/app/src/main/assets/settings_catalog.json")

files = {f: open(os.path.join(SRC, f), encoding="utf-8").read() for f in sorted(os.listdir(SRC)) if f.endswith(".kt")}

# const vals (Opt.X, Net.CLOUDFLARE, Afr.KEY, SpanishMode.LIVE, ...)
consts = {}
for name, text in files.items():
    for obj in re.finditer(r"object (\w+)\s*\{", text):
        start = obj.end(); depth = 1; i = start
        while i < len(text) and depth:
            depth += {"{": 1, "}": -1}.get(text[i], 0); i += 1
        for m in re.finditer(r'const val (\w+)\s*=\s*"([^"]*)"', text[start:i]):
            consts[f"{obj.group(1)}.{m.group(1)}"] = m.group(2)

def call_text(text, pos):
    depth = 0; i = pos; in_str = False
    while i < len(text):
        c = text[i]
        if c == '"' and text[i - 1] != "\\": in_str = not in_str
        elif not in_str:
            if c == "(": depth += 1
            elif c == ")":
                depth -= 1
                if depth == 0: return text[pos:i + 1]
        i += 1
    return text[pos:]

def split_args(s):
    s = s[s.index("(") + 1:-1]
    out, depth, cur, in_str = [], 0, "", False
    for i, c in enumerate(s):
        if c == '"' and (i == 0 or s[i - 1] != "\\"): in_str = not in_str
        if not in_str:
            if c in "([{": depth += 1
            elif c in ")]}": depth -= 1
            elif c == "," and depth == 0: out.append(cur.strip()); cur = ""; continue
        cur += c
    if cur.strip(): out.append(cur.strip())
    return out

def strval(a):
    a = a.strip()
    named = re.match(r"(\w+)\s*=\s*(.*)$", a, re.S)
    if named and not a.startswith('"'): a = named.group(2).strip()
    m = re.fullmatch(r'"((?:[^"\\]|\\.)*)"', a)
    if m: return m.group(1).replace('\\"', '"')
    parts = [p.strip() for p in a.split("+")]
    vals = []
    for p in parts:
        m = re.fullmatch(r'"((?:[^"\\]|\\.)*)"', p)
        if m: vals.append(m.group(1)); continue
        if p in consts: vals.append(consts[p]); continue
        return None
    return "".join(vals)

rows = []
for name, text in files.items():
    for m in re.finditer(r"\b(ChoiceRow|SwitchRow|MinutesRow)\(", text):
        if text[max(0, m.start() - 4):m.start()] == "fun ": continue
        call = call_text(text, m.start() + len(m.group(1)))
        args = split_args(m.group(1) + call)
        if len(args) < 3: continue
        title, key, default = strval(args[0]), strval(args[1]), args[2].strip()
        if not title or not key: continue
        header = None
        for h in re.finditer(r'SettingsHeader\("([^"]+)"\)', text[:m.start()]): header = h.group(1)
        named = {}
        for a in args[3:]:
            nm = re.match(r"(\w+)\s*=\s*(.*)$", a, re.S)
            if nm: named[nm.group(1)] = nm.group(2)
        row = {"section": header or name.replace(".kt", ""), "title": title, "kind": {"ChoiceRow": "choice", "SwitchRow": "switch", "MinutesRow": "minutes"}[m.group(1)]}
        if m.group(1) == "MinutesRow":
            row["key"] = key + "_s"; row["int_key"] = key
            row["default"] = default
            nums = re.findall(r"\d+", args[3]) if len(args) > 3 else []
            row["choices"] = {n: n + " minutes" for n in nums}
        else:
            row["key"] = key
            d = strval(default)
            row["default"] = d if d is not None else default
            if m.group(1) == "ChoiceRow" and len(args) > 3:
                pairs = re.findall(r'"([^"]*)"\s+to\s+"([^"]*)"', args[3])
                if pairs: row["choices"] = dict(pairs)
                elif "(" in args[3]: row["choices_from"] = args[3][:120]
            pos = [a for a in args[3:] if not re.match(r"\w+\s*=", a)]
            if m.group(1) == "SwitchRow" and pos:
                s = strval(pos[0])
                if s: row["subtitle"] = s
        for k in ("subtitle", "note"):
            if k in named:
                s = strval(named[k])
                if s: row[k] = s
        if m.group(1) == "ChoiceRow" and len(args) > 4 and "note" not in row:
            s = strval(args[4])
            if s: row["note"] = s
        rows.append(row)

# Settings that live outside the standard rows (never secrets: API keys and passwords are not here on purpose).
rows += [
    {"section": "Languages and auto-play", "title": "Subtitles in the Plex player", "kind": "choice", "key": "sub_mode", "default": "forced",
     "choices": {"always": "Always on", "forced": "Only forced (foreign parts)", "off": "Off"}},
    {"section": "Languages and auto-play", "title": "Subtitle language", "kind": "text", "key": "sub_lang", "default": "system", "note": "system = the device's language (default), or an ISO code like en, es, fr."},
    {"section": "Languages and auto-play", "title": "Audio language", "kind": "text", "key": "audio_lang", "default": "system", "note": "system = the device's language (default); an ISO code like en; empty = the file's default track."},
    {"section": "Media Player", "title": "User-Agent for live streams", "kind": "text", "key": "user_agent", "default": "", "note": "Some providers need a specific one. Restart after changing."},
    {"section": "App preferences", "title": "Picture-in-picture when leaving the app", "kind": "switch", "key": "auto_pip", "default": "true"},
    {"section": "Network", "title": "TV Hub server (catalog and online subtitles)", "kind": "text", "key": "hub_server", "default": "", "note": "Address of the server bundle's catalog, e.g. 192.168.1.20:8792. Restart after changing."},
    {"section": "Game server", "title": "Game server", "kind": "text", "key": "game_server", "default": "", "note": "The server bundle's address: lobbies, Minecraft; other services default to it."},
    {"section": "Player Behavior", "title": "LibreTranslate server", "kind": "text", "key": "translate_server", "default": "", "note": "Default: game server port 5000."},
    {"section": "Player Behavior", "title": "AI dubbing server", "kind": "text", "key": "dub_server", "default": "", "note": "Default: game server port 8791."},
    {"section": "Kid Mode", "title": "Kid Mode focus", "kind": "text", "key": "kids_focus", "default": "", "note": "Only content with this word (e.g. PBS). Empty = all kids content."},
    {"section": "Trakt", "title": "Scrobble live TV to Trakt", "kind": "switch", "key": "trakt_scrobble_live", "default": "false"},
]

seen = set(); uniq = []
for r in rows:
    if r["key"] in seen: continue
    seen.add(r["key"]); uniq.append(r)
os.makedirs(os.path.dirname(OUT), exist_ok=True)
json.dump(uniq, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print(f"{len(uniq)} settings -> {os.path.relpath(OUT, ROOT)}")
