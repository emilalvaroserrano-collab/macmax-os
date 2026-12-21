// Run with: node --test app/src/test/js/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const C = require('../../main/assets/studio/studio-core.js');

test('drawing check refuses unknown fields, script-like values and oversized specs', () => {
  assert.equal(C.checkDrawing({ elements: [{ type: 'rect', x: 1 }] }), null);
  assert.match(C.checkDrawing({ elements: [{ type: 'rect', onclick: 'alert(1)' }] }), /Unknown field onclick/);
  assert.match(C.checkDrawing({ elements: [{ type: 'path', d: 'M0 0 L1 1 <script>' }] }), /Unsafe path/);
  assert.match(C.checkDrawing({ elements: [{ type: 'rect', fill: 'url(javascript:x)' }] }), /Bad color/);
  assert.match(C.checkDrawing({ elements: [{ type: 'rect', id: '"><img>' }] }), /Bad id/);
  assert.match(C.checkDrawing({ background: 'red;', elements: [] }), /background/);
  assert.match(C.checkDrawing({ elements: Array.from({ length: 401 }, () => ({ type: 'rect' })) }), /400/);
  assert.match(C.checkDrawing({ elements: [{ type: 'polyline', points: [1, 'x'] }] }), /Bad points/);
  assert.match(C.checkDrawing({ elements: [{ type: 'script' }] }), /Unknown element type/);
});

test('scene check refuses unknown shapes, fields and animations', () => {
  assert.equal(C.checkScene({ objects: [{ shape: 'box', id: 'a' }] }), null);
  assert.match(C.checkScene({ objects: [{ shape: 'dragon' }] }), /Unknown shape/);
  assert.match(C.checkScene({ objects: [{ shape: 'box', onload: 1 }] }), /Unknown field/);
  assert.match(C.checkScene({ objects: [{ shape: 'box', animate: 'explode' }] }), /Unknown animation/);
  assert.match(C.checkScene({ objects: Array.from({ length: 201 }, () => ({ shape: 'box' })) }), /200/);
});

test('only app-made image data urls are shown', () => {
  assert.equal(C.safeImage('data:image/png;base64,iVBORw0KGgo='), 'data:image/png;base64,iVBORw0KGgo=');
  assert.equal(C.safeImage('https://example.com/a.png'), null);
  assert.equal(C.safeImage('data:text/html;base64,PHNjcmlwdD4='), null);
  assert.equal(C.safeImage('javascript:alert(1)'), null);
});

test('elements draw by layer, then in order', () => {
  const out = C.ordered([{ id: 'a', layer: 2 }, { id: 'b' }, { id: 'c', layer: -1 }, { id: 'd' }]);
  assert.deepEqual(out.map((e) => e.id), ['c', 'b', 'd', 'a']);
});

test('stroke timing follows 600 px/s, clamps per element and caps the drawing at 12 s', () => {
  const t = C.timeline([{ kind: 'stroke', length: 600 }, { kind: 'stroke', length: 10, fill: true }, { kind: 'stroke', length: 5000 }]);
  assert.equal(t[0].drawEnd - t[0].start, 1000);
  assert.equal(t[1].drawEnd - t[1].start, 150);
  assert.equal(t[1].end - t[1].drawEnd, 200);
  assert.equal(t[2].drawEnd - t[2].start, 1200);
  const big = C.timeline(Array.from({ length: 100 }, () => ({ kind: 'stroke', length: 1200, fill: true })));
  assert.ok(Math.abs(big[big.length - 1].end - 12000) < 1e-6);
});

test('pop-in starts are 120 ms apart and all begin within 6 s', () => {
  assert.deepEqual(C.stagger(3), [0, 120, 240]);
  const many = C.stagger(200);
  assert.ok(many[many.length - 1] < 6000);
  assert.deepEqual(C.stagger(1), [0]);
});

test('typing runs at about 60 characters a second and a page never takes more than 6 s', () => {
  assert.ok(Math.abs(C.typingMs(60, 60) - 1000) < 1e-6);
  assert.ok(Math.abs(C.typingMs(1200, 1200) - 6000) < 1e-6);
  assert.ok(Math.abs(C.typingMs(600, 1200) - 3000) < 1e-6);
});

test('sobel keeps the strongest edges of a step image', () => {
  const w = 10, h = 10;
  const grey = new Float32Array(w * h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) grey[y * w + x] = x < 5 ? 0 : 255;
  const mask = C.edges(grey, w, h, 0.3);
  assert.equal(mask[5 * w + 4] || mask[5 * w + 5], 1);
  assert.equal(mask[5 * w + 1], 0);
  assert.equal(mask[5 * w + 8], 0);
  const soft = new Float32Array(w * h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) soft[y * w + x] = x * 2;
  assert.equal(C.edges(soft, w, h, 0.5).reduce((a, b) => a + b, 0), 0);
});

test('column names and cell refs round-trip', () => {
  assert.equal(C.columnName(0), 'A');
  assert.equal(C.columnName(25), 'Z');
  assert.equal(C.columnName(26), 'AA');
  assert.equal(C.columnName(51), 'AZ');
  assert.deepEqual(C.parseCell('B12'), { col: 1, row: 11 });
  assert.deepEqual(C.parseCell('AA1'), { col: 26, row: 0 });
  assert.equal(C.parseCell('A0'), null);
  assert.equal(C.parseCell('b1'), null);
});
