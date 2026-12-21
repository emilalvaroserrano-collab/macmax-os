// Max Studio renderer. Input is JSON only (already checked in Kotlin, checked again here).
// Nothing from a spec is ever parsed as HTML or run as script: text goes in with textContent,
// attributes are set one by one from checked numbers and colours, images must be app-made data URLs.
(function () {
  'use strict';

  var C = window.StudioCore;
  var SVG_NS = 'http://www.w3.org/2000/svg';
  var EMBER = '#FF8A3D';
  var bridge = window.StudioBridge || {
    onRendered: function () {}, onError: function () {}, onSnapshot: function () {}, onExport: function () {}
  };

  var stage = document.getElementById('stage');
  var badge = document.getElementById('badge');
  var footer = document.getElementById('footer');
  var state = { kind: 'drawing', spec: null, reduced: false, frame: 0, finish: null, three: null, token: 0 };

  if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) state.reduced = true;

  // ---------- helpers ----------

  function el(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined && text !== null) n.textContent = String(text);
    return n;
  }

  function sv(tag, attrs) {
    var n = document.createElementNS(SVG_NS, tag);
    for (var k in attrs) if (Object.prototype.hasOwnProperty.call(attrs, k) && attrs[k] !== undefined && attrs[k] !== null) n.setAttribute(k, String(attrs[k]));
    return n;
  }

  function num(v, d) { return C.isNum(v) ? v : d; }

  function stopAnimation() {
    if (state.frame) cancelAnimationFrame(state.frame);
    state.frame = 0;
    state.finish = null;
  }

  function loop(step, done) {
    var t0 = performance.now();
    function tick(now) {
      var more = step(now - t0);
      if (more) state.frame = requestAnimationFrame(tick);
      else {
        state.frame = 0;
        state.finish = null;
        if (done) done();
      }
    }
    state.frame = requestAnimationFrame(tick);
  }

  function fail(message) {
    stopAnimation();
    stage.textContent = '';
    stage.appendChild(el('div', 'message', message));
    bridge.onError(String(message));
  }

  function setBadge(text) { badge.textContent = text; }
  function setFooter(text) { footer.textContent = text || ''; footer.style.display = text ? 'block' : 'none'; }

  function disposeThree() {
    var t = state.three;
    if (!t) return;
    t.alive = false;
    if (t.controls) t.controls.dispose();
    t.scene.traverse(function (o) {
      if (o.geometry) o.geometry.dispose();
      if (o.material) {
        if (o.material.map) o.material.map.dispose();
        o.material.dispose();
      }
    });
    t.renderer.dispose();
    state.three = null;
  }

  function reset(kind) {
    stopAnimation();
    disposeThree();
    stage.textContent = '';
    stage.className = 'stage stage-' + kind;
    setFooter('');
  }

  // ---------- 2D drawing ----------

  function strokeOf(e) {
    if (e.stroke !== undefined) return e.stroke;
    return e.fill !== undefined && e.fill !== 'none' ? 'none' : EMBER;
  }

  function pointsAttr(p) {
    var out = [];
    for (var i = 0; i + 1 < p.length; i += 2) out.push(p[i] + ',' + p[i + 1]);
    return out.join(' ');
  }

  function shape(e) {
    var common = {
      'data-id': e.id,
      stroke: strokeOf(e),
      'stroke-width': C.clamp(num(e.strokeWidth, 3), 0.5, 60),
      fill: e.fill !== undefined ? e.fill : 'none',
      'stroke-linecap': 'round',
      'stroke-linejoin': 'round'
    };
    var p = e.points || [];
    var n;
    switch (e.type) {
      case 'line':
        n = sv('line', { x1: num(p[0], num(e.x, 0)), y1: num(p[1], num(e.y, 0)), x2: num(p[2], num(e.w, 0)), y2: num(p[3], num(e.h, 0)) });
        break;
      case 'polyline': n = sv('polyline', { points: pointsAttr(p) }); break;
      case 'polygon': n = sv('polygon', { points: pointsAttr(p) }); break;
      case 'path': n = sv('path', { d: e.d || '' }); break;
      case 'circle': n = sv('circle', { cx: num(e.x, 0), cy: num(e.y, 0), r: Math.max(0, num(e.r, 0)) }); break;
      case 'ellipse': n = sv('ellipse', { cx: num(e.x, 0), cy: num(e.y, 0), rx: Math.max(0, num(e.w, 0) / 2), ry: Math.max(0, num(e.h, 0) / 2) }); break;
      case 'rect': n = sv('rect', { x: num(e.x, 0), y: num(e.y, 0), width: Math.max(0, num(e.w, 0)), height: Math.max(0, num(e.h, 0)) }); break;
      case 'text':
        n = sv('text', {
          x: num(e.x, 0), y: num(e.y, 0), 'font-size': C.clamp(num(e.size, 40), 4, 400),
          'font-family': 'Inter, sans-serif', fill: e.fill && e.fill !== 'none' ? e.fill : (e.stroke && e.stroke !== 'none' ? e.stroke : '#111111')
        });
        n.textContent = String(e.text || '');
        if (e.id) n.setAttribute('data-id', e.id);
        return n;
      default: return null;
    }
    for (var k in common) if (common[k] !== undefined) n.setAttribute(k, String(common[k]));
    return n;
  }

  function buildSvg(spec) {
    var svg = sv('svg', { viewBox: '0 0 1000 1000', xmlns: SVG_NS, width: '1000', height: '1000' });
    svg.appendChild(sv('rect', { width: 1000, height: 1000, fill: C.color(spec.background, '#FFFFFF') }));
    var nodes = [];
    C.ordered(spec.elements).forEach(function (e) {
      var n = shape(e);
      if (n) {
        svg.appendChild(n);
        nodes.push({ e: e, n: n });
      }
    });
    return { svg: svg, nodes: nodes };
  }

  function renderDrawing(spec, opts) {
    var err = C.checkDrawing(spec);
    if (err) return fail(err);
    reset('drawing');
    setBadge('Max Studio · Drawing');
    var built = buildSvg(spec);
    built.svg.removeAttribute('width');
    built.svg.removeAttribute('height');
    built.svg.setAttribute('class', 'canvas-svg');
    stage.appendChild(built.svg);

    var changed = opts.changed;
    var animate = opts.animate && !state.reduced;
    var moving = built.nodes.filter(function (x) { return animate && (!changed || changed.indexOf(x.e.id) >= 0); });
    if (!moving.length) return bridge.onRendered('drawing');

    var glow = sv('circle', { r: 22, fill: EMBER, opacity: 0.25 });
    var pen = sv('circle', { r: 9, fill: EMBER });
    built.svg.appendChild(glow);
    built.svg.appendChild(pen);

    var items = moving.map(function (x) {
      var isText = x.e.type === 'text';
      var length = 0;
      if (!isText && x.n.getAttribute('stroke') !== 'none' && x.n.getTotalLength) {
        try { length = x.n.getTotalLength(); } catch (ignore) { length = 0; }
      }
      var fill = !isText && x.n.getAttribute('fill') !== 'none';
      return { x: x, kind: isText ? 'text' : 'stroke', length: length, fill: fill, chars: isText ? String(x.e.text || '').length : 0 };
    });
    var times = C.timeline(items);
    items.forEach(function (it) {
      var n = it.x.n;
      if (it.kind === 'text') { it.full = n.textContent; n.textContent = ''; return; }
      if (it.length > 0) { n.setAttribute('stroke-dasharray', String(it.length)); n.setAttribute('stroke-dashoffset', String(it.length)); }
      if (it.fill) n.setAttribute('fill-opacity', '0');
    });

    function settle() {
      items.forEach(function (it) {
        var n = it.x.n;
        if (it.kind === 'text') n.textContent = it.full;
        n.removeAttribute('stroke-dasharray');
        n.removeAttribute('stroke-dashoffset');
        n.removeAttribute('fill-opacity');
      });
      if (pen.parentNode) pen.parentNode.removeChild(pen);
      if (glow.parentNode) glow.parentNode.removeChild(glow);
    }

    var end = times.length ? times[times.length - 1].end : 0;
    state.finish = function () { stopAnimation(); settle(); bridge.onRendered('drawing'); };
    loop(function (t) {
      var penAt = null;
      for (var i = 0; i < items.length; i++) {
        var it = items[i], tm = times[i], n = it.x.n;
        var p = C.clamp((t - tm.start) / Math.max(1, tm.drawEnd - tm.start), 0, 1);
        if (it.kind === 'text') {
          n.textContent = it.full.slice(0, Math.round(it.full.length * p));
          if (p > 0 && p < 1) penAt = { x: num(it.x.e.x, 0), y: num(it.x.e.y, 0) };
        } else {
          if (it.length > 0) {
            n.setAttribute('stroke-dashoffset', String(it.length * (1 - p)));
            if (p > 0 && p < 1) {
              try { penAt = n.getPointAtLength(it.length * p); } catch (ignore) { penAt = null; }
            }
          }
          if (it.fill) n.setAttribute('fill-opacity', String(C.clamp((t - tm.drawEnd) / Math.max(1, tm.end - tm.drawEnd), 0, 1)));
        }
      }
      if (penAt) {
        pen.setAttribute('cx', penAt.x); pen.setAttribute('cy', penAt.y);
        glow.setAttribute('cx', penAt.x); glow.setAttribute('cy', penAt.y);
        pen.setAttribute('opacity', '1'); glow.setAttribute('opacity', '0.25');
      } else {
        pen.setAttribute('opacity', '0'); glow.setAttribute('opacity', '0');
      }
      return t < end;
    }, function () { settle(); bridge.onRendered('drawing'); });
  }

  function drawingPng(spec, size, mime) {
    return new Promise(function (resolve) {
      var built = buildSvg(spec);
      built.svg.setAttribute('width', String(size));
      built.svg.setAttribute('height', String(size));
      var xml = new XMLSerializer().serializeToString(built.svg);
      var img = new Image();
      img.onload = function () {
        var c = document.createElement('canvas');
        c.width = size; c.height = size;
        c.getContext('2d').drawImage(img, 0, 0, size, size);
        resolve(c.toDataURL(mime, 0.9));
      };
      img.onerror = function () { resolve(''); };
      img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(xml);
    });
  }

  // ---------- 3D ----------

  function vec(a, d) {
    return Array.isArray(a) && a.length === 3 && a.every(C.isNum) ? a : d;
  }

  function textTexture(T, text, colorHex) {
    var canvas = document.createElement('canvas');
    var ctx = canvas.getContext('2d');
    var font = 'bold 96px Inter, sans-serif';
    ctx.font = font;
    var w = Math.min(2048, Math.ceil(ctx.measureText(text).width) + 48);
    canvas.width = w; canvas.height = 144;
    ctx.font = font;
    ctx.fillStyle = colorHex;
    ctx.textBaseline = 'middle';
    ctx.fillText(text, 24, 72);
    var tex = new T.CanvasTexture(canvas);
    tex.colorSpace = T.SRGBColorSpace;
    return { tex: tex, aspect: w / 144 };
  }

  function geometry(T, o) {
    var s = Array.isArray(o.size) ? o.size.filter(C.isNum) : [];
    function at(i, d) { return C.clamp(s.length > i ? s[i] : d, 0.01, 100); }
    switch (o.shape) {
      case 'box': return new T.BoxGeometry(at(0, 1), at(1, at(0, 1)), at(2, at(0, 1)));
      case 'sphere': return new T.SphereGeometry(at(0, 0.5), 48, 32);
      case 'cylinder': return new T.CylinderGeometry(at(0, 0.5), at(0, 0.5), at(1, 1), 48);
      case 'cone': return new T.ConeGeometry(at(0, 0.5), at(1, 1), 48);
      case 'torus': return new T.TorusGeometry(at(0, 0.6), at(1, 0.2), 32, 96);
      case 'plane': return new T.PlaneGeometry(at(0, 1), at(1, at(0, 1)));
      case 'capsule': return new T.CapsuleGeometry(at(0, 0.4), at(1, 1), 8, 24);
      default: return null;
    }
  }

  function makeObject(T, o) {
    var material;
    var geo;
    if (o.shape === 'text') {
      var t = textTexture(T, String(o.text || '').slice(0, 200), C.color(o.color, '#FFFFFF'));
      var h = C.clamp(Array.isArray(o.size) && C.isNum(o.size[0]) ? o.size[0] : 0.5, 0.01, 100);
      geo = new T.PlaneGeometry(h * t.aspect, h);
      material = new T.MeshStandardMaterial({ map: t.tex, transparent: true, side: T.DoubleSide, roughness: 0.8 });
    } else {
      geo = geometry(T, o);
      var params = {
        color: new T.Color(C.color(o.color, '#C9CDD6')),
        metalness: C.clamp(num(o.metalness, 0.1), 0, 1),
        roughness: C.clamp(num(o.roughness, 0.6), 0, 1),
        emissive: new T.Color(C.color(o.emissive, '#000000'))
      };
      if (o.shape === 'plane') params.side = T.DoubleSide;
      material = new T.MeshStandardMaterial(params);
    }
    var mesh = new T.Mesh(geo, material);
    var p = vec(o.position, [0, 0, 0]).map(function (v) { return C.clamp(v, -500, 500); });
    var r = vec(o.rotation, [0, 0, 0]);
    mesh.position.set(p[0], p[1], p[2]);
    mesh.rotation.set(T.MathUtils.degToRad(r[0]), T.MathUtils.degToRad(r[1]), T.MathUtils.degToRad(r[2]));
    mesh.userData = { id: o.id, animate: o.animate || 'none', base: p.slice(), baseRot: mesh.rotation.y, orbitAngle: Math.atan2(p[2], p[0]), orbitRadius: Math.hypot(p[0], p[2]) || 2 };
    return mesh;
  }

  function addLights(T, scene, lights) {
    var list = Array.isArray(lights) && lights.length ? lights.slice(0, 8) : [
      { type: 'ambient', intensity: 0.6 },
      { type: 'directional', intensity: 1.4, position: [5, 10, 7] }
    ];
    list.forEach(function (l) {
      var colorValue = new T.Color(C.color(l.color, '#FFFFFF'));
      var intensity = C.clamp(num(l.intensity, 1), 0, 20);
      var pos = vec(l.position, [5, 10, 7]);
      var light;
      if (l.type === 'ambient') light = new T.AmbientLight(colorValue, intensity);
      else if (l.type === 'point') light = new T.PointLight(colorValue, intensity * 10, 0, 2);
      else if (l.type === 'spot') light = new T.SpotLight(colorValue, intensity * 10);
      else light = new T.DirectionalLight(colorValue, intensity);
      if (l.type !== 'ambient') light.position.set(pos[0], pos[1], pos[2]);
      scene.add(light);
    });
  }

  function renderScene(spec, opts) {
    var err = C.checkScene(spec);
    if (err) return fail(err);
    var T = window.MaxThree;
    if (!T) {
      // The engine is bundled with the app and loaded on first use; it never comes from the network.
      if (opts.loading) return fail('3D engine missing.');
      var s = document.createElement('script');
      s.src = 'three-bundle.js';
      s.onload = function () { if (state.token !== opts.token) return; opts.loading = true; renderScene(spec, opts); };
      s.onerror = function () { fail('3D engine missing.'); };
      document.head.appendChild(s);
      return;
    }
    reset('3d');
    setBadge('Max Studio · 3D');

    var renderer = new T.WebGLRenderer({ antialias: true, preserveDrawingBuffer: true });
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    renderer.outputColorSpace = T.SRGBColorSpace;
    stage.appendChild(renderer.domElement);
    var scene = new T.Scene();
    scene.background = new T.Color(C.color(spec.background, '#101216'));
    var cam = spec.camera || {};
    var camera = new T.PerspectiveCamera(C.clamp(num(cam.fov, 50), 10, 120), 1, 0.05, 2000);
    var cp = vec(cam.position, [6, 5, 8]);
    var look = vec(cam.lookAt, [0, 0, 0]);
    camera.position.set(cp[0], cp[1], cp[2]);
    addLights(T, scene, spec.lights);

    var byId = {};
    var meshes = spec.objects.map(function (o) {
      var m = makeObject(T, o);
      if (o.id) byId[o.id] = m;
      return { o: o, m: m };
    });
    meshes.forEach(function (x) {
      var parent = x.o.parent && byId[x.o.parent] && byId[x.o.parent] !== x.m ? byId[x.o.parent] : scene;
      parent.add(x.m);
    });

    var controls = new T.OrbitControls(camera, renderer.domElement);
    controls.target.set(look[0], look[1], look[2]);
    controls.enableDamping = true;
    controls.update();
    var t3 = { renderer: renderer, scene: scene, camera: camera, controls: controls, alive: true, touched: false };
    controls.addEventListener('start', function () { t3.touched = true; });
    state.three = t3;

    function resize() {
      var w = stage.clientWidth || 1, h = stage.clientHeight || 1;
      renderer.setSize(w, h, false);
      renderer.domElement.style.width = w + 'px';
      renderer.domElement.style.height = h + 'px';
      camera.aspect = w / h;
      camera.updateProjectionMatrix();
    }
    resize();
    t3.resize = resize;

    var still = state.reduced || !opts.animate;
    var changed = opts.changed;
    var popping = meshes.filter(function (x) { return !still && (!changed || changed.indexOf(x.o.id) >= 0); });
    var starts = C.stagger(popping.length, 120, 6000);
    popping.forEach(function (x, i) { x.m.userData.pop = starts[i]; x.m.scale.setScalar(0.0001); });
    var popEnd = popping.length ? starts[starts.length - 1] + 250 : 0;
    var orbit = !still && !changed;
    var radius = Math.hypot(cp[0] - look[0], cp[2] - look[2]);
    var startAngle = Math.atan2(cp[2] - look[2], cp[0] - look[0]);
    var t0 = performance.now();
    var reported = false;

    function frame(now) {
      if (!t3.alive) return;
      var t = now - t0;
      var sec = t / 1000;
      meshes.forEach(function (x) {
        var u = x.m.userData;
        var s = 1;
        if (u.pop !== undefined) s = C.easeOutBack(C.clamp((t - u.pop) / 250, 0, 1));
        if (!state.reduced) {
          if (u.animate === 'spin') x.m.rotation.y = u.baseRot + sec * 0.8;
          else if (u.animate === 'bob') x.m.position.y = u.base[1] + Math.sin(sec * 2) * 0.25;
          else if (u.animate === 'pulse') s *= 1 + 0.06 * Math.sin(sec * 3);
          else if (u.animate === 'orbit') {
            var a = u.orbitAngle + sec * 0.5;
            x.m.position.x = Math.cos(a) * u.orbitRadius;
            x.m.position.z = Math.sin(a) * u.orbitRadius;
          }
        }
        x.m.scale.setScalar(Math.max(0.0001, s));
      });
      if (orbit && !t3.touched && t > popEnd && t < popEnd + 8000) {
        var a2 = startAngle + C.easeInOut((t - popEnd) / 8000) * Math.PI * 2;
        camera.position.x = look[0] + Math.cos(a2) * radius;
        camera.position.z = look[2] + Math.sin(a2) * radius;
      }
      controls.update();
      renderer.render(scene, camera);
      if (!reported && t >= popEnd) { reported = true; bridge.onRendered('3d'); }
      state.frame = requestAnimationFrame(frame);
    }
    state.finish = function () {
      meshes.forEach(function (x) { delete x.m.userData.pop; });
      orbit = false;
    };
    state.frame = requestAnimationFrame(frame);
  }

  function base64OfBuffer(buf) {
    var bytes = new Uint8Array(buf);
    var out = '';
    for (var i = 0; i < bytes.length; i += 0x8000) out += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(out);
  }

  // ---------- image ----------

  function aspectRatio(a) {
    var m = /^(\d+):(\d+)$/.exec(String(a || '1:1'));
    return m ? parseInt(m[1], 10) / parseInt(m[2], 10) : 1;
  }

  function imageFrame(ratio) {
    var box = el('div', 'image-frame');
    var w = stage.clientWidth - 32, h = stage.clientHeight - 80;
    var fw = Math.min(w, h * ratio);
    box.style.width = Math.max(120, fw) + 'px';
    box.style.height = Math.max(120, fw / ratio) + 'px';
    var canvas = document.createElement('canvas');
    canvas.width = Math.round(Math.max(120, fw) * Math.min(window.devicePixelRatio || 1, 2));
    canvas.height = Math.round(canvas.width / ratio);
    box.appendChild(canvas);
    stage.appendChild(box);
    return { box: box, canvas: canvas };
  }

  function renderImagining(spec) {
    reset('image');
    setBadge('Max Studio · Image');
    var f = imageFrame(aspectRatio(spec.aspect));
    stage.appendChild(el('div', 'caption', 'Imagining…'));
    var ctx = f.canvas.getContext('2d');
    var W = f.canvas.width, H = f.canvas.height;
    var lines = [];
    loop(function (t) {
      ctx.fillStyle = '#15171B';
      ctx.fillRect(0, 0, W, H);
      for (var i = 0; i < 5; i++) {
        var x = W * (0.5 + 0.35 * Math.sin(t / 1900 + i * 1.7));
        var y = H * (0.5 + 0.35 * Math.cos(t / 2300 + i * 2.1));
        var g = ctx.createRadialGradient(x, y, 0, x, y, Math.max(W, H) * 0.45);
        g.addColorStop(0, i % 2 ? 'rgba(255,138,61,0.22)' : 'rgba(120,140,255,0.16)');
        g.addColorStop(1, 'rgba(0,0,0,0)');
        ctx.fillStyle = g;
        ctx.fillRect(0, 0, W, H);
      }
      if (!state.reduced && Math.random() < 0.06) lines.push({ x: Math.random() * W, y: Math.random() * H, a: Math.random() * 6.28, l: 20 + Math.random() * W * 0.25, born: t });
      lines = lines.filter(function (l) { return t - l.born < 1600; });
      ctx.lineWidth = 1.5;
      lines.forEach(function (l) {
        var life = (t - l.born) / 1600;
        ctx.strokeStyle = 'rgba(230,230,235,' + (0.35 * (1 - life)) + ')';
        ctx.beginPath();
        ctx.moveTo(l.x, l.y);
        ctx.lineTo(l.x + Math.cos(l.a) * l.l * Math.min(1, life * 3), l.y + Math.sin(l.a) * l.l * Math.min(1, life * 3));
        ctx.stroke();
      });
      return true;
    });
  }

  function pixelated(img, W, H, block) {
    var small = document.createElement('canvas');
    small.width = Math.max(1, Math.round(W / block));
    small.height = Math.max(1, Math.round(H / block));
    small.getContext('2d').drawImage(img, 0, 0, small.width, small.height);
    return small;
  }

  function sketchLayer(img, W, H) {
    var scale = Math.min(1, 320 / Math.max(img.naturalWidth, img.naturalHeight));
    var sw = Math.max(3, Math.round(img.naturalWidth * scale)), sh = Math.max(3, Math.round(img.naturalHeight * scale));
    var c = document.createElement('canvas');
    c.width = sw; c.height = sh;
    var cx = c.getContext('2d');
    cx.drawImage(img, 0, 0, sw, sh);
    var px = cx.getImageData(0, 0, sw, sh).data;
    var grey = new Float32Array(sw * sh);
    for (var i = 0; i < grey.length; i++) grey[i] = 0.299 * px[i * 4] + 0.587 * px[i * 4 + 1] + 0.114 * px[i * 4 + 2];
    var mask = C.edges(grey, sw, sh, 0.12);
    var points = [];
    for (var y = 0; y < sh; y++) for (var x = 0; x < sw; x++) if (mask[y * sw + x]) points.push({ x: x * W / sw, y: y * H / sh, k: x + y * 0.6 + Math.random() * 30 });
    points.sort(function (a, b) { return a.k - b.k; });
    return { points: points, dot: Math.max(1.2, W / sw * 0.9) };
  }

  function renderReady(spec) {
    var src = C.safeImage(spec.src);
    if (!src) return fail('Image data missing.');
    reset('image');
    var ai = spec.ai !== false;
    setBadge(ai ? 'Made with AI · Max Studio' : 'Max Studio · Photo');
    var img = new Image();
    img.onerror = function () { fail('Could not show the image.'); };
    img.onload = function () {
      var f = imageFrame(img.naturalWidth / Math.max(1, img.naturalHeight));
      if (ai) f.box.appendChild(el('div', 'ai-tag', 'Made with AI'));
      var ctx = f.canvas.getContext('2d');
      var W = f.canvas.width, H = f.canvas.height;

      function final() {
        ctx.globalAlpha = 1;
        ctx.imageSmoothingEnabled = true;
        ctx.drawImage(img, 0, 0, W, H);
      }
      function done() {
        final();
        if (f.box.animate && !state.reduced) f.box.animate([{ transform: 'scale(1.02)' }, { transform: 'scale(1)' }], { duration: 400, easing: 'ease-out' });
        bridge.onRendered('image');
      }
      if (state.reduced || spec.animate === false || !ai) {
        if (f.canvas.animate) f.canvas.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 300 });
        final();
        bridge.onRendered('image');
        return;
      }

      var sk = sketchLayer(img, W, H);
      var sketch = document.createElement('canvas');
      sketch.width = W; sketch.height = H;
      var sctx = sketch.getContext('2d');
      sctx.fillStyle = 'rgba(25,25,30,0.85)';
      var drawn = 0;
      var blocks = [32, 16, 8].map(function (b) { return pixelated(img, W, H, b); });
      var mask = document.createElement('canvas');
      mask.width = W; mask.height = H;
      var mctx = mask.getContext('2d');
      var paint = document.createElement('canvas');
      paint.width = W; paint.height = H;
      var pctx = paint.getContext('2d');
      var brush = Math.max(W, H) * 0.09;

      state.finish = function () { stopAnimation(); done(); };
      loop(function (t) {
        ctx.fillStyle = '#F4F1EA';
        ctx.globalAlpha = 1;
        ctx.fillRect(0, 0, W, H);
        if (t >= 1500) {
          var bi = t < 2000 ? 0 : (t < 2500 ? 1 : 2);
          ctx.imageSmoothingEnabled = false;
          ctx.globalAlpha = 0.92;
          ctx.drawImage(blocks[bi], 0, 0, W, H);
          ctx.globalAlpha = 1;
        }
        if (t >= 3000) {
          var p = C.clamp((t - 3000) / 2000, 0, 1);
          var rows = 6;
          var along = p * rows;
          mctx.fillStyle = '#000';
          for (var r = 0; r < Math.ceil(along); r++) {
            var part = Math.min(1, along - r);
            var y = (r + 0.5) * H / rows;
            var steps = 18;
            for (var s = 0; s <= Math.round(steps * part); s++) {
              var x = r % 2 ? W - (s / steps) * W : (s / steps) * W;
              mctx.beginPath();
              mctx.arc(x, y + Math.sin(s * 1.3 + r) * brush * 0.3, brush * (0.9 + 0.3 * Math.sin(s + r)), 0, Math.PI * 2);
              mctx.fill();
            }
          }
          pctx.globalCompositeOperation = 'source-over';
          pctx.clearRect(0, 0, W, H);
          pctx.drawImage(img, 0, 0, W, H);
          pctx.globalCompositeOperation = 'destination-in';
          pctx.drawImage(mask, 0, 0);
          ctx.imageSmoothingEnabled = true;
          ctx.drawImage(paint, 0, 0);
          ctx.globalAlpha = 1 - p;
        }
        var target = Math.round(sk.points.length * C.clamp(t / 1500, 0, 1));
        for (; drawn < target; drawn++) sctx.fillRect(sk.points[drawn].x, sk.points[drawn].y, sk.dot, sk.dot);
        ctx.drawImage(sketch, 0, 0);
        ctx.globalAlpha = 1;
        return t < 5000;
      }, done);
    };
    img.src = src;
  }

  function renderRefused(spec) {
    reset('image');
    setBadge('Max Studio · Image');
    stage.appendChild(el('div', 'message', spec.message || 'The image could not be made. Try a different description.'));
    bridge.onRendered('image');
  }

  // ---------- documents ----------

  function typer(node, text) {
    var shown = el('span', null, '');
    var rest = el('span', 'unrevealed', text);
    node.appendChild(shown);
    node.appendChild(rest);
    return { len: text.length, set: function (n) { shown.textContent = text.slice(0, n); rest.textContent = text.slice(n); } };
  }

  function textNode(tag, cls, text, typers, plain) {
    var n = el(tag, cls);
    if (plain) n.textContent = text; else typers.push(typer(n, text));
    return n;
  }

  function styleBlock(n, b) {
    if (b.bold) n.style.fontWeight = '700';
    if (b.italic) n.style.fontStyle = 'italic';
    if (b.align === 'center' || b.align === 'right' || b.align === 'left') n.style.textAlign = b.align;
  }

  function block(b, images, typers, plain, reveals) {
    var n;
    switch (b.type) {
      case 'heading': {
        var lv = C.clamp(b.level | 0 || 1, 1, 3);
        n = textNode('h' + lv, null, String(b.text || ''), typers, plain);
        break;
      }
      case 'paragraph': n = textNode('p', null, String(b.text || ''), typers, plain); break;
      case 'quote': n = textNode('blockquote', null, String(b.text || ''), typers, plain); break;
      case 'bullets':
      case 'numbered':
        n = el(b.type === 'bullets' ? 'ul' : 'ol');
        (b.items || []).forEach(function (it) { n.appendChild(textNode('li', null, String(it), typers, plain)); });
        break;
      case 'table':
        n = el('table');
        (b.rows || []).forEach(function (row, ri) {
          var tr = el('tr');
          (row || []).forEach(function (cell) { tr.appendChild(el(ri === 0 ? 'th' : 'td', null, String(cell))); });
          n.appendChild(tr);
          reveals.push(tr);
        });
        break;
      case 'image': {
        n = el('figure');
        var src = C.safeImage(images && images[b.image_ref]);
        if (src) {
          var img = el('img');
          img.src = src;
          n.appendChild(img);
          reveals.push(img);
        } else n.appendChild(el('div', 'missing', 'Image not found'));
        if (b.text) n.appendChild(el('figcaption', null, String(b.text)));
        break;
      }
      case 'page_break': n = el('div', 'page-break'); break;
      default: n = el('p', null, String(b.text || ''));
    }
    styleBlock(n, b);
    return n;
  }

  function newPage(container) {
    var page = el('div', 'page');
    var body = el('div', 'page-body');
    page.appendChild(body);
    container.appendChild(page);
    return body;
  }

  function runTyping(typers, reveals, pageChars, kind) {
    if (!typers.length && !reveals.length) return bridge.onRendered(kind);
    var times = [];
    var t = 0;
    typers.forEach(function (ty) {
      var ms = C.typingMs(ty.len, pageChars);
      times.push({ start: t, end: t + ms });
      t += ms;
      ty.set(0);
    });
    reveals.forEach(function (r) { r.style.opacity = '0'; });
    var revealStep = Math.min(120, 3000 / Math.max(1, reveals.length));
    var end = Math.max(t, reveals.length * revealStep + 250);
    state.finish = function () {
      stopAnimation();
      typers.forEach(function (ty) { ty.set(ty.len); });
      reveals.forEach(function (r) { r.style.opacity = '1'; r.style.transform = ''; });
      bridge.onRendered(kind);
    };
    loop(function (now) {
      typers.forEach(function (ty, i) {
        var p = C.clamp((now - times[i].start) / Math.max(1, times[i].end - times[i].start), 0, 1);
        ty.set(Math.round(ty.len * p));
      });
      reveals.forEach(function (r, i) {
        var p = C.clamp((now - i * revealStep) / 250, 0, 1);
        r.style.opacity = String(p);
        r.style.transform = 'translateY(' + ((1 - p) * 8) + 'px)';
      });
      return now < end;
    }, function () { typers.forEach(function (ty) { ty.set(ty.len); }); bridge.onRendered(kind); });
  }

  function renderDoc(spec, opts) {
    reset('doc');
    setBadge('Max Studio · Document');
    var plain = state.reduced || !opts.animate;
    var container = el('div', 'pages');
    stage.appendChild(container);
    var typers = [];
    var reveals = [];
    var nodes = (spec.blocks || []).map(function (b) { return { b: b, n: block(b, spec.images, typers, plain, reveals) }; });
    var title = el('div', 'doc-title', spec.title || 'Document');
    var body = newPage(container);
    body.appendChild(title);
    var pages = 1;
    var limit = body.clientHeight;
    nodes.forEach(function (x) {
      if (x.b.type === 'page_break') { body = newPage(container); pages++; return; }
      body.appendChild(x.n);
      if (body.scrollHeight > limit + 1 && body.childNodes.length > 1) {
        body.removeChild(x.n);
        body = newPage(container);
        pages++;
        body.appendChild(x.n);
      }
    });
    setFooter(pages === 1 ? '1 page' : pages + ' pages');
    var chars = typers.reduce(function (s, ty) { return s + ty.len; }, 0);
    if (plain) { typers.forEach(function (ty) { ty.set(ty.len); }); return bridge.onRendered('doc'); }
    runTyping(typers, reveals, chars / pages, 'doc');
  }

  function renderSheet(spec, opts) {
    reset('sheet');
    setBadge('Max Studio · Sheet');
    var sheets = Array.isArray(spec.sheets) && spec.sheets.length ? spec.sheets : [{ name: 'Sheet1', cells: {} }];
    var current = C.clamp(opts.sheet | 0, 0, sheets.length - 1);
    var bar = el('div', 'formula-bar');
    var name = el('span', 'cell-name', 'A1');
    var raw = el('span', 'cell-raw', '');
    bar.appendChild(name);
    bar.appendChild(raw);
    stage.appendChild(bar);
    var wrap = el('div', 'grid-wrap');
    stage.appendChild(wrap);
    var tabs = el('div', 'tabs');
    stage.appendChild(tabs);

    function show(index, animate) {
      current = index;
      wrap.textContent = '';
      tabs.textContent = '';
      sheets.forEach(function (s, i) {
        var b = el('button', i === index ? 'tab active' : 'tab', s.name || ('Sheet' + (i + 1)));
        b.addEventListener('click', function () { show(i, false); });
        tabs.appendChild(b);
      });
      var s = sheets[index];
      var cells = s.cells || {};
      var maxRow = 0, maxCol = 0;
      Object.keys(cells).forEach(function (ref) {
        var p = C.parseCell(ref);
        if (p) { maxRow = Math.max(maxRow, p.row); maxCol = Math.max(maxCol, p.col); }
      });
      var rows = Math.min(200, maxRow + 6), cols = Math.min(50, maxCol + 4);
      var table = el('table', 'grid');
      var head = el('tr');
      head.appendChild(el('th', 'corner', ''));
      for (var c = 0; c < cols; c++) {
        var letter = C.columnName(c);
        var th = el('th', null, letter);
        var width = s.widths && C.isNum(s.widths[letter]) ? C.clamp(s.widths[letter], 2, 100) : 10;
        th.style.minWidth = (width * 8 + 16) + 'px';
        head.appendChild(th);
      }
      table.appendChild(head);
      var rowNodes = [];
      for (var r = 0; r < rows; r++) {
        var tr = el('tr');
        tr.appendChild(el('th', 'row-num', String(r + 1)));
        for (var cc = 0; cc < cols; cc++) {
          var ref = C.columnName(cc) + (r + 1);
          var cell = cells[ref];
          var td = el('td', cell && cell.num ? 'num' : null, cell ? cell.show : '');
          td.setAttribute('data-ref', ref);
          (function (refName, value) {
            td.addEventListener('click', function () {
              var prev = table.querySelector('td.selected');
              if (prev) prev.classList.remove('selected');
              this.classList.add('selected');
              name.textContent = refName;
              raw.textContent = value ? value.raw : '';
            });
          })(ref, cell);
          tr.appendChild(td);
        }
        table.appendChild(tr);
        rowNodes.push(tr);
      }
      wrap.appendChild(table);
      var first = cells.A1;
      raw.textContent = first ? first.raw : '';
      if (!animate) return bridge.onRendered('sheet');
      var used = rowNodes.slice(0, maxRow + 1);
      var step = Math.min(60, 4000 / Math.max(1, used.length));
      used.forEach(function (tr2) { tr2.style.opacity = '0'; });
      state.finish = function () { stopAnimation(); used.forEach(function (tr3) { tr3.style.opacity = '1'; tr3.classList.remove('flash'); }); bridge.onRendered('sheet'); };
      loop(function (t) {
        used.forEach(function (tr4, i) {
          var p = C.clamp((t - i * step) / 200, 0, 1);
          tr4.style.opacity = String(p);
          if (p > 0 && p < 1) tr4.classList.add('flash'); else tr4.classList.remove('flash');
        });
        return t < used.length * step + 200;
      }, function () { bridge.onRendered('sheet'); });
    }
    show(current, opts.animate && !state.reduced);
  }

  function slideNode(s, images, typers, plain) {
    var n = el('div', 'slide layout-' + (s.layout || 'bullets'));
    function list(items) {
      var ul = el('ul');
      [].concat(items || []).slice(0, 12).forEach(function (it) { ul.appendChild(textNode('li', null, String(it), typers, plain)); });
      return ul;
    }
    if (s.layout === 'quote') {
      n.appendChild(textNode('blockquote', null, String(s.title || ''), typers, plain));
      if (s.bullets && s.bullets.length) n.appendChild(el('div', 'by', String(s.bullets[0])));
      return n;
    }
    n.appendChild(textNode(s.layout === 'title' ? 'h1' : 'h2', null, String(s.title || ''), typers, plain));
    if (s.layout === 'title') {
      if (s.bullets && s.bullets.length) n.appendChild(textNode('p', 'subtitle', String(s.bullets[0]), typers, plain));
    } else if (s.layout === 'two_column') {
      var cols = el('div', 'columns');
      cols.appendChild(list(s.left));
      cols.appendChild(list(s.right));
      n.appendChild(cols);
    } else if (s.layout === 'image') {
      var src = C.safeImage(images && images[s.image_ref]);
      if (src) { var img = el('img'); img.src = src; n.appendChild(img); } else n.appendChild(el('div', 'missing', 'Image not found'));
    } else n.appendChild(list(s.bullets));
    return n;
  }

  function renderSlides(spec, opts) {
    reset('slides');
    setBadge('Max Studio · Slides');
    var slides = Array.isArray(spec.slides) ? spec.slides : [];
    var strip = el('div', 'strip');
    var main = el('div', 'main-slide');
    var notes = el('div', 'notes');
    stage.appendChild(strip);
    var right = el('div', 'slide-area');
    right.appendChild(main);
    right.appendChild(notes);
    stage.appendChild(right);
    var plain = state.reduced || !opts.animate;
    var thumbs = [];

    function select(i, animate) {
      main.textContent = '';
      var typers = [];
      var s = slides[i];
      if (!s) return;
      main.appendChild(slideNode(s, spec.images, typers, !animate));
      notes.textContent = s.notes ? String(s.notes) : '';
      thumbs.forEach(function (t, k) { t.classList.toggle('active', k === i); });
      setFooter('Slide ' + (i + 1) + ' of ' + slides.length);
      return typers;
    }

    slides.forEach(function (s, i) {
      var t = el('div', 'thumb');
      var inner = slideNode(s, spec.images, [], true);
      inner.classList.add('mini');
      t.appendChild(inner);
      t.appendChild(el('span', 'thumb-num', String(i + 1)));
      t.addEventListener('click', function () { stopAnimation(); select(i, false); });
      strip.appendChild(t);
      thumbs.push(t);
    });
    var start = C.clamp(opts.slide | 0, 0, Math.max(0, slides.length - 1));
    var typers = select(start, !plain) || [];
    if (plain) return bridge.onRendered('slides');
    var chars = typers.reduce(function (s2, ty) { return s2 + ty.len; }, 0);
    runTyping(typers, thumbs, chars, 'slides');
  }

  // ---------- entry points (called from Kotlin only) ----------

  function render(kind, json, optsJson) {
    var spec, opts;
    try {
      spec = JSON.parse(json);
      opts = optsJson ? JSON.parse(optsJson) : {};
    } catch (e) {
      return fail('Studio received a broken spec.');
    }
    if (typeof opts.reduced === 'boolean') state.reduced = opts.reduced;
    opts.animate = opts.animate !== false;
    opts.changed = Array.isArray(opts.changed) ? opts.changed : null;
    opts.token = ++state.token;
    state.kind = kind;
    state.spec = spec;
    try {
      switch (kind) {
        case 'drawing': renderDrawing(spec, opts); break;
        case '3d': renderScene(spec, opts); break;
        case 'image':
          if (spec.phase === 'ready') renderReady(spec);
          else if (spec.phase === 'refused') renderRefused(spec);
          else renderImagining(spec);
          break;
        case 'doc': renderDoc(spec, opts); break;
        case 'sheet': renderSheet(spec, opts); break;
        case 'slides': renderSlides(spec, opts); break;
        default: fail('Unknown Studio mode.');
      }
    } catch (e2) {
      fail('Studio could not draw this: ' + (e2 && e2.message ? e2.message : 'error'));
    }
    return true;
  }

  function scaledDataUrl(source, size, mime) {
    var w = source.width, h = source.height;
    var k = Math.min(1, size / Math.max(w, h));
    var c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(w * k));
    c.height = Math.max(1, Math.round(h * k));
    c.getContext('2d').drawImage(source, 0, 0, c.width, c.height);
    return c.toDataURL(mime, 0.9);
  }

  function stripPrefix(url) { var i = url.indexOf(','); return i >= 0 ? url.slice(i + 1) : ''; }

  function snapshot(id, size, mime) {
    var type = mime === 'image/jpeg' ? 'image/jpeg' : 'image/png';
    size = C.clamp(size | 0 || 1024, 64, 4096);
    function send(url) { bridge.onSnapshot(String(id), url ? stripPrefix(url) : ''); }
    try {
      if (state.kind === 'drawing' && state.spec) drawingPng(state.spec, size, type).then(send);
      else if (state.kind === '3d' && state.three) {
        state.three.renderer.render(state.three.scene, state.three.camera);
        send(scaledDataUrl(state.three.renderer.domElement, size, type));
      } else if (state.kind === 'image') {
        var canvas = stage.querySelector('canvas');
        send(canvas ? scaledDataUrl(canvas, size, type) : '');
      } else send('');
    } catch (e) {
      send('');
    }
    return true;
  }

  function exportGlb(id) {
    var t = state.three;
    var T = window.MaxThree;
    if (!t || !T) { bridge.onExport(String(id), ''); return false; }
    try {
      new T.GLTFExporter().parse(t.scene, function (result) {
        bridge.onExport(String(id), result instanceof ArrayBuffer ? base64OfBuffer(result) : '');
      }, function () { bridge.onExport(String(id), ''); }, { binary: true });
    } catch (e) {
      bridge.onExport(String(id), '');
    }
    return true;
  }

  stage.addEventListener('click', function () { if (state.finish && state.kind === 'image') state.finish(); });
  window.addEventListener('resize', function () { if (state.three && state.three.resize) state.three.resize(); });

  window.maxos = {
    render: render,
    snapshot: snapshot,
    exportGlb: exportGlb,
    skip: function () { if (state.finish) state.finish(); return true; },
    setReducedMotion: function (on) { state.reduced = !!on; return true; }
  };
})();
