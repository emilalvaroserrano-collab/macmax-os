// Max Studio pure logic: spec checks, animation timing, edge detection, cell names.
// No DOM here, so node can test it (app/src/test/js) and studio.js can reuse it.
(function (root) {
  'use strict';

  var COLOR = /^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/;
  var PATH = /^[MLCQZmlcqz0-9.,\s-]+$/;
  var ID = /^[A-Za-z0-9_-]{1,40}$/;
  var DATA_IMAGE = /^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+$/;
  var TYPES = ['line', 'polyline', 'path', 'circle', 'ellipse', 'rect', 'polygon', 'text'];
  var FIELDS = ['id', 'type', 'points', 'd', 'x', 'y', 'w', 'h', 'r', 'text', 'size', 'stroke', 'strokeWidth', 'fill', 'layer'];
  var SHAPES = ['box', 'sphere', 'cylinder', 'cone', 'torus', 'plane', 'capsule', 'text'];
  var OBJECT_FIELDS = ['id', 'shape', 'size', 'position', 'rotation', 'color', 'metalness', 'roughness', 'emissive', 'text', 'parent', 'animate'];
  var ANIMATIONS = ['none', 'spin', 'bob', 'pulse', 'orbit'];

  function isNum(v) { return typeof v === 'number' && isFinite(v); }
  function clamp(v, lo, hi) { return Math.max(lo, Math.min(hi, v)); }
  function color(v, fallback) { return typeof v === 'string' && COLOR.test(v) ? v : fallback; }

  /** Second check after Kotlin's: anything unexpected is refused, never executed. */
  function checkDrawing(spec) {
    if (!spec || !Array.isArray(spec.elements)) return 'Missing elements.';
    if (spec.elements.length > 400) return 'At most 400 elements.';
    if (spec.background !== undefined && !COLOR.test(String(spec.background))) return 'Bad background color.';
    for (var i = 0; i < spec.elements.length; i++) {
      var e = spec.elements[i];
      if (!e || typeof e !== 'object' || Array.isArray(e)) return 'Element ' + i + ' must be an object.';
      for (var k in e) if (Object.prototype.hasOwnProperty.call(e, k) && FIELDS.indexOf(k) < 0) return 'Unknown field ' + k + ' on element ' + i + '.';
      if (TYPES.indexOf(e.type) < 0) return 'Unknown element type on element ' + i + '.';
      if (e.id !== undefined && !ID.test(String(e.id))) return 'Bad id on element ' + i + '.';
      if (e.d !== undefined && !PATH.test(String(e.d))) return 'Unsafe path on element ' + i + '.';
      if (e.stroke !== undefined && e.stroke !== 'none' && !COLOR.test(String(e.stroke))) return 'Bad color on element ' + i + '.';
      if (e.fill !== undefined && e.fill !== 'none' && !COLOR.test(String(e.fill))) return 'Bad color on element ' + i + '.';
      if (e.points !== undefined && (!Array.isArray(e.points) || e.points.length > 2000 || !e.points.every(isNum))) return 'Bad points on element ' + i + '.';
      if (e.text !== undefined && String(e.text).length > 500) return 'Text too long on element ' + i + '.';
    }
    return null;
  }

  function checkScene(spec) {
    if (!spec || !Array.isArray(spec.objects)) return 'Missing objects.';
    if (spec.objects.length > 200) return 'At most 200 objects.';
    for (var i = 0; i < spec.objects.length; i++) {
      var o = spec.objects[i];
      if (!o || typeof o !== 'object' || Array.isArray(o)) return 'Object ' + i + ' must be an object.';
      for (var k in o) if (Object.prototype.hasOwnProperty.call(o, k) && OBJECT_FIELDS.indexOf(k) < 0) return 'Unknown field ' + k + ' on object ' + i + '.';
      if (SHAPES.indexOf(o.shape) < 0) return 'Unknown shape on object ' + i + '.';
      if (o.animate !== undefined && ANIMATIONS.indexOf(o.animate) < 0) return 'Unknown animation on object ' + i + '.';
      if (o.color !== undefined && !COLOR.test(String(o.color))) return 'Bad color on object ' + i + '.';
      if (o.emissive !== undefined && !COLOR.test(String(o.emissive))) return 'Bad color on object ' + i + '.';
    }
    return null;
  }

  /** Only image data the app itself put in the spec; never a URL. */
  function safeImage(src) { return typeof src === 'string' && DATA_IMAGE.test(src) ? src : null; }

  /** Drawing order: by layer, then as given. */
  function ordered(elements) {
    return elements.map(function (e, i) { return { e: e, i: i }; })
      .sort(function (a, b) { return ((a.e.layer | 0) - (b.e.layer | 0)) || (a.i - b.i); })
      .map(function (x) { return x.e; });
  }

  /**
   * When each element draws. Strokes run at ~600 px/s (150 ms..1.2 s each), fills fade 200 ms after
   * their outline, text types in; everything fits in 12 s, so big drawings simply go faster.
   */
  function timeline(items, opts) {
    opts = opts || {};
    var cap = opts.capMs || 12000;
    var raw = items.map(function (it) {
      var ms;
      if (it.kind === 'text') ms = clamp((it.chars || 1) * 45, 150, 1200);
      else ms = clamp((it.length || 0) / 600 * 1000, 150, 1200);
      var fade = it.fill ? 200 : 0;
      return { ms: ms, fade: fade };
    });
    var total = raw.reduce(function (s, r) { return s + r.ms + r.fade; }, 0);
    var scale = total > cap ? cap / total : 1;
    var t = 0;
    return raw.map(function (r) {
      var start = t;
      var draw = r.ms * scale;
      var fade = r.fade * scale;
      t += draw + fade;
      return { start: start, drawEnd: start + draw, end: start + draw + fade };
    });
  }

  function easeOutBack(x) {
    var c1 = 1.70158, c3 = c1 + 1;
    return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
  }

  function easeInOut(x) { return x < 0.5 ? 2 * x * x : 1 - Math.pow(-2 * x + 2, 2) / 2; }

  /** Pop-in start times for 3D objects: 120 ms apart, all started within 6 s. */
  function stagger(count, stepMs, capMs) {
    var step = count > 1 ? Math.min(stepMs || 120, (capMs || 6000) / count) : 0;
    var out = [];
    for (var i = 0; i < count; i++) out.push(i * step);
    return out;
  }

  /**
   * Sobel edge magnitudes over grey values; returns the strongest `keep` share as a 0/1 mask.
   * Weak gradients (smooth skies, colour banding) never count as edges.
   */
  function edges(grey, w, h, keep, minMag) {
    var mag = new Float32Array(w * h);
    var values = [];
    for (var y = 1; y < h - 1; y++) {
      for (var x = 1; x < w - 1; x++) {
        var i = y * w + x;
        var gx = -grey[i - w - 1] - 2 * grey[i - 1] - grey[i + w - 1] + grey[i - w + 1] + 2 * grey[i + 1] + grey[i + w + 1];
        var gy = -grey[i - w - 1] - 2 * grey[i - w] - grey[i - w + 1] + grey[i + w - 1] + 2 * grey[i + w] + grey[i + w + 1];
        var m = Math.sqrt(gx * gx + gy * gy);
        mag[i] = m;
        values.push(m);
      }
    }
    values.sort(function (a, b) { return b - a; });
    var cut = values.length ? values[Math.min(values.length - 1, Math.floor(values.length * (keep || 0.12)))] : 0;
    var mask = new Uint8Array(w * h);
    var floor = minMag === undefined ? 60 : minMag;
    for (var j = 0; j < mask.length; j++) mask[j] = mag[j] > cut && mag[j] > floor ? 1 : 0;
    return mask;
  }

  /** 0 -> A, 25 -> Z, 26 -> AA. */
  function columnName(index) {
    var s = '';
    var n = index + 1;
    while (n > 0) {
      var r = (n - 1) % 26;
      s = String.fromCharCode(65 + r) + s;
      n = Math.floor((n - 1) / 26);
    }
    return s;
  }

  /** "B12" -> {col: 1, row: 11}. */
  function parseCell(ref) {
    var m = /^([A-Z]{1,3})([1-9][0-9]{0,5})$/.exec(String(ref));
    if (!m) return null;
    var col = 0;
    for (var i = 0; i < m[1].length; i++) col = col * 26 + (m[1].charCodeAt(i) - 64);
    return { col: col - 1, row: parseInt(m[2], 10) - 1 };
  }

  /** How long a block of `chars` takes to type at ~60 chars/s, when its page holds `pageChars`; a page never takes more than 6 s. */
  function typingMs(chars, pageChars) {
    var page = Math.max(chars, pageChars || 0, 1);
    var pageMs = Math.min(page * 1000 / 60, 6000);
    return pageMs * chars / page;
  }

  var api = {
    checkDrawing: checkDrawing,
    checkScene: checkScene,
    safeImage: safeImage,
    ordered: ordered,
    timeline: timeline,
    easeOutBack: easeOutBack,
    easeInOut: easeInOut,
    stagger: stagger,
    edges: edges,
    columnName: columnName,
    parseCell: parseCell,
    typingMs: typingMs,
    color: color,
    clamp: clamp,
    isNum: isNum
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.StudioCore = api;
})(typeof window !== 'undefined' ? window : this);
