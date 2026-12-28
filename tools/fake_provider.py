#!/usr/bin/env python3
"""A pretend live channel on port 8099 for tools/playback_test.sh: the sample stream at its real speed, from when this starts."""
import http.server, re, sys, time
folder = sys.argv[1]
video = open(folder + "/live.ts", "rb").read()
pieces = [tuple(map(int, m)) for m in re.findall(r"#EXT-X-BYTERANGE:(\d+)@(\d+)", open(folder + "/live.m3u8").read())]
began = time.time() - 6

def byte_at(t):
    i = int(t / 2)
    if t < 0: return 0
    if i >= len(pieces): return len(video)
    size, start = pieces[i]
    return start + int(size * (t % 2) / 2)

class Live(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.send_header("Content-Type", "video/mp2t"); self.end_headers()
        b = byte_at(time.time() - began - 5)
        try:
            while True:
                e = byte_at(time.time() - began)
                if e > b: self.wfile.write(video[b:e]); b = e
                time.sleep(.05)
        except OSError: pass
    def log_message(self, *a): print("provider:", *a, flush=True)

http.server.ThreadingHTTPServer(("", 8099), Live).serve_forever()
