"""TV Hub AI dubbing: the soundtrack of what you're watching, in another language, made on the fly.

For each 20-second piece, ahead of playback:
  Plex audio -> speech to text (Whisper) -> translation (LibreTranslate) -> AI voice (Piper)
  -> mixed over the original soundtrack (turned down, so music and effects stay) -> an HLS audio stream.
TV Hub buffers about a minute, then starts the video with this voice in sync.

Only Plex stream links (with the viewer's own Plex token) are accepted: Plex still decides who can play what.
  POST   /dub                 {"url", "lang", "start", "duration"} -> {"id"}
  GET    /dub/<id>/status     {"ready": seconds ready, "done", "error"}
  GET    /dub/<id>/audio.m3u8 and /dub/<id>/<n>.ts
  POST   /dub/<id>/position   {"pos": seconds} (keeps it alive and paced)
  DELETE /dub/<id>
"""
import json, os, shutil, subprocess, tempfile, threading, time, urllib.parse, urllib.request, uuid
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

SEG = 20                                   # seconds per piece
AHEAD = int(os.environ.get("AHEAD", 600))  # how far ahead of the viewer to work (seconds)
TRANSLATE = os.environ.get("TRANSLATE_URL", "http://translate:5000")
VOICE_DIR = os.environ.get("VOICE_DIR", "/voices")
WORK = os.environ.get("WORK_DIR", tempfile.gettempdir())
MAX_SESSIONS = int(os.environ.get("MAX_SESSIONS", 3))
# A natural voice per language (rhasspy/piper-voices).
VOICES = {
    "es": "es/es_MX/claude/high/es_MX-claude-high", "en": "en/en_US/lessac/medium/en_US-lessac-medium",
    "fr": "fr/fr_FR/siwis/medium/fr_FR-siwis-medium", "pt": "pt/pt_BR/faber/medium/pt_BR-faber-medium",
    "de": "de/de_DE/thorsten/medium/de_DE-thorsten-medium", "it": "it/it_IT/paola/medium/it_IT-paola-medium",
}
_model = None
_model_lock = threading.Lock()
sessions = {}


def model():
    global _model
    with _model_lock:
        if _model is None:
            from faster_whisper import WhisperModel
            _model = WhisperModel(os.environ.get("WHISPER_MODEL", "base"), device=os.environ.get("DEVICE", "auto"),
                                  compute_type=os.environ.get("COMPUTE", "int8"))
        return _model


def voice(lang):
    path = VOICES.get(lang)
    if not path:
        raise ValueError("No AI voice for " + lang)
    name = path.rsplit("/", 1)[1]
    onnx = os.path.join(VOICE_DIR, name + ".onnx")
    if not os.path.exists(onnx):
        os.makedirs(VOICE_DIR, exist_ok=True)
        base = "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/" + path
        for ext in (".onnx", ".onnx.json"):
            urllib.request.urlretrieve(base + ext, os.path.join(VOICE_DIR, name + ext + ".part"))
            os.replace(os.path.join(VOICE_DIR, name + ext + ".part"), os.path.join(VOICE_DIR, name + ext))
    return onnx


def translate(text, lang):
    body = json.dumps({"q": text, "source": "auto", "target": lang, "format": "text"}).encode()
    req = urllib.request.Request(TRANSLATE + "/translate", body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r).get("translatedText") or text


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def duration_of(wav):
    out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", wav],
                         capture_output=True, text=True).stdout.strip()
    return float(out or 0)


