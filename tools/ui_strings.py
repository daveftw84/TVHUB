#!/usr/bin/env python3
"""Writes tvapp/app/src/main/assets/ui_strings.json: every piece of English text TV Hub can show (string literals in the
source, with $name / ${...} turned into {0}, {1} ...). The Spanish interface translates only these, so titles, channel
names and other content are never translated. CI regenerates it on every build."""
import json, os, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "tvapp/app/src/main/java/com/example/tvhub")
OUT = os.path.join(ROOT, "tvapp/app/src/main/assets/ui_strings.json")
# Files whose strings go to servers or Claude, not the screen.
SKIP_FILES = {"PlexIndex.kt", "TraktApi.kt", "PlexApi.kt", "XtreamApi.kt", "M3uParser.kt", "Epg.kt", "YouTube.kt", "Net.kt", "UiLang.kt",
              "AssistantActions.kt", "SceneContext.kt", "GameSetup.kt"}   # the last three: tool results and context for Claude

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

def scan_string(s, i):
    """s[i] is the opening quote of a one-line string: the index of its closing quote (templates may hold strings)."""
    j = i + 1
    while j < len(s):
        c = s[j]
        if c == "\\": j += 2; continue
        if s.startswith("${", j): j = scan_expr(s, j + 2); continue
        if c == '"' or c == "\n": return j
        j += 1
    return j

def scan_expr(s, j):
    """j is just after "${": the index after its closing brace (lambdas and strings inside count)."""
    depth = 1
    while j < len(s):
        c = s[j]
        if c == '"':
            if s.startswith('"""', j):
                k = s.find('"""', j + 3); j = k + 3 if k >= 0 else len(s); continue
            j = scan_string(s, j) + 1; continue
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return j + 1
        j += 1
    return j

def literals(s):
    """(start, text) of every string literal in Kotlin source s."""
    i = 0
    while i < len(s):
        if s.startswith('"""', i):
            j = s.find('"""', i + 3); i = j + 3 if j > 0 else len(s); continue
        if s[i] == "'":
            m = re.match(r"'(\\.|[^'\\\n])'", s[i:])
            if m: i += m.end(); continue
        if s[i] == '"':
            j = scan_string(s, i)
            yield i, s[i + 1:j]; i = j + 1; continue
        if s.startswith("//", i):
            i = s.find("\n", i); i = len(s) if i < 0 else i; continue
        i += 1

# Text that goes to Claude (prompts, tool descriptions, data for it) or to the network, never to the screen: what
# comes just before the literal.
NOT_SHOWN = re.compile(r"(\.system\(|\.addUserMessage\(|\btool\(\s*\"\w+\",|\bprop\(\s*\"\w+\",|\"description\"\s+to|"
                       r"\.put\(\s*\"\w+\",|\b[A-Z_]*(SYSTEM|PROMPT)[A-Z_]*\s*=|\b\w*[pP]rompt\w*\s*=|\binstructions?\s*=)\s*$")

out = set()
for f in sorted(os.listdir(SRC)):
    if not f.endswith(".kt") or f in SKIP_FILES: continue
    text = open(os.path.join(SRC, f), encoding="utf-8").read()
    text = "\n".join(l for l in text.splitlines() if not l.lstrip().startswith(("import ", "package ", "*", "/*", "Log.")))
    # Texts split over several lines ("..." +\n "...") are shown whole, so they're translated whole.
    text = re.sub(r'(?<!\\)"[ \t]*\+[ \t]*\n?[ \t]*"(?!")', "", text)
    for at, lit in literals(text):
        if NOT_SHOWN.search(text[max(0, at - 80):at]): continue
        t = template(lit).strip()
        letters = re.sub(r"\{\d+\}", "", t)
        if not re.search(r"[A-Za-z]{2,}", letters): continue
        if re.match(r"^(https?:|/|\(\?|\^|SELECT|INSERT|UPDATE|CREATE|DELETE|application/|text/|image/|video/|audio/)", t): continue
        if re.fullmatch(r"[a-z0-9_.\-:]+", letters.strip()): continue          # keys, ids, codes
        if re.fullmatch(r"[A-Za-z0-9_.\-]+\.[a-z]{2,4}", t): continue          # file names
        if re.search(r"<[A-Za-z/]|^[&@?#%]|[=&](?!\s)|^[a-z]+[A-Z]|/[a-z]+/|\burn:", t): continue    # markup, query strings, camelCase ids, paths
        if " " not in letters.strip() and not re.match(r"^\W*[A-Z][a-z]", letters.strip()): continue   # single tokens must look like a Word
        if "\\\\" in lit or re.search(r"\\[dswbS]", lit): continue             # regexes
        if re.match(r"^\d{3} [A-Z]", t) or "\r" in t or "\\r" in t: continue     # HTTP status lines, protocol text
        if re.search(r"\w\|\w", t) and t.count("|") >= 2 or t.startswith("[^"): continue    # regexes: a|b|c, [^...]
        if re.fullmatch(r"[dMyEHhmsaKkz:,. /'-]+", t) and re.search(r"MM|yy|mm|dd|EE|HH|hh", t): continue   # date formats
        if re.fullmatch(r"[A-Z][a-z]+([A-Z][a-z]*)+[A-Za-z]*|[A-Z][a-z]+(-[A-Z][a-z]*)+", t): continue    # CamelCaseNames, Header-Names
        if re.fullmatch(r"(Bearer|Basic|HTTP|Authorization)\b.*", t): continue
        if re.match(r"^[.,;:}|]", t): continue    # the end of a text built in code ("..." + x + ", and ..."): never shown alone
        out.add(t)
json.dump(sorted(out), open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
print(f"{len(out)} UI strings -> {os.path.relpath(OUT, ROOT)}")
