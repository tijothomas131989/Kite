// Run from a work folder holding <clip>/frames/f0001.jpg…, <clip>/track.csv, <clip>/mask.png and gl/ (this folder,
// with shaders.json from prep.py; WORLD=1 also loads <clip>/world.bin and SPLATS=1 <clip>/splats.bin, both from tools/reality/kworld.py): node gl/run.js <out-prefix> <clip: real|clipb|clipc> <times comma> [orbits comma] [pre s] [grade 0/1] [depth 0/1]
const { chromium } = require('playwright'); const http = require('http'); const fs = require('fs'); const path = require('path');
const root = process.cwd();
const srv = http.createServer((q, r) => { const f = path.join(root, decodeURIComponent(q.url.split('?')[0])); fs.readFile(f, (e, d) => { if (e) { r.writeHead(404); r.end(); return; } r.writeHead(200, { 'Content-Type': f.endsWith('.js') ? 'text/javascript' : f.endsWith('.png') ? 'image/png' : f.endsWith('.jpg') ? 'image/jpeg' : 'text/plain' }); r.end(d); }); }).listen(0);
(async () => {
  const port = srv.address().port; const [out, clip, times, orbits, pre, grade, depth] = process.argv.slice(2);
  const rig = fs.readFileSync(path.join(__dirname, '../../../app/src/main/java/app/kite/probe/domain/usecase/QuadRig.kt'), 'utf8');
  const cams = [...rig.matchAll(/Cam\("(\w+)", ([^)]*)\)/g)].map(m => [m[1], ...m[2].split(',').map(s => parseFloat(s))]);
  const num = n => parseFloat(rig.match(new RegExp('const val ' + n + ' = ([\\d.]+)f'))[1]);
  const shots = times.split(',').map(Number); const t1 = Math.max(...shots);
  const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const p = await b.newPage(); p.on('console', m => console.log('page:', m.text())); p.on('pageerror', e => console.log('err:', e.message));
  await p.goto(`http://127.0.0.1:${port}/gl/blank.html`); await p.addScriptTag({ url: '/gl/page.js' });
  const res = await p.evaluate(o => run(o), { w: +(process.env.W || 1152), h: +(process.env.H || 648), at: t1, shots, pre: t1 - Math.min(...shots) + parseFloat(pre || 4), orbits: (orbits || '0').split(',').map(Number), zoom: 0.76, A: num('ORBIT_A'), B: num('ORBIT_B'), cams, mask: true, grade: grade !== '0', depth: depth !== '0', noenv: !!process.env.NOENV, occl: process.env.OCCL !== '0', occlShow: !!process.env.OCCLSHOW, dbg: !!process.env.DBG, frames: '/' + clip + '/frames', track: '/' + clip + '/track.csv', maskUrl: '/' + clip + '/mask.png', world: process.env.WORLD ? '/' + clip + '/world' + (process.env.WOUT || '') + '.bin' : null, splats: process.env.SPLATS ? '/' + clip + '/splats' + (process.env.WOUT || '') + '.bin' : null, mesh: process.env.MESH ? '/' + clip + '/mesh_' : null, meshOnly: !!process.env.MESHONLY, meshDbg: !!process.env.MESHDBG, memskip: +(process.env.MEMSKIP || 0), bowl: !!process.env.BOWL, real: !!process.env.REAL, side: process.env.SIDE ? process.env.SIDE.split(',').map(Number) : null, turn: process.env.TURN ? process.env.TURN.split(',').map(Number) : null, prof: process.env.PROF ? JSON.parse(require('fs').readFileSync(process.env.PROF)) : null });
  fs.writeFileSync(out + '_dbg.json', JSON.stringify({ occ: res.__occ, obs: res.__obs, rect: res.__occrect })); delete res.__occ; delete res.__obs; delete res.__occrect;
  for (const [k, url] of Object.entries(res)) { const f = `${out}_${k}.png`; fs.writeFileSync(f, Buffer.from(url.split(',')[1], 'base64')); console.log('wrote', f); }
  await b.close(); srv.close();
})().catch(e => { console.error(e); process.exit(1); });
