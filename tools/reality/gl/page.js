// Runs the app's reality shaders (RealityGl.kt) in WebGL2 on clip frames. Mirrors RealityThread (D92).
async function run(opts) {
  const SH = await (await fetch('/gl/shaders.json')).json();
  const track = (await (await fetch(opts.track || '/real/track.csv')).text()).trim().split('\n').slice(1).map(l => l.split(',').map(Number));
  const W = opts.w, H = opts.h;
  const cv = document.createElement('canvas'); cv.width = W; cv.height = H; document.body.appendChild(cv);
  const gl = cv.getContext('webgl2', { preserveDrawingBuffer: true, antialias: false, depth: true });
  const H300 = "#version 300 es\nprecision highp float;\nprecision highp int;\n";
  function prog(vs, fs) {
    const mk = (t, src) => { const s = gl.createShader(t); gl.shaderSource(s, src); gl.compileShader(s); if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s)); return s; };
    const p = gl.createProgram(); gl.attachShader(p, mk(gl.VERTEX_SHADER, H300 + vs)); gl.attachShader(p, mk(gl.FRAGMENT_SHADER, H300 + fs));
    gl.bindAttribLocation(p, 0, 'aPos'); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p));
    const L = {}; const loc = n => (n in L) ? L[n] : (L[n] = gl.getUniformLocation(p, n));
    return { p, use: () => gl.useProgram(p), loc,
      i: (n, v) => gl.uniform1i(loc(n), v), f: (n, v) => gl.uniform1f(loc(n), v),
      v2: (n, a, b) => gl.uniform2f(loc(n), a, b), v3: (n, a, b, c) => gl.uniform3f(loc(n), a, b, c), v4: (n, a, b, c, d) => gl.uniform4f(loc(n), a, b, c, d) };
  }
  function tex(w, h, filter, repeat) {
    const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filter); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filter);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null); return t;
  }
  function fbo(t) { const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) throw new Error('fbo'); return f; }
  const vao = gl.createVertexArray(); gl.bindVertexArray(vao); const vb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, vb);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 8, 0);
  const tri = () => gl.drawArrays(gl.TRIANGLES, 0, 3);
  // Splats (D95), as RealityThread.uploadSplats / drawSplats: <clip>/splats.bin from kworld.py, in SplatCloud.pack's layout.
  let splatN = 0; const splatP = prog(SH.SPLAT_VS, SH.SPLAT_FS), compP = prog(SH.VS300, SH.COMPOSE_FS); const svao = gl.createVertexArray();
  // RealityThread.sceneTargets: the picture, the splats' sums (half floats) and one depth buffer.
  const half = !!gl.getExtension('EXT_color_buffer_float'); const gain = half ? 1 : 0.25;
  const sceneT = tex(W, H, gl.NEAREST); const accT = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, accT);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
  if (half) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, W, H, 0, gl.RGBA, gl.HALF_FLOAT, null); else gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, W, H, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
  const drb = gl.createRenderbuffer(); gl.bindRenderbuffer(gl.RENDERBUFFER, drb); gl.renderbufferStorage(gl.RENDERBUFFER, gl.DEPTH_COMPONENT16, W, H);
  const sceneF = fbo(sceneT), accF = fbo(accT);
  for (const f of [sceneF, accF]) { gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, drb); }
  if (opts.splats) {
    const sb = await (await fetch(opts.splats)).arrayBuffer(); splatN = sb.byteLength / 24;
    gl.bindVertexArray(svao);
    const q = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, q); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 8, 0);
    const v = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, v); gl.bufferData(gl.ARRAY_BUFFER, sb, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 4, gl.FLOAT, false, 24, 0); gl.vertexAttribDivisor(1, 1);
    gl.enableVertexAttribArray(2); gl.vertexAttribPointer(2, 4, gl.BYTE, true, 24, 16); gl.vertexAttribDivisor(2, 1);
    gl.enableVertexAttribArray(3); gl.vertexAttribPointer(3, 4, gl.UNSIGNED_BYTE, true, 24, 20); gl.vertexAttribDivisor(3, 1);
    gl.bindVertexArray(vao); console.log('splats', splatN);
  }
  // RealityThread.occlusion (V4.4): the splats' distances from each camera, in a depth texture laid out as the frame.
  const OW = 640, OH = 360; const occlP = prog(SH.OCCL_VS, SH.OCCL_FS); let occlReady = false;
  const occlT = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, occlT);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
  gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.DEPTH_COMPONENT24, OW, OH, 0, gl.DEPTH_COMPONENT, gl.UNSIGNED_INT, null);
  const occlF = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, occlF); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.TEXTURE_2D, occlT, 0);
  gl.drawBuffers([gl.NONE]); gl.readBuffer(gl.NONE); if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) throw new Error('occl fbo');
  const pointMax = gl.getParameter(gl.ALIASED_POINT_SIZE_RANGE)[1];
  // Live depth mesh (prototype): triangles in the track frame, painted by the cameras now.
  const MESH_VS = `layout(location = 0) in vec4 aPos;
uniform vec4 uPose; uniform vec3 uEye; uniform vec3 uFw; uniform vec3 uRt; uniform vec3 uUp; uniform vec2 uHalf;
out vec3 vP; flat out int vCam;
void main() {
  vec2 dw = aPos.xy - uPose.xy;
  vec3 c = vec3(dw.x * uPose.z - dw.y * uPose.w, dw.x * uPose.w + dw.y * uPose.z, aPos.z);
  vec3 car = vec3(0.0, 0.0, 0.8); vec3 sl = car - uEye; float u = clamp(dot(c - uEye, sl) / dot(sl, sl), 0.0, 1.0);
  bool sight = length(c - (uEye + u * sl)) < 1.8 && u < 0.95;
  vec3 q = c - uEye; float z = dot(q, uFw); float n0 = 0.1, f0 = 200.0;
  gl_Position = vec4(dot(q, uRt) / uHalf.x, dot(q, uUp) / uHalf.y, (f0 + n0) / (f0 - n0) * z - 2.0 * f0 * n0 / (f0 - n0), z);
  if (sight) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
  vP = c; vCam = int(aPos.w + 0.5);
}`;
  const MESH_FS = `in vec3 vP; flat in int vCam; 
void main() {
  vec2 uv; float edge; float len; float th;
  if (see(vCam, vP, uv, edge, len, th)) { o = vec4(grade(vCam, pick(uFrame, uv)), 1.0); return; }
  for (int i = 0; i < 4; i++) if (i != vCam && see(i, vP, uv, edge, len, th)) { o = vec4(grade(i, pick(uFrame, uv)), 1.0); return; }
  discard;
}`;
  const meshP = opts.mesh ? prog(SH.MESH_VS, SH.COMMON + (opts.meshDbg ? `in vec3 vP; in float vSolid; flat in int vCam; uniform float uPass; void main() { if (uPass > 0.5) discard; vec3 k[4] = vec3[4](vec3(1,0.2,0.2), vec3(0.2,1,0.2), vec3(0.2,0.4,1), vec3(1,1,0.2)); o = vec4(k[vCam] * (0.6 + 0.4 * fract(vP.z)), 1.0); }` : SH.MESH_FS)) : null;
  const meshes = {};
  if (opts.mesh) for (const s of opts.shots) {
    const mb = await (await fetch(opts.mesh + s + '.bin')).arrayBuffer(); const m = { n: mb.byteLength / 16, vao: gl.createVertexArray() };
    gl.bindVertexArray(m.vao); const bb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, bb); gl.bufferData(gl.ARRAY_BUFFER, mb, gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 4, gl.FLOAT, false, 16, 0); gl.bindVertexArray(vao); meshes[s] = m; console.log('mesh', s, m.n);
  }
  // OCCLSHOW=1: the map itself instead of the view (near = white, nothing = black), with the frame faint under it.
  const occlShowP = prog(SH.VS300, 'uniform sampler2D uOccl;\nuniform sampler2D uFrame;\nin vec2 vUv;\nout vec4 o;\nvoid main() { float d = texture(uOccl, vUv).r; vec3 f = texture(uFrame, vUv).rgb; o = vec4(d < 1.0 ? vec3(1.0 - min(d * 60.0 / 10.0, 1.0)) * vec3(1.0, 0.6, 0.6) : f * 0.35, 1.0); }');
  const bind = (u, t) => { gl.activeTexture(gl.TEXTURE0 + u); gl.bindTexture(gl.TEXTURE_2D, t); };
  const target = (f, w, h) => { gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.viewport(0, 0, w, h); };
  const clear = (f, v) => { gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.clearColor(v, v, v, v); gl.clear(gl.COLOR_BUFFER_BIT); };
  const blit = (a, b, w, h) => { gl.bindFramebuffer(gl.READ_FRAMEBUFFER, a); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, b); gl.blitFramebuffer(0, 0, w, h, 0, 0, w, h, gl.COLOR_BUFFER_BIT, gl.NEAREST); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null); };

  const MEM = 1024, RES = 0.05, SCR = 256, EW = 256, EH = 128, OCC = 256, OCC_RES = 0.2, OBS_N = 128, WALL_N = 256, SKY_N = 64;
  const frameTex = tex(1280, 720, gl.LINEAR), frameF = fbo(frameTex), keyTex = tex(1280, 720, gl.LINEAR), keyF = fbo(keyTex);
  function grid(n, res) {
    const g = { n, res, tex: [tex(n, n, gl.LINEAR), tex(n, n, gl.LINEAR)], cur: 0, x0: 0, y0: 0, size: n * res };
    g.fbo = g.tex.map(fbo);
    const snap = v => Math.floor(v / res) * res;
    g.place = (px, py) => { g.fbo.forEach(f => clear(f, 0)); g.x0 = snap(px - g.size / 2); g.y0 = snap(py - g.size / 2); };
    g.follow = (px, py) => {
      const e = g.size * 0.3; if (px - g.x0 >= e && g.x0 + g.size - px >= e && py - g.y0 >= e && g.y0 + g.size - py >= e) return;
      const nx = snap(px - g.size / 2), ny = snap(py - g.size / 2), di = Math.round((nx - g.x0) / res), dj = Math.round((ny - g.y0) / res), nt = 1 - g.cur;
      clear(g.fbo[nt], 0);
      const sx0 = Math.max(di, 0), sy0 = Math.max(dj, 0), sx1 = Math.min(n + di, n), sy1 = Math.min(n + dj, n);
      if (sx1 > sx0 && sy1 > sy0) { gl.bindFramebuffer(gl.READ_FRAMEBUFFER, g.fbo[g.cur]); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, g.fbo[nt]); gl.blitFramebuffer(sx0, sy0, sx1, sy1, sx0 - di, sy0 - dj, sx1 - di, sy1 - dj, gl.COLOR_BUFFER_BIT, gl.NEAREST); gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null); }
      g.cur = nt; g.x0 = nx; g.y0 = ny;
    };
    return g;
  }
  const mem = grid(MEM, RES), occ = grid(OCC, OCC_RES);
  const scrT = tex(SCR, SCR, gl.LINEAR), scrF = fbo(scrT);
  const statT = [tex(4, 2, gl.NEAREST), tex(4, 2, gl.NEAREST)], statF = statT.map(fbo), keyStatT = tex(4, 2, gl.NEAREST), keyStatF = fbo(keyStatT);
  const envT = [tex(EW, EH, gl.LINEAR, true), tex(EW, EH, gl.LINEAR, true)], envF = envT.map(fbo);
  const obsT = [tex(OBS_N, 1, gl.LINEAR, true), tex(OBS_N, 1, gl.LINEAR, true)], obsF = obsT.map(fbo);
  const wallT = tex(WALL_N, 1, gl.NEAREST), wallF = fbo(wallT);
  const skyRawT = tex(SKY_N, 2, gl.NEAREST), skyRawF = fbo(skyRawT);
  const skyT = [tex(SKY_N, 2, gl.LINEAR, true), tex(SKY_N, 2, gl.LINEAR, true)], skyF = skyT.map(fbo); skyF.forEach(f => clear(f, 0));
  const maskTex = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, maskTex);
  ['TEXTURE_MIN_FILTER', 'TEXTURE_MAG_FILTER'].forEach(k => gl.texParameteri(gl.TEXTURE_2D, gl[k], gl.LINEAR));
  const mimg = await loadImg(opts.maskUrl || '/mask.png'); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, mimg);

  if (opts.dbg) SH.DRONE_FS = SH.DRONE_FS.replace('    o = vec4(col, 1.0);', '    o = vec4(col, 1.0); if (tw > 0.0) { vec3 hp = e + tw * d; o = vec4(1.0, solid(hp.xy), fract(tw), 1.0); } else o = vec4(0.0, 0.0, tg < 1e8 ? 0.3 : 0.0, 1.0);');
  const P = k => prog(SH.VS300, SH.COMMON + SH[k]);
  const drone = P('DRONE_FS'), memP = P('MEM_FS'), statP = P('STAT_FS'), envP = P('ENV_FS'), occP = P('OCC_FS'), obsP = P('OBS_FS'), wallP = P('WALLS_FS'), skyRawP = P('SKY_RAW_FS'), skyP = P('SKY_FS'), rawP = prog(SH.VS300, SH.RAW_FS), sideP = SH.SIDE_FS ? prog(SH.VS300, SH.SIDE_FS) : null, realP = SH.REAL_FS ? prog(SH.VS300, SH.REAL_FS) : null;
  const CAMS = opts.cams; const camA = [], camB = [], camD = [], camR = [], camU = [];
  for (const c of CAMS) {
    const [, ox, oy, cx, cy, f, px, py, pz, yaw, pitch, roll] = c; const y = yaw * Math.PI / 180, p = pitch * Math.PI / 180, ro = roll * Math.PI / 180;
    const d = [Math.sin(y) * Math.cos(p), Math.cos(y) * Math.cos(p), -Math.sin(p)]; const n = Math.hypot(d[1], d[0]);
    const r0 = [d[1] / n, -d[0] / n, 0]; const u0 = [r0[1] * d[2] - r0[2] * d[1], r0[2] * d[0] - r0[0] * d[2], r0[0] * d[1] - r0[1] * d[0]];
    const cr = Math.cos(ro), sr = Math.sin(ro); const r = [0, 1, 2].map(k => r0[k] * cr + u0[k] * sr), u = [0, 1, 2].map(k => u0[k] * cr - r0[k] * sr);
    camA.push(ox, oy, cx, cy); camB.push(f, px, py, pz); camD.push(...d); camR.push(...r); camU.push(...u);
  }
  // The measured world (D93, V3.4), as RealityThread.uploadWorld / WorldWindow do: things (r = height,
  // gba = side colour; cleaned) and road colours, 512² at 10 cm on the memory grid's square.
  let world = null, wGX = NaN, wGY = NaN;
  const WORLD_G = 512;
  const worldHT = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, worldHT);
  ['TEXTURE_MIN_FILTER', 'TEXTURE_MAG_FILTER'].forEach(k => gl.texParameteri(gl.TEXTURE_2D, gl[k], gl.NEAREST));
  gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, WORLD_G, WORLD_G, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
  const worldGT = tex(WORLD_G, WORLD_G, gl.LINEAR);
  if (opts.world) {
    const buf = await (await fetch(opts.world)).arrayBuffer(); const hl = new DataView(buf).getUint32(0, true);
    const h = JSON.parse(new TextDecoder().decode(new Uint8Array(buf, 4, hl)));
    const n = h.nx * h.ny;
    world = { ...h, H: new Uint8Array(buf, 4 + hl, n), S: new Uint8Array(buf, 4 + hl + n, n * 3), G: new Uint8Array(buf, 4 + hl + n * 4, n * 4) };
  }
  const wcell = (x, y) => { const i = Math.floor((x - world.x0) / world.cell + 1e-4), j = Math.floor((y - world.y0) / world.cell + 1e-4); return (i < 0 || j < 0 || i >= world.nx || j >= world.ny) ? -1 : j * world.nx + i; };
  function uploadWorld() {
    if (!world) return;
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
    if (mem.x0 !== wGX || mem.y0 !== wGY) {
      const N = WORLD_G, th = new Uint8Array(N * N * 4), hs = new Int16Array(N * N), r = mem.size / N;
      for (let j = 0; j < N; j++) for (let i = 0; i < N; i++) { const c = wcell(mem.x0 + (i + 0.5) * r, mem.y0 + (j + 0.5) * r); if (c >= 0 && world.H[c] > 0) { hs[j * N + i] = world.H[c]; th.set(world.S.subarray(c * 3, c * 3 + 3), (j * N + i) * 4 + 1); } }
      for (let j = 0; j < N; j++) for (let i = 0; i < N; i++) { if (hs[j * N + i] <= 0) continue; const near = [];  // WorldWindow.things clean-up
        for (let b = -1; b <= 1; b++) for (let a = -1; a <= 1; a++) { const ii = i + a, jj = j + b; if (ii >= 0 && jj >= 0 && ii < N && jj < N && hs[jj * N + ii] > 0) near.push(hs[jj * N + ii]); }
        const k = (j * N + i) * 4; if (near.length - 1 < 2) { th[k + 1] = th[k + 2] = th[k + 3] = 0; continue; } near.sort((x, y) => x - y); th[k] = near[near.length >> 1]; }
      gl.bindTexture(gl.TEXTURE_2D, worldHT); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, N, N, gl.RGBA, gl.UNSIGNED_BYTE, th);
      const out = new Uint8Array(WORLD_G * WORLD_G * 4);
      for (let j = 0; j < WORLD_G; j++) for (let i = 0; i < WORLD_G; i++) { const c = wcell(mem.x0 + (i + 0.5) * r, mem.y0 + (j + 0.5) * r); if (c >= 0) out.set(world.G.subarray(c * 4, c * 4 + 4), (j * WORLD_G + i) * 4); }
      gl.bindTexture(gl.TEXTURE_2D, worldGT); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, WORLD_G, WORLD_G, gl.RGBA, gl.UNSIGNED_BYTE, out); wGX = mem.x0; wGY = mem.y0;
    }
  }
  const seamT = [tex(4, 1, gl.NEAREST), tex(4, 1, gl.NEAREST)], seamF = seamT.map(fbo), seamP = SH.SEAM_FS ? P('SEAM_FS') : null; let curSeam = 0;
  seamF.forEach(f => clear(f, 0.5));
  const profT = tex(64, 1, gl.LINEAR, true);
  if (opts.prof) { gl.bindTexture(gl.TEXTURE_2D, profT); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, 64, 1, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(opts.prof)); }
  function prof(Q) { bind(9, profT); Q.i('uProfile', 9); Q.f('uProfileOn', opts.prof ? 1 : 0); }
  let curStat = 0, statsReady = false, curEnv = 0, curObs = 0, curSky = 0, keyOk = false, key = [0, 0, 0, 0], memTick = 0;
  function rig(Q, grade = true) {
    gl.uniform4fv(Q.loc('uCamA'), camA); gl.uniform4fv(Q.loc('uCamB'), camB); gl.uniform3fv(Q.loc('uCamD'), camD); gl.uniform3fv(Q.loc('uCamR'), camR); gl.uniform3fv(Q.loc('uCamU'), camU);
    Q.f('uHasMask', opts.mask ? 1 : 0); bind(0, frameTex); Q.i('uFrame', 0); bind(1, maskTex); Q.i('uMask', 1);
    bind(3, statT[curStat]); Q.i('uStats', 3); Q.f('uGrade', grade && statsReady && opts.grade ? 1 : 0); bind(4, envT[curEnv]); Q.i('uEnv', 4);
    bind(6, wallT); Q.i('uWalls', 6); bind(7, skyT[curSky]); Q.i('uSky', 7);
    bind(14, occlT); Q.i('uOccl', 14); Q.f('uOcclOn', occlReady ? 1 : 0);
  }
  function occlusion(px, py, ph) {
    if (!(splatN > 0) || !opts.occl) { occlReady = false; return; }
    target(occlF, OW, OH); gl.clearDepth(1); gl.clear(gl.DEPTH_BUFFER_BIT); gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LESS); gl.depthMask(true);
    occlP.use(); occlReady = false; rig(occlP, false); bind(14, null); pose(occlP, px, py, ph); occlP.f('uPointMax', pointMax);
    gl.bindVertexArray(svao); for (let i = 0; i < 4; i++) { occlP.i('uCam', i); gl.drawArraysInstanced(gl.POINTS, 0, 1, splatN); }
    gl.bindVertexArray(vao); gl.disable(gl.DEPTH_TEST); gl.bindFramebuffer(gl.FRAMEBUFFER, null); occlReady = true;
  }
  const pose = (Q, x, y, h) => Q.v4('uPose', x, y, Math.cos(h), Math.sin(h));
  function walls() { target(wallF, WALL_N, 1); wallP.use(); bind(11, obsT[curObs]); wallP.i('uObs', 11); tri(); }
  function reset(px, py) { mem.place(px, py); occ.place(px, py); envF.forEach(f => clear(f, 0)); obsF.forEach(f => clear(f, 1)); keyOk = false; walls(); }
  const fps = 25; const t1 = opts.at, t0 = Math.max(0, t1 - opts.pre);
  let first = true, tick = 0;
  const shots = {}; const D2R = Math.PI / 180;
  for (let fi = Math.round(t0 * fps); fi <= Math.round(t1 * fps); fi++) {
    const img = await loadImg(opts.frames + '/f' + String(fi + 1).padStart(4, '0') + '.jpg');
    gl.bindTexture(gl.TEXTURE_2D, frameTex); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, img);
    const row = track[Math.min(fi, track.length - 1)]; const px = row[2], py = row[3], hd = row[4], ph = hd * D2R, pt = fi / fps;
    occlusion(px, py, ph);
    const ns = 1 - curStat; target(statF[ns], 4, 2); statP.use(); rig(statP, false);
    bind(5, statT[curStat]); statP.i('uStatPrev', 5); statP.f('uStatRate', first ? 1 : 0.12); tri(); curStat = ns; statsReady = true;
    if (seamP) { const n = 1 - curSeam; target(seamF[n], 4, 1); seamP.use(); rig(seamP); prof(seamP); bind(5, seamT[curSeam]); seamP.i('uSeamPrev', 5); seamP.f('uSeamRate', first ? 1 : 0.25); tri(); curSeam = n; }
    if (first) reset(px, py);
    mem.follow(px, py); occ.follow(px, py); uploadWorld();
    // evidence
    if (keyOk && opts.depth !== false) {
      const moved = Math.hypot(px - key[0], py - key[1]), turned = Math.abs(hd - key[2]), moving = moved >= 0.35 || turned >= 4;
      if (moving || pt - key[3] >= 0.3) {
        const nt = 1 - occ.cur; target(occ.fbo[nt], OCC, OCC); occP.use(); rig(occP); pose(occP, px, py, ph);
        occP.v4('uKeyPose', key[0], key[1], Math.cos(key[2] * D2R), Math.sin(key[2] * D2R)); occP.v4('uOccRect', occ.x0, occ.y0, occ.size, OCC); occP.f('uMoving', moving ? 1 : 0);
        bind(5, occ.tex[occ.cur]); occP.i('uOccPrev', 5); bind(8, keyTex); occP.i('uKey', 8); bind(9, keyStatT); occP.i('uKeyStats', 9); tri(); occ.cur = nt;
      }
    }
    { const nt = 1 - curObs; target(obsF[nt], OBS_N, 1); obsP.use(); rig(obsP); pose(obsP, px, py, ph); bind(10, occ.tex[occ.cur]); obsP.i('uOcc', 10); bind(12, worldHT); obsP.i('uWorldH', 12); obsP.v4('uMemRect', mem.x0, mem.y0, mem.size, 1); obsP.f('uWorldOn', world ? 1 : 0);
      obsP.v4('uOccRect', occ.x0, occ.y0, occ.size, OCC); bind(5, obsT[curObs]); obsP.i('uObsPrev', 5); obsP.f('uObsReset', first ? 1 : 0); tri(); curObs = nt; }
    walls();
    // ground memory
    if (fi - Math.round(t0 * fps) >= (opts.memskip || 0)) {
    const si = Math.floor((px - mem.x0) / RES) - SCR / 2, sj = Math.floor((py - mem.y0) / RES) - SCR / 2;
    target(scrF, SCR, SCR); memP.use(); rig(memP); pose(memP, px, py, ph);
    memP.v4('uMemRect', mem.x0, mem.y0, mem.size, 1); memP.v4('uRegion', si, sj, SCR, MEM); memP.f('uDecay', (++memTick % 4 === 0) ? 1 / 255 : 0);
    bind(2, mem.tex[mem.cur]); memP.i('uMemory', 2); tri();
    { const x0 = Math.max(si, 0), y0 = Math.max(sj, 0), x1 = Math.min(si + SCR, MEM), y1 = Math.min(sj + SCR, MEM);
      gl.bindFramebuffer(gl.READ_FRAMEBUFFER, scrF); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, mem.fbo[mem.cur]);
      gl.blitFramebuffer(x0 - si, y0 - sj, x1 - si, y1 - sj, x0, y0, x1, y1, gl.COLOR_BUFFER_BIT, gl.NEAREST);
      gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null); }
    }
    if (first || ++tick % 3 === 0) {
      if (!opts.noenv) { const ne = 1 - curEnv; target(envF[ne], EW, EH); envP.use(); rig(envP); envP.v4('uPose', 0, 0, Math.cos(ph), Math.sin(ph));
      bind(5, envT[curEnv]); envP.i('uEnvPrev', 5); envP.f('uEnvReset', first ? 1 : 0); tri(); curEnv = ne; }
      target(skyRawF, SKY_N, 2); skyRawP.use(); rig(skyRawP); tri();
      const nk = 1 - curSky; target(skyF[nk], SKY_N, 2); skyP.use(); bind(5, skyRawT); skyP.i('uSkyRaw', 5); bind(12, skyT[curSky]); skyP.i('uSkyPrev', 12); skyP.f('uSkyRate', first ? 1 : 0.15); tri(); curSky = nk;
    }
    // key frame
    { const moved = Math.hypot(px - key[0], py - key[1]), turned = Math.abs(hd - key[2]);
      if (!keyOk || moved >= 1.0 || turned >= 10 || pt - key[3] >= 0.8 || pt < key[3]) { blit(frameF, keyF, 1280, 720); blit(statF[curStat], keyStatF, 4, 2); key = [px, py, hd, pt]; keyOk = true; } }
    first = false;
    const want = (opts.shots || [t1]).filter(s => Math.round(s * fps) === fi);
    for (const s of want) {
      for (const orbit of (opts.orbits || [opts.orbit])) {
        gl.bindFramebuffer(gl.FRAMEBUFFER, splatN > 0 ? sceneF : null); gl.viewport(0, 0, W, H); gl.clearColor(0.05, 0.06, 0.08, 1); gl.clearDepth(1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
        gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.ALWAYS); gl.depthMask(true);
        const A = opts.A, B = opts.B, k = opts.zoom, a = orbit * Math.PI / 180, sa = Math.sin(a), ca = Math.cos(a);
        const ex = -sa * A * k, ey = -ca * B * k, ez = 1.6 + 6.4 * k, tx = sa * 2.8, ty = ca * 2.8;
        let fx = tx - ex, fy = ty - ey, fz = (H > W ? -1.2 : 0) - ez; const fl = Math.hypot(fx, fy, fz); fx /= fl; fy /= fl; fz /= fl;
        let rx = fy, ry = -fx; const rl = Math.hypot(rx, ry); rx /= rl; ry /= rl; const ux = ry * fz, uy = -rx * fz, uz = rx * fy - ry * fx;
        const hx = Math.tan((H > W ? 28 : 34) * Math.PI / 180);
        drone.use(); rig(drone); drone.v3('uEye', ex, ey, ez); drone.v3('uFw', fx, fy, fz); drone.v3('uRt', rx, ry, 0); drone.v3('uUp', ux, uy, uz);
        drone.v2('uHalf', hx, hx * H / W); drone.v3('uCarColor', 0.16, 0.23, 0.36); pose(drone, px, py, ph);
        drone.v4('uMemRect', mem.x0, mem.y0, mem.size, 1); bind(2, mem.tex[mem.cur]); drone.i('uMemory', 2); bind(13, worldGT); drone.i('uWorldG', 13); drone.f('uWorldOn', world ? 1 : 0);
        drone.f('uSplatsOn', splatN > 0 ? 1 : 0); drone.f('uBowl', opts.bowl ? 1 : 0); prof(drone); bind(5, seamT[curSeam]); drone.i('uSeam', 5); tri();
        if (splatN > 0) {  // RealityThread.drawSplats: depth, sums, compose
          splatP.use(); rig(splatP); pose(splatP, px, py, ph);
          splatP.v3('uEye', ex, ey, ez); splatP.v3('uFw', fx, fy, fz); splatP.v3('uRt', rx, ry, 0); splatP.v3('uUp', ux, uy, uz); splatP.v2('uHalf', hx, hx * H / W); splatP.f('uRange', opts.range || 45); splatP.f('uGain', gain);
          gl.bindVertexArray(svao);
          gl.depthFunc(gl.LESS); gl.colorMask(false, false, false, false); splatP.f('uPush', 1); splatP.f('uAccum', 0); gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, splatN); gl.colorMask(true, true, true, true);
          gl.bindFramebuffer(gl.FRAMEBUFFER, accF); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT);
          gl.depthFunc(gl.LEQUAL); gl.depthMask(false); gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE); splatP.f('uPush', 0); splatP.f('uAccum', 1);
          gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, splatN); gl.disable(gl.BLEND); gl.depthMask(true); gl.disable(gl.DEPTH_TEST); gl.bindVertexArray(vao);
          gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H); compP.use(); bind(0, sceneT); compP.i('uScene', 0); bind(1, accT); compP.i('uAcc', 1); compP.f('uGain', gain); tri();
        }
        if (meshes[s]) {
          gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H);
          if (opts.meshOnly) { drone.use(); tri(); }
          gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LESS); gl.depthMask(true); gl.clearDepth(1); gl.clear(gl.DEPTH_BUFFER_BIT);
          meshP.use(); rig(meshP); pose(meshP, px, py, ph); meshP.v3('uEye', ex, ey, ez); meshP.v3('uFw', fx, fy, fz); meshP.v3('uRt', rx, ry, 0); meshP.v3('uUp', ux, uy, uz); meshP.v2('uHalf', hx, hx * H / W);
          gl.bindVertexArray(meshes[s].vao); meshP.f('uPass', 0); gl.drawArrays(gl.TRIANGLES, 0, meshes[s].n); gl.depthFunc(gl.LEQUAL); gl.depthMask(false); gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA); meshP.f('uPass', 1); gl.drawArrays(gl.TRIANGLES, 0, meshes[s].n); gl.disable(gl.BLEND); gl.depthMask(true); gl.bindVertexArray(vao);
        }
        gl.disable(gl.DEPTH_TEST);
        const pw = Math.floor(W * 0.26), phh = Math.floor(pw * 9 / 16), pad = Math.floor(W * 0.012);
        gl.viewport(pad, pad, pw, phh); rawP.use(); bind(0, frameTex); rawP.i('uFrame', 0); tri();
        for (const side of (opts.side || [])) {
          const turned = Math.cos(a) < 0, atRight = side > 0 ? !turned : turned;
          const sw = Math.floor(W * 0.3), sh = Math.min(Math.floor(sw * 0.72), H - 2 * pad), sx = atRight ? W - pad - sw : pad, sy = Math.floor((H - sh) / 2);
          gl.viewport(sx, sy, sw, sh); sideP.use(); rig(sideP); sideP.i('uCam', side < 0 ? 2 : 3); sideP.v4('uPanel', sx, sy, sw, sh); const az = side * Math.PI / 2 + ((opts.turn || [])[side < 0 ? 0 : 1] || 0); sideP.v3('uSide', Math.sin(az), Math.cos(az), 0); sideP.v3('uRight', Math.cos(az), -Math.sin(az), 0); tri();
        }
        if (opts.real) {  // the real view (D136): LookAround.frame and weights, [orbit] the way looked
          gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H); realP.use(); rig(realP);
          const off = Math.abs(((orbit % 360) + 540) % 360 - 180), t = Math.min(1, Math.max(0, off <= 90 ? (off - 38) / 14 : (180 - off - 28) / 14)), p = (4 + 21 * t * t * (3 - 2 * t)) * Math.PI / 180;
          const half = Math.min(Math.tan(85 * Math.PI / 360) * H / W, Math.tan(32 * Math.PI / 180));
          realP.v3('uFw', sa * Math.cos(p), ca * Math.cos(p), -Math.sin(p)); realP.v3('uRt', ca, -sa, 0); realP.v3('uUp', sa * Math.sin(p), ca * Math.sin(p), Math.cos(p)); realP.v2('uHalf', half * W / H, half);
          const from = [-55, 55, 128, 232], order = [0, 3, 1, 2], into = ((orbit + 55) % 360 + 360) % 360, m = [0, 0, 0, 0];
          for (let k2 = 0; k2 < 4; k2++) { const lo = from[k2] + 55, hi = k2 < 3 ? from[k2 + 1] + 55 : 360; if (into < lo || into >= hi) continue; const c = order[k2]; m[c] = 1; if (into - lo < 2) { m[c] = 0.5 + 0.5 * (into - lo) / 2; m[order[(k2 + 3) % 4]] = 1 - m[c]; } else if (hi - into < 2) { m[c] = 0.5 + 0.5 * (hi - into) / 2; m[order[(k2 + 1) % 4]] = 1 - m[c]; } }
          realP.v4('uMain', m[0], m[1], m[2], m[3]); tri();
          gl.viewport(pad, pad, pw, phh); rawP.use(); bind(0, frameTex); rawP.i('uFrame', 0); tri();
        }
        if (opts.occlShow) { gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H); occlShowP.use(); bind(14, occlT); occlShowP.i('uOccl', 14); bind(0, frameTex); occlShowP.i('uFrame', 0); tri(); }
        gl.finish(); shots[s + '_' + orbit] = cv.toDataURL('image/png');
      }
    }
  }
  const rd = (t, w, h) => { const f = fbo(t); const b = new Uint8Array(w * h * 4); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, b); return Array.from(b); };
  shots.__occ = rd(occ.tex[occ.cur], OCC, OCC); shots.__obs = rd(obsT[curObs], OBS_N, 1); shots.__occrect = [occ.x0, occ.y0, occ.size];
  return shots;
}
function loadImg(src) { return new Promise((ok, no) => { const i = new Image(); i.onload = () => ok(i); i.onerror = no; i.src = src; }); }
