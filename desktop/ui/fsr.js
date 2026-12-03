// AMD FidelityFX Super Resolution 1 (EASU upscale + RCAS sharpen, MIT licence) for the PC player, on the GPU with
// WebGL. Same shaders as TV Hub on Android. Draws the <video> onto a canvas at the window's full resolution.
"use strict";
const FSR_VERT = `attribute vec4 aFramePosition; varying vec2 vTex;
void main() { gl_Position = aFramePosition; vTex = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5); }`;
const FSR_EASU = `precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uIn;   // input size in pixels
uniform vec2 uOut;  // output size in pixels
varying vec2 vTex;
vec3 T(vec2 fp, float x, float y) { return texture2D(uTexSampler, (fp + vec2(x, y) + 0.5) / uIn).rgb; }
float L(vec3 c) { return c.b * 0.5 + (c.r * 0.5 + c.g); }
void setF(inout vec2 dir, inout float len, vec2 pp, float w, float lA, float lB, float lC, float lD, float lE) {
    float dc = lD - lC; float cb = lC - lB;
    float lenX = max(abs(dc), abs(cb)); lenX = 1.0 / max(lenX, 1e-5);
    float dirX = lD - lB; dir.x += dirX * w;
    lenX = clamp(abs(dirX) * lenX, 0.0, 1.0); lenX *= lenX; len += lenX * w;
    float ec = lE - lC; float ca = lC - lA;
    float lenY = max(abs(ec), abs(ca)); lenY = 1.0 / max(lenY, 1e-5);
    float dirY = lE - lA; dir.y += dirY * w;
    lenY = clamp(abs(dirY) * lenY, 0.0, 1.0); lenY *= lenY; len += lenY * w;
}
void tap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len, float lob, float clp, vec3 c) {
    vec2 v = vec2(off.x * dir.x + off.y * dir.y, off.x * (-dir.y) + off.y * dir.x) * len;
    float d2 = min(v.x * v.x + v.y * v.y, clp);
    float wB = 0.4 * d2 - 1.0; float wA = lob * d2 - 1.0;
    wB *= wB; wA *= wA;
    wB = 1.5625 * wB - 0.5625;
    float w = wB * wA; aC += c * w; aW += w;
}
void main() {
    vec2 pp = vTex * uOut * (uIn / uOut) - 0.5;
    vec2 fp = floor(pp); pp -= fp;
    vec3 b = T(fp, 0.0, -1.0), c = T(fp, 1.0, -1.0);
    vec3 e = T(fp, -1.0, 0.0), f = T(fp, 0.0, 0.0), g = T(fp, 1.0, 0.0), h = T(fp, 2.0, 0.0);
    vec3 i = T(fp, -1.0, 1.0), j = T(fp, 0.0, 1.0), k = T(fp, 1.0, 1.0), l = T(fp, 2.0, 1.0);
    vec3 n = T(fp, 0.0, 2.0), o = T(fp, 1.0, 2.0);
    float bL = L(b), cL = L(c), eL = L(e), fL = L(f), gL = L(g), hL = L(h), iL = L(i), jL = L(j), kL = L(k), lL = L(l), nL = L(n), oL = L(o);
    vec2 dir = vec2(0.0); float len = 0.0;
    setF(dir, len, pp, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);
    setF(dir, len, pp, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);
    setF(dir, len, pp, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);
    setF(dir, len, pp, pp.x * pp.y, gL, jL, kL, lL, oL);
    float dirR = dir.x * dir.x + dir.y * dir.y;
    bool zro = dirR < (1.0 / 32768.0);
    dirR = zro ? 1.0 : inversesqrt(dirR);
    dir.x = zro ? 1.0 : dir.x;
    dir *= dirR;
    len = len * 0.5; len *= len;
    float stretch = (dir.x * dir.x + dir.y * dir.y) / max(abs(dir.x), abs(dir.y));
    vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
    float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
    float clp = 1.0 / lob;
    vec3 mn = min(min(f, g), min(j, k));
    vec3 mx = max(max(f, g), max(j, k));
    vec3 aC = vec3(0.0); float aW = 0.0;
    tap(aC, aW, vec2(0.0, -1.0) - pp, dir, len2, lob, clp, b);
    tap(aC, aW, vec2(1.0, -1.0) - pp, dir, len2, lob, clp, c);
    tap(aC, aW, vec2(-1.0, 1.0) - pp, dir, len2, lob, clp, i);
    tap(aC, aW, vec2(0.0, 1.0) - pp, dir, len2, lob, clp, j);
    tap(aC, aW, vec2(0.0, 0.0) - pp, dir, len2, lob, clp, f);
    tap(aC, aW, vec2(-1.0, 0.0) - pp, dir, len2, lob, clp, e);
    tap(aC, aW, vec2(1.0, 1.0) - pp, dir, len2, lob, clp, k);
    tap(aC, aW, vec2(2.0, 1.0) - pp, dir, len2, lob, clp, l);
    tap(aC, aW, vec2(2.0, 0.0) - pp, dir, len2, lob, clp, h);
    tap(aC, aW, vec2(1.0, 0.0) - pp, dir, len2, lob, clp, g);
    tap(aC, aW, vec2(1.0, 2.0) - pp, dir, len2, lob, clp, o);
    tap(aC, aW, vec2(0.0, 2.0) - pp, dir, len2, lob, clp, n);
    gl_FragColor = vec4(min(mx, max(mn, aC / max(aW, 1e-5))), 1.0);
}`;
const FSR_RCAS = `precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uIn;
uniform float uSharp;   // exp2(-stops)
varying vec2 vTex;
vec3 T(vec2 o) { return texture2D(uTexSampler, vTex + o / uIn).rgb; }
void main() {
    vec3 b = T(vec2(0.0, -1.0)), d = T(vec2(-1.0, 0.0)), e = T(vec2(0.0)), f = T(vec2(1.0, 0.0)), h = T(vec2(0.0, 1.0));
    vec3 mn4 = min(min(b, d), min(f, h));
    vec3 mx4 = max(max(b, d), max(f, h));
    vec3 hitMin = mn4 / max(4.0 * mx4, 1e-5);
    vec3 hitMax = (1.0 - mx4) / min(4.0 * mn4 - 4.0, -1e-5);
    vec3 lobeRGB = max(-hitMin, hitMax);
    float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * uSharp;
    gl_FragColor = vec4(clamp((lobe * (b + d + h + f) + e) / (4.0 * lobe + 1.0), 0.0, 1.0), 1.0);
}`;

