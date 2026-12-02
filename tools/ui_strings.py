#!/usr/bin/env python3
"""Writes tvapp/app/src/main/assets/ui_strings.json: every piece of English text TV Hub can show (string literals in the
source, with $name / ${...} turned into {0}, {1} ...). The Spanish interface translates only these, so titles, channel
names and other content are never translated. CI regenerates it on every build."""
import json, os, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "tvapp/app/src/main/java/com/example/tvhub")
OUT = os.path.join(ROOT, "tvapp/app/src/main/assets/ui_strings.json")
# Files whose strings go to servers or Claude, not the screen.
SKIP_FILES = {"PlexIndex.kt", "TraktApi.kt", "PlexApi.kt", "XtreamApi.kt", "M3uParser.kt", "Epg.kt", "YouTube.kt", "Net.kt", "UiLang.kt"}

def template(lit):
    out, n, i = "", 0, 0
    while i < len(lit):
        if lit.startswith("${", i):
            depth, j = 0, i + 1
            while j < len(lit):
                if lit[j] == "{": depth += 1
                elif lit[j] == "}":
                    depth -= 1
                    if depth == 0: break
                j += 1
            out += "{%d}" % n; n += 1; i = j + 1; continue
        m = re.match(r"\$[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*", lit[i:])
        if m and lit[i] == "$":
            out += "{%d}" % n; n += 1; i += m.end(); continue
        out += lit[i]; i += 1
    return out.replace('\\"', '"').replace("\\n", "\n").replace("\\$", "$")

def literals(s):
    i = 0
    while i < len(s):
        if s.startswith('"""', i):
            j = s.find('"""', i + 3); i = j + 3 if j > 0 else len(s); continue
        if s[i] == '"':
            j, depth = i + 1, 0
            while j < len(s):
                c = s[j]
                if c == "\\": j += 2; continue
                if s.startswith("${", j): depth += 1; j += 2; continue
                if c == "}" and depth: depth -= 1
                elif c == '"' and not depth: break
                elif c == "\n" and not depth: break
                j += 1
            yield s[i + 1:j]; i = j + 1; continue
        if s.startswith("//", i):
            i = s.find("\n", i); i = len(s) if i < 0 else i; continue
        i += 1

out = set()
for f in sorted(os.listdir(SRC)):
    if not f.endswith(".kt") or f in SKIP_FILES: continue
    text = open(os.path.join(SRC, f), encoding="utf-8").read()
    text = "\n".join(l for l in text.splitlines() if not l.lstrip().startswith(("import ", "package ", "*", "/*", "Log.")))
    for lit in literals(text):
        t = template(lit).strip()
        letters = re.sub(r"\{\d+\}", "", t)
        if not re.search(r"[A-Za-z]{2,}", letters): continue
        if re.match(r"^(https?:|/|\(\?|\^|SELECT|INSERT|UPDATE|CREATE|DELETE|application/|text/|image/|video/|audio/)", t): continue
        if re.fullmatch(r"[a-z0-9_.\-:]+", letters.strip()): continue          # keys, ids, codes
        if re.fullmatch(r"[A-Za-z0-9_.\-]+\.[a-z]{2,4}", t): continue          # file names
        if re.search(r"<[A-Za-z/]|^[&@?#%]|[=&](?!\s)|^[a-z]+[A-Z]|/[a-z]+/|\burn:", t): continue    # markup, query strings, camelCase ids, paths
        if " " not in letters.strip() and not re.match(r"^\W*[A-Z][a-z]", letters.strip()): continue   # single tokens must look like a Word
        if "\\\\" in lit or re.search(r"\\[dswbS]", lit): continue             # regexes
        out.add(t)
json.dump(sorted(out), open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
print(f"{len(out)} UI strings -> {os.path.relpath(OUT, ROOT)}")