class Session:
    def __init__(self, url, lang, start, duration):
        self.id = uuid.uuid4().hex[:12]
        self.url, self.lang, self.start, self.duration = url, lang, float(start), float(duration or 0)
        self.dir = tempfile.mkdtemp(prefix="dub-", dir=WORK)
        self.segments = []          # finished pieces
        self.done = False
        self.error = None
        self.client_pos = self.start
        self.seen = time.time()
        self.stopped = False
        threading.Thread(target=self.work, daemon=True).start()

    def ready(self):
        return len(self.segments) * SEG

    def playlist(self):
        lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:%d" % (SEG + 1), "#EXT-X-PLAYLIST-TYPE:EVENT", "#EXT-X-MEDIA-SEQUENCE:0"]
        for n in self.segments:
            lines += ["#EXTINF:%.3f," % SEG, "%d.ts" % n]
        if self.done:
            lines.append("#EXT-X-ENDLIST")
        return "\n".join(lines) + "\n"

    def piece(self, n):
        t = self.start + n * SEG
        d = os.path.join(self.dir, "w%d" % n)
        os.makedirs(d, exist_ok=True)
        speech, bg = os.path.join(d, "speech.wav"), os.path.join(d, "bg.wav")
        run("ffmpeg", "-y", "-ss", str(t), "-i", self.url, "-t", str(SEG), "-map", "0:a:0", "-ac", "1", "-ar", "16000", speech)
        run("ffmpeg", "-y", "-ss", str(t), "-i", self.url, "-t", str(SEG), "-map", "0:a:0", "-ac", "2", "-ar", "44100", bg)
        segs, _ = model().transcribe(speech, vad_filter=True)
        voices = []
        onnx = voice(self.lang)
        for i, s in enumerate(segs):
            text = s.text.strip()
            if not text:
                continue
            said = translate(text, self.lang)
            raw, fit = os.path.join(d, "v%d.wav" % i), os.path.join(d, "f%d.wav" % i)
            subprocess.run(["piper", "--model", onnx, "--output_file", raw], input=said.encode(), check=True,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            # Speed the voice up a little when it's longer than the line it replaces (up to 1.6x), so it stays in sync.
            room = max(0.6, (s.end - s.start) + 0.4)
            speed = min(1.6, max(1.0, duration_of(raw) / room))
            run("ffmpeg", "-y", "-i", raw, "-filter:a", "atempo=%.3f" % speed, "-ar", "44100", "-ac", "2", fit)
            voices.append((s.start, fit))
        out = os.path.join(self.dir, "%d.ts" % n)
        inputs = ["-i", bg]
        graph = ["[0]volume=0.22[b]"]
        labels = ["[b]"]
        for i, (at, f) in enumerate(voices):
            inputs += ["-i", f]
            ms = int(at * 1000)
            graph.append("[%d]adelay=%d|%d,volume=1.6[v%d]" % (i + 1, ms, ms, i))
            labels.append("[v%d]" % i)
        graph.append("".join(labels) + "amix=inputs=%d:normalize=0:duration=first[out]" % len(labels))
        run("ffmpeg", "-y", *inputs, "-filter_complex", ";".join(graph), "-map", "[out]", "-c:a", "aac", "-b:a", "128k",
            "-t", str(SEG), "-output_ts_offset", str(n * SEG), "-f", "mpegts", out)
        shutil.rmtree(d, ignore_errors=True)

    def work(self):
        n = 0
        try:
            while not self.stopped:
                t = self.start + n * SEG
                if self.duration and t >= self.duration:
                    break
                if time.time() - self.seen > 300:          # nobody's watching any more
                    break
                if t - self.client_pos > AHEAD:            # far enough ahead: wait for the viewer
                    time.sleep(2)
                    continue
                self.piece(n)
                self.segments.append(n)
                n += 1
        except Exception as e:  # noqa: BLE001
            self.error = str(e)[:300]
        self.done = True


def allowed(url):
    """Only Plex links that carry the viewer's Plex token."""
    try:
        u = urllib.parse.urlparse(url)
        return u.scheme in ("http", "https") and "X-Plex-Token=" in (u.query or "")
    except Exception:  # noqa: BLE001
        return False


class Handler(BaseHTTPRequestHandler):
    def send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else (json.dumps(body) if ctype == "application/json" else body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}")

    def sess(self, parts):
        s = sessions.get(parts[1]) if len(parts) > 1 else None
        if s:
            s.seen = time.time()
        return s

    def do_POST(self):
        parts = self.path.strip("/").split("/")
        if parts == ["dub"]:
            o = self.body()
            if not allowed(o.get("url", "")):
                return self.send(403, {"error": "Only Plex links are accepted."})
            if o.get("lang") not in VOICES:
                return self.send(400, {"error": "No AI voice for that language yet."})
            for k in [k for k, v in sessions.items() if v.done and time.time() - v.seen > 600]:
                shutil.rmtree(sessions.pop(k).dir, ignore_errors=True)
            if sum(1 for v in sessions.values() if not v.done) >= MAX_SESSIONS:
                return self.send(503, {"error": "The dubbing server is busy. Try again in a few minutes."})
            s = Session(o["url"], o["lang"], o.get("start", 0), o.get("duration", 0))
            sessions[s.id] = s
            return self.send(200, {"id": s.id, "segment": SEG})
        s = self.sess(parts)
        if s and len(parts) == 3 and parts[2] == "position":
            s.client_pos = float(self.body().get("pos", s.client_pos))
            return self.send(200, {"ok": True})
        self.send(404, {"error": "Not found"})

    def do_GET(self):
        parts = self.path.split("?")[0].strip("/").split("/")
        if parts == ["health"]:
            return self.send(200, {"ok": True, "voices": sorted(VOICES)})
        s = self.sess(parts)
        if not s or len(parts) != 3:
            return self.send(404, {"error": "Not found"})
        if parts[2] == "status":
            return self.send(200, {"ready": s.ready(), "done": s.done, "error": s.error})
        if parts[2] == "audio.m3u8":
            return self.send(200, s.playlist(), "application/vnd.apple.mpegurl")
        if parts[2].endswith(".ts") and parts[2][:-3].isdigit() and int(parts[2][:-3]) in s.segments:
            with open(os.path.join(s.dir, parts[2]), "rb") as f:
                return self.send(200, f.read(), "video/mp2t")
        self.send(404, {"error": "Not ready"})

    def do_DELETE(self):
        s = self.sess(self.path.strip("/").split("/"))
        if s:
            s.stopped = True
            sessions.pop(s.id, None)
            shutil.rmtree(s.dir, ignore_errors=True)
        self.send(200, {"ok": True})

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    print("TV Hub AI dubbing on port 8791")
    ThreadingHTTPServer(("", 8791), Handler).serve_forever()