class Fsr {
  constructor(video, canvas) {
    this.video = video; this.canvas = canvas; this.sharp = 0.25; this.on = false;
    const gl = this.gl = canvas.getContext("webgl", { antialias: false, premultipliedAlpha: false });
    if (!gl) throw new Error("No WebGL");
    const prog = (fs) => {
      const p = gl.createProgram();
      for (const [t, src] of [[gl.VERTEX_SHADER, FSR_VERT], [gl.FRAGMENT_SHADER, fs]]) {
        const sh = gl.createShader(t); gl.shaderSource(sh, src); gl.compileShader(sh);
        if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(sh));
        gl.attachShader(p, sh);
      }
      gl.bindAttribLocation(p, 0, "aFramePosition"); gl.linkProgram(p);
      return p;
    };
    this.easu = prog(FSR_EASU); this.rcas = prog(FSR_RCAS);
    const buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, buf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    const tex = () => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
      for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
      return t; };
    this.src = tex(); this.mid = tex(); this.fb = gl.createFramebuffer();
    this.loop = this.loop.bind(this);
  }
  start() { this.on = true; this.canvas.hidden = false; requestAnimationFrame(this.loop); }
  stop() { this.on = false; this.canvas.hidden = true; }
  loop() {
    if (!this.on) return;
    const v = this.video, gl = this.gl;
    if (v.readyState >= 2 && v.videoWidth) {
      const dpr = window.devicePixelRatio || 1;
      const box = this.canvas.getBoundingClientRect();
      const s = Math.max(1, Math.min(box.width * dpr / v.videoWidth, box.height * dpr / v.videoHeight));
      const W = Math.round(v.videoWidth * s), H = Math.round(v.videoHeight * s);
      if (this.canvas.width !== W || this.canvas.height !== H) {
        this.canvas.width = W; this.canvas.height = H;
        gl.bindTexture(gl.TEXTURE_2D, this.mid); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
      }
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
      gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, this.src);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, v);
      // EASU into the middle texture
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.fb);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, this.mid, 0);
      gl.viewport(0, 0, W, H); gl.useProgram(this.easu);
      gl.uniform1i(gl.getUniformLocation(this.easu, "uTexSampler"), 0);
      gl.uniform2f(gl.getUniformLocation(this.easu, "uIn"), v.videoWidth, v.videoHeight);
      gl.uniform2f(gl.getUniformLocation(this.easu, "uOut"), W, H);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      // RCAS to the screen
      gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.bindTexture(gl.TEXTURE_2D, this.mid);
      gl.viewport(0, 0, W, H); gl.useProgram(this.rcas);
      gl.uniform1i(gl.getUniformLocation(this.rcas, "uTexSampler"), 0);
      gl.uniform2f(gl.getUniformLocation(this.rcas, "uIn"), W, H);
      gl.uniform1f(gl.getUniformLocation(this.rcas, "uSharp"), this.sharp);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }
    (v.requestVideoFrameCallback ? v.requestVideoFrameCallback(() => this.loop()) : requestAnimationFrame(this.loop));
  }
}
