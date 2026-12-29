/* LimeAI motion kit. Every picture is made from the time alone, so the same second always looks the same. */
(() => {
  'use strict';
  const W = window, D = document;
  const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v)), mix = (a, b, k) => a + (b - a) * k;
  const ease = {
    linear: k => k,
    in: k => k * k * k,
    out: k => 1 - Math.pow(1 - k, 4),
    inOut: k => k < .5 ? 8 * k * k * k * k : 1 - Math.pow(-2 * k + 2, 4) / 2,
    soft: k => 1 - Math.pow(1 - k, 2.4),
    back: k => 1 + 2.4 * Math.pow(k - 1, 3) + 1.4 * Math.pow(k - 1, 2),
    spring: k => k >= 1 ? 1 : 1 - Math.exp(-6.5 * k) * Math.cos(10.5 * k) * (1 - k * k)
  };
  const curve = e => typeof e === 'function' ? e : ease[e] || ease.out;
  const random = n => { const x = Math.sin(n * 127.1 + 311.7) * 43758.5453; return x - Math.floor(x); };

  const scenes = [], problems = [];
  let film = { width: 1920, height: 1080 }, stage, backdrop, world, grain, bar, playing = true, still = false, now = 0;
  const say = text => { text = String(text).slice(0, 300); if (!problems.includes(text) && problems.length < 20) problems.push(text); };
  W.addEventListener('error', e => { if (e.target && e.target.tagName === 'IMG') say('The picture ' + e.target.getAttribute('src') + ' did not load.'); else if (e.message) say('Error in the code: ' + e.message + (e.lineno ? ' (line ' + e.lineno + ')' : '')); }, true);
  W.addEventListener('unhandledrejection', e => say('Error in the code: ' + (e.reason && e.reason.message || e.reason)));

  // ------------------------------------------------------------------ how an element looks right now
  const NATURAL = { x: 0, y: 0, scale: 1, scaleX: 1, scaleY: 1, rotate: 0, tiltX: 0, tiltY: 0, opacity: 1, blur: 0, bright: 1, glow: 0, move: 0, hideRight: 0, hideLeft: 0, hideTop: 0, hideBottom: 0, round: 0 };
  let looks = new Map(), before = new Set();
  const base = new WeakMap();
  const lookOf = el => { let l = looks.get(el); if (!l) looks.set(el, l = {}); return l; };
  const OWN = ['transform', 'opacity', 'filter', 'clip-path'], own = new WeakMap();
  const put = (el, l) => {
    const s = el.style, v = p => l[p] === undefined ? NATURAL[p] : l[p], has = (...p) => p.some(q => l[q] !== undefined);
    if (!own.has(el)) own.set(el, OWN.map(p => s.getPropertyValue(p)));
    // One line of transforms works on older phones too.
    if (has('x', 'y', 'scale', 'scaleX', 'scaleY', 'rotate', 'tiltX', 'tiltY')) {
      if (!base.has(el)) { const t = getComputedStyle(el).transform; base.set(el, t === 'none' ? '' : ' ' + t); }
      s.transform = 'translate(' + v('x').toFixed(2) + 'px,' + v('y').toFixed(2) + 'px) rotate(' + v('rotate').toFixed(3) + 'deg) scale(' + (v('scale') * v('scaleX')).toFixed(4) + ',' + (v('scale') * v('scaleY')).toFixed(4) + ')' + base.get(el)
        + (v('tiltX') || v('tiltY') ? ' perspective(1600px) rotateX(' + v('tiltX').toFixed(3) + 'deg) rotateY(' + v('tiltY').toFixed(3) + 'deg)' : '');
    }
    if (has('opacity')) s.opacity = clamp(v('opacity')).toFixed(4);
    // What flies past is soft, like in a camera.
    const soft = v('blur') + (v('move') > 14 ? Math.min(9, (v('move') - 14) * .16) : 0);
    if (has('blur', 'bright', 'glow', 'move')) s.filter = (soft > .05 ? 'blur(' + soft.toFixed(2) + 'px) ' : '') + (v('bright') !== 1 ? 'brightness(' + v('bright').toFixed(3) + ') ' : '') + (v('glow') > .1 ? 'drop-shadow(0 0 ' + v('glow').toFixed(1) + 'px var(--accent))' : '') || 'none';
    if (has('hideRight', 'hideLeft', 'hideTop', 'hideBottom', 'round')) s.clipPath = 'inset(' + ['hideTop', 'hideRight', 'hideBottom', 'hideLeft'].map(p => v(p).toFixed(2) + '%').join(' ') + ' round ' + v('round') + 'px)';
    for (const p in l) if (!(p in NATURAL)) s.setProperty(p.startsWith('--') ? p : p.replace(/[A-Z]/g, c => '-' + c.toLowerCase()), typeof l[p] === 'number' && !/^(?:--|opacity|zIndex|flex|lineHeight|fontWeight|strokeDashoffset)/.test(p) ? l[p].toFixed(2) + 'px' : l[p]);
  };
  const flush = () => {
    for (const el of before) if (!looks.has(el)) OWN.forEach((p, i) => { const was = own.get(el)[i]; if (was) el.style.setProperty(p, was); else el.style.removeProperty(p); });
    looks.forEach((l, el) => put(el, l));
    before = new Set(looks.keys());
  };
  const colour = c => { const m = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(c); if (!m) return null; const h = m[1].length === 3 ? m[1].replace(/./g, x => x + x) : m[1]; return [0, 2, 4].map(i => parseInt(h.substr(i, 2), 16)); };
  const between = (a, b, k) => {
    if (typeof a === 'number' && typeof b === 'number') return mix(a, b, k);
    const p = colour(a), q = colour(b);
    if (p && q) return 'rgb(' + p.map((v, i) => Math.round(mix(v, q[i], k))).join(',') + ')';
    const m = /^(-?[\d.]+)([a-z%]*)$/.exec(a), n = /^(-?[\d.]+)([a-z%]*)$/.exec(b);
    return m && n ? mix(+m[1], +n[1], k).toFixed(3) + (n[2] || m[2]) : k < .5 ? a : b;
  };

  // ------------------------------------------------------------------ words
  const JOINED = /[\u0600-\u08ff\u0900-\u0dff\u0e00-\u0fff\u1780-\u17ff]/;
  const split = (el, by) => {
    if (el.limeParts && el.limeBy === by) return el.limeParts;
    // Letters of Bangla, Hindi or Arabic belong together, so these move word by word.
    if (by === 'letters' && JOINED.test(el.textContent)) by = 'words';
    const parts = [], walk = D.createTreeWalker(el, NodeFilter.SHOW_TEXT), texts = [];
    while (walk.nextNode()) if (walk.currentNode.data.trim()) texts.push(walk.currentNode);
    for (const t of texts) {
      const clipped = /text/.test(getComputedStyle(t.parentElement).webkitBackgroundClip || ''), out = D.createDocumentFragment();
      for (const word of t.data.split(/(\s+)/)) {
        if (!word) continue;
        if (!word.trim()) { out.append(' '); continue; }
        const outer = D.createElement('span'); outer.className = 'l-word' + (clipped ? ' l-clipped' : '');
        for (const piece of by === 'letters' ? Array.from(word) : [word]) { const i = D.createElement('span'); i.className = 'l-part'; i.textContent = piece; outer.append(i); parts.push(i); }
        out.append(outer);
      }
      t.replaceWith(out);
    }
    if (by === 'lines') { const rows = new Map(); parts.forEach(p => { const y = p.parentElement.offsetTop; if (!rows.has(y)) rows.set(y, rows.size); p.limeRow = rows.get(y); }); }
    el.limeParts = parts; el.limeBy = by;
    return parts;
  };

  const plain = t => String(t).replace(/[০-৯]/g, c => '০১২৩৪৫৬৭৮৯'.indexOf(c)), local = t => String(t).replace(/\d/g, n => '০১২৩৪৫৬৭৮৯'[n]);
  const numberIn = t => /^([^\d]*)(\d[\d,]*)(\.\d+)?([^\d]*)$/.exec(plain(t));

  // ------------------------------------------------------------------ what a scene can do
  class Moment {
    constructor(scene, t) { this.scene = scene; this.t = t; this.length = scene.end - scene.start; this.p = clamp(t / this.length); this.width = film.width; this.height = film.height; this.root = scene.root; }
    all(what) {
      if (what instanceof Element) return [what];
      if (Array.isArray(what) || what instanceof NodeList) return Array.from(what);
      const cache = this.scene.found; if (cache.has(what)) return cache.get(what);
      const list = Array.from(this.root.querySelectorAll(what));
      if (!list.length) say('Scene ' + this.scene.name + ': nothing fits "' + what + '".');
      cache.set(what, list); return list;
    }
    has(what) { return !!this.root.querySelector(what); }
    /** 0 before [at], 1 after [at] + [length], and the way between them in between. */
    at(at, length = .8, e = 'out') { return curve(e)(clamp((this.t - at) / Math.max(.001, length))); }
    to(what, o) {
      const from = o.from || {}, to = o.to || {}, names = new Set([...Object.keys(from), ...Object.keys(to)]), long = o.for || .8, e = curve(o.ease);
      this.all(what).forEach((el, i) => {
        const l = lookOf(el), at = (o.at || 0) + i * (o.stagger || 0), raw = (this.t - at) / long, k = e(clamp(raw));
        for (const p of names) {
          if (raw <= 0) { if (l[p] === undefined && from[p] !== undefined) l[p] = from[p]; continue; }
          const a = from[p] !== undefined ? from[p] : l[p] !== undefined ? l[p] : p in NATURAL ? NATURAL[p] : to[p];
          const b = to[p] !== undefined ? to[p] : p in NATURAL ? NATURAL[p] : a;
          l[p] = raw >= 1 ? b : between(a, b, k);
          if ((p === 'x' || p === 'y') && raw < 1 && typeof a === 'number') l.move = (l.move || 0) + Math.abs((b - a) * (k - e(clamp(raw - 1 / 60 / long))));
        }
      });
      return this;
    }
    text(what, o = {}) {
      const style = o.style || 'rise', by = o.by || (style === 'type' ? 'letters' : 'words'), long = o.for || (style === 'type' ? .01 : .9), gap = o.stagger !== undefined ? o.stagger : style === 'type' ? .045 : by === 'letters' ? .022 : by === 'lines' ? .12 : .06;
      const e = curve(o.ease || (style === 'pop' ? 'spring' : 'out'));
      let n = 0;
      for (const el of this.all(what)) {
        const parts = split(el, by), size = parseFloat(getComputedStyle(el).fontSize) || 60;
        el.classList.toggle('l-mask', style === 'mask');
        for (const part of parts) {
          const k = e(clamp((this.t - (o.at || 0) - (part.limeRow !== undefined ? part.limeRow : n) * gap) / long)), l = lookOf(part); n++;
          if (style !== 'mask') l.opacity = Math.min(1, k * 1.4);
          if (style === 'rise') l.y = (1 - k) * size * .55;
          if (style === 'mask') l.y = (1 - k) * size * 1.5;
          if (style === 'blur') { l.blur = (1 - k) * size * .22; l.y = (1 - k) * size * .2; }
          if (style === 'pop') { l.scale = mix(.3, 1, k); l.opacity = clamp(k * 3); }
          if (style === 'type') l.opacity = k > 0 ? 1 : 0;
        }
      }
      return this;
    }
    leave(what, o = {}) { return this.to(what, { at: o.at, for: o.for || .5, ease: o.ease || 'in', stagger: o.stagger, to: Object.assign({ opacity: 0, y: -40 }, o.to) }); }
    count(what, o) {
      const k = this.at(o.at || 0, o.for || 1.6, o.ease || 'out'), v = mix(o.from || 0, o.to, k), d = o.decimals || 0;
      const text = v.toLocaleString(o.bn ? 'en-IN' : 'en-US', { minimumFractionDigits: d, maximumFractionDigits: d });
      for (const el of this.all(what)) el.textContent = (o.prefix || '') + (o.bn ? local(text) : text) + (o.suffix || '');
      return this;
    }
    /** Counts up to the number that stands there, whatever is around it. */
    tally(what, o = {}) {
      for (const el of this.all(what)) {
        if (el.limeSays === undefined) el.limeSays = el.textContent;
        const m = numberIn(el.limeSays);
        if (m) this.count([el], { at: o.at, for: o.for || 1.7, bn: /[০-৯]/.test(el.limeSays), prefix: m[1], to: +(m[2].replace(/,/g, '') + (m[3] || '')), decimals: m[3] ? m[3].length - 1 : 0, suffix: m[4] });
      }
      return this;
    }
    line(what, o = {}) {
      this.all(what).forEach((el, i) => {
        const shapes = el.getTotalLength ? [el] : Array.from(el.querySelectorAll('path,line,polyline,circle,rect'));
        for (const s of shapes) { s.setAttribute('pathLength', 1); s.style.strokeDasharray = '1 1'; s.style.strokeDashoffset = 1 - this.at((o.at || 0) + i * (o.stagger || 0), o.for || 1.2, o.ease || 'inOut'); }
      });
      return this;
    }
    float(what, o = {}) {
      this.all(what).forEach((el, i) => { const l = lookOf(el), a = 2 * Math.PI * (this.t / (o.every || 5) + i * .27); l.y = (l.y || 0) + Math.sin(a) * (o.y === undefined ? 10 : o.y); l.rotate = (l.rotate || 0) + Math.cos(a) * (o.rotate || 0); });
      return this;
    }
    /** Moves the view. x and y are the point in the middle of the picture, in percent. */
    camera(keys) {
      let c = Object.assign({ x: 50, y: 50, zoom: 1, rotate: 0 }, keys[0]);
      const aim = k => { if (!k.on) return k; const at = this.place(k.on), z = k.zoom || 1, keep = 50 / z; return Object.assign({}, k, { x: clamp(at.x / film.width * 100, keep, 100 - keep), y: clamp(at.y / film.height * 100, keep, 100 - keep) }); };
      if (keys[0].on) Object.assign(c, aim(keys[0]));
      this.scene.moved = true;
      for (const k of keys.slice(1).map(aim)) { const p = this.at(k.at, k.for || 1.4, k.ease || 'inOut'); for (const q of ['x', 'y', 'zoom', 'rotate']) if (k[q] !== undefined) c[q] = mix(c[q], k[q], p); }
      this.scene.zoom = c.zoom;
      const l = lookOf(this.scene.root); l.scale = c.zoom; l.rotate = c.rotate; l.x = (50 - c.x) / 100 * film.width * c.zoom; l.y = (50 - c.y) / 100 * film.height * c.zoom;
      return this;
    }
    place(what) { let el = this.all(what)[0], x = 0, y = 0; if (!el) return { x: film.width / 2, y: film.height / 2 }; const w = el.offsetWidth, h = el.offsetHeight; for (; el && el !== this.root; el = el.offsetParent) { x += el.offsetLeft; y += el.offsetTop; } return { x: x + w / 2, y: y + h / 2 }; }
    cursor(stops) {
      let c = this.scene.cursor;
      if (!c) { c = this.scene.cursor = D.createElement('div'); c.className = 'l-cursor'; c.innerHTML = '<i></i><svg viewBox="0 0 24 24" width="54" height="54"><path d="M5 2.5v17l4.6-4.3 2.9 6.6 3-1.3-2.9-6.5 6.3-.5z" fill="#fff" stroke="#111" stroke-width="1.3" stroke-linejoin="round"/></svg>'; this.root.append(c); }
      const spots = stops.map(s => Object.assign(s.on ? this.place(s.on) : { x: s.x, y: s.y }, { at: s.at, click: s.click, for: s.for }));
      let x = spots[0].x, y = spots[0].y, press = 0, ring = 0;
      for (const [i, s] of spots.entries()) {
        if (i) { const long = s.for || .8, k = this.at(s.at - long, long, 'inOut'), px = x, py = y; x = mix(px, s.x, k); y = mix(py, s.y, k) - Math.sin(Math.PI * k) * Math.min(60, Math.hypot(s.x - px, s.y - py) * .08); }
        if (s.click) { const d = this.t - s.at; if (d >= 0 && d < .7) { ring = d / .7; press = Math.max(0, 1 - Math.abs(d - .1) / .1); } }
      }
      const l = lookOf(c); l.x = x; l.y = y; l.opacity = this.at(spots[0].at - .3, .3); l.scale = 1 - press * .18;
      const r = lookOf(c.firstChild); r.scale = mix(.2, 2.4, ring); r.opacity = ring ? (1 - ring) * .7 : 0;
      return this;
    }
    random(n) { return random(n); }
    /** A light that runs over a card, a window or a button. */
    shine(what, o = {}) {
      for (let el of this.all(what)) {
        if (el.classList.contains('l-phone')) el = el.querySelector('main');
        let i = el.limeShine; if (!i) { i = el.limeShine = D.createElement('i'); i.className = 'l-shine'; el.append(i); if (getComputedStyle(el).position === 'static') el.style.position = 'relative'; }
        const k = this.at(o.at || 0, o.for || 1.3, 'inOut'), l = lookOf(i); l.left = (-60 + 190 * k).toFixed(2) + '%'; l.opacity = k > 0 && k < 1 ? 1 : 0;
      }
      return this;
    }
    /** Brings in a whole ui.app or ui.mobile: the window, then the menu, the numbers, the chart and the rows. */
    app(what, o = {}) {
      const at = o.at || 0;
      for (const win of this.all(what)) {
        const q = x => Array.from(win.querySelectorAll(x)), go = (x, v) => { const list = q(x); if (list.length) this.to(list, v); };
        if (o.window !== false) this.to(win, { at, for: 1.3, from: { y: 220, tiltX: 24, scale: .94, opacity: 0 } });
        go('.a-nav', { at: at + .45, for: .7, stagger: .06, from: { x: -36, opacity: 0 } });
        go('.a-head', { at: at + .5, for: .7, from: { y: 24, opacity: 0 } });
        go('.l-stat,.a-big', { at: at + .6, for: .8, stagger: .1, from: { y: 44, opacity: 0 } });
        go('.a-panel', { at: at + .85, for: .9, stagger: .14, from: { y: 54, opacity: 0 } });
        go('.a-row', { at: at + 1.1, for: .7, stagger: .1, from: { x: 44, opacity: 0 } });
        q('.l-stat strong,.a-big strong').forEach((el, i) => {
          if (el.limeSays === undefined) el.limeSays = el.textContent;
          const bn = /[০-৯]/.test(el.limeSays), m = numberIn(el.limeSays);
          if (m) this.count([el], { bn, at: at + .8 + i * .1, for: 1.7, prefix: m[1], to: +(m[2].replace(/,/g, '') + (m[3] || '')), decimals: m[3] ? m[3].length - 1 : 0, suffix: m[4] });
        });
        if (q('.l-line').length) { this.line(q('.l-line'), { at: at + 1.2, for: 1.6 }); go('.l-area', { at: at + 1.9, for: 1, from: { opacity: 0 } }); go('.l-dot', { at: at + 2.6, for: .6, ease: 'spring', from: { scale: 0 } }); }
        go('.l-bar', { at: at + 1.2, for: .9, stagger: .07, from: { scaleY: 0 } });
        this.shine([win], { at: at + 1.5, for: 1.6 });
      }
      return this;
    }
  }

  // ------------------------------------------------------------------ from scene to scene
  const CHANGE = .7;
  const changes = {
    cut: () => {},
    fade: (a, b, k) => { a.opacity = 1 - k; b.opacity = k; },
    blur: (a, b, k) => { a.opacity = 1 - k; a.blur = 26 * k; a.scale = 1 + .06 * k; b.opacity = k; b.blur = 26 * (1 - k); b.scale = 1.06 - .06 * k; },
    zoom: (a, b, k) => { a.scale = 1 + .55 * k; a.opacity = clamp(1 - k * 1.7); a.blur = 16 * k; b.scale = .8 + .2 * k; b.opacity = clamp(k * 1.7 - .5); },
    push: (a, b, k) => { const m = Math.sin(Math.PI * k) * 12; a.x = -film.width * .32 * k; a.opacity = 1 - k; a.blur = m; b.x = film.width * (1 - k); b.blur = m; },
    rise: (a, b, k) => { a.y = -film.height * .22 * k; a.opacity = 1 - k; a.scale = 1 - .05 * k; b.y = film.height * .6 * (1 - k); b.opacity = clamp(k * 1.6); },
    wipe: (a, b, k) => { a.x = -90 * k; b.hideLeft = 100 * (1 - k); b.x = 120 * (1 - k); },
    iris: (a, b, k, el) => { el.style.clipPath = 'circle(' + (k * 75).toFixed(2) + '% at 50% 50%)'; a.scale = 1 + .08 * k; }
  };

  // ------------------------------------------------------------------ the picture of one moment
  const draw = t => {
    now = t; looks = new Map();
    const c = film.colours, last = scenes[scenes.length - 1];
    let shown = 0;
    scenes.forEach((s, i) => {
      const next = scenes[i + 1], until = next && next.start <= s.end + .05 ? next.start + (next.into === 'cut' ? 0 : CHANGE) : s.end;
      const on = t >= s.start && (t < until || (s === last && t >= s.start));
      s.box.style.visibility = on ? 'visible' : 'hidden';
      if (!on) return;
      shown++;
      s.box.style.clipPath = ''; s.zoom = 1; s.moved = false;
      if (s.draw) try { s.draw(new Moment(s, t - s.start)); } catch (e) { if (!s.broken) say('Scene ' + s.name + ' stops with an error ' + (t - s.start).toFixed(1) + ' s after its start: ' + e.message); s.broken = true; }
      if (!s.moved && s.drift !== 0) { const l = lookOf(s.root); l.scale = (l.scale || 1) * (1 + .045 * clamp((t - s.start) / (s.end - s.start))); }
      const prev = scenes[i - 1], k = (t - s.start) / CHANGE;
      if (k < 1 && prev && prev.end >= s.start - .05 && s.into !== 'cut') (changes[s.into] || changes.fade)(lookOf(prev.box), lookOf(s.box), ease.inOut(clamp(k)), s.box);
      else if (k < 1 && !prev && s.into !== 'cut') lookOf(s.box).opacity = ease.out(clamp(k * 1.6));
    });
    flush();
    const b = film.background, a = t * .32;
    if (backdrop && b.glow.length) backdrop.style.background = b.glow.map((g, i) => { const w = 34 + 14 * random(i + 3); return 'radial-gradient(ellipse ' + w.toFixed(0) + '% ' + (w * 1.25).toFixed(0) + '% at ' + (50 + 42 * Math.sin(a * (.7 + .2 * i) + i * 2.1)).toFixed(2) + '% ' + (50 + 46 * Math.cos(a * (.6 + .15 * i) + i * 1.7)).toFixed(2) + '%, ' + g + ', transparent 100%)'; }).join(',');
    if (world && /grid|dots/.test(b.pattern)) world.style.backgroundPosition = (t * 9).toFixed(2) + 'px ' + (t * 6).toFixed(2) + 'px';
    if (world && b.pattern === 'beams') world.style.transform = 'rotate(' + (Math.sin(t * .22) * 5).toFixed(3) + 'deg)';
    if (world && b.pattern === 'horizon') { const i = scenes.reduce((n, s, j) => t >= s.start ? j : n, 0), s = scenes[i], was = scenes[i - 1], k = was ? ease.inOut(clamp((t - s.start) / 1.1)) : 1, low = (s && s.calm ? k : 0) + (was && was.calm ? 1 - k : 0); world.style.transform = 'translateY(' + (low * 19).toFixed(2) + '%)'; }
    if (bar) bar.firstChild.style.width = (t / W.duration * 100).toFixed(2) + '%';
    return shown;
  };

  const CSS = `
    html,body{margin:0;height:100%;overflow:hidden;background:var(--bg)}
    #lime-frame{position:fixed;left:0;top:0;width:100%;height:100%;overflow:hidden;contain:strict}
    #lime-play{position:absolute;left:50%;top:50%;width:72px;height:72px;margin:-36px 0 0 -36px;border-radius:50%;background:rgba(0,0,0,.55);opacity:0;transition:opacity .2s;pointer-events:none}#lime-play.on{opacity:1}
    #lime-play::after{content:'';position:absolute;left:28px;top:22px;border:solid transparent;border-width:14px 0 14px 22px;border-left-color:#fff}
    #lime-stage{position:absolute;left:0;top:0;overflow:hidden;transform-origin:0 0;background:var(--bg);color:var(--ink);font-family:var(--font),'Noto Sans Bengali',system-ui,sans-serif;font-size:32px;line-height:1.35;-webkit-font-smoothing:antialiased;user-select:none}
    #lime-stage *{box-sizing:border-box}
    .l-back,.l-world,.l-grain,.l-shade,.l-box,.l-scene{position:absolute;inset:0}
    .l-back{opacity:.8}.l-shade{pointer-events:none}.l-grain{pointer-events:none;mix-blend-mode:overlay}
    .l-scene{transform-origin:50% 50%}
    .center{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center}
    .row{display:flex;align-items:center}.col{display:flex;flex-direction:column}
    h1,h2,h3,p{margin:0}h1{font-size:132px;line-height:1.04;letter-spacing:-.035em;font-weight:800}h2{font-size:88px;line-height:1.08;letter-spacing:-.028em;font-weight:750}h3{font-size:48px;line-height:1.2;letter-spacing:-.015em;font-weight:650}p{font-size:38px;line-height:1.45;color:var(--muted)}
    .l-joined{letter-spacing:0!important;word-spacing:.04em}h1.l-joined,h2.l-joined,h3.l-joined{line-height:1.32!important;font-weight:700!important}
    :lang(bn) h1,:lang(bn) h2,:lang(bn) h3{letter-spacing:0;line-height:1.3}
    .accent{color:var(--accent)}.muted{color:var(--muted)}
    .gradient{background:linear-gradient(100deg,var(--accent),var(--accent2));-webkit-background-clip:text;background-clip:text;color:transparent}
    .l-word{display:inline-block;white-space:pre}.l-part{display:inline-block;white-space:pre}
    .l-clipped{background:inherit;-webkit-background-clip:text;background-clip:text}.l-clipped .l-part{padding-bottom:.18em;margin-bottom:-.18em;background:inherit;-webkit-background-clip:text;background-clip:text;color:transparent}
    .l-mask .l-word{vertical-align:top;overflow:hidden;padding:.3em .08em;margin:-.3em -.08em}
    .pill{display:inline-flex;align-items:center;gap:14px;padding:14px 32px;border-radius:99px;font-size:32px;font-weight:600;background:var(--card);box-shadow:inset 0 1.5px 0 var(--edge);border:1.5px solid var(--line);color:var(--ink)}
    .card{background:var(--card);background:linear-gradient(180deg,var(--card-up),var(--card));border:1.5px solid var(--line);border-radius:28px;padding:36px;box-shadow:inset 0 1.5px 0 var(--edge),0 2px 4px rgba(0,0,0,.08),0 24px 60px -12px rgba(0,0,0,.35)}
    .glass{background:var(--card);background:color-mix(in srgb,var(--card) 62%,transparent);backdrop-filter:blur(26px);border:1.5px solid var(--line);border-radius:28px;padding:36px}
    .button{display:inline-flex;align-items:center;gap:16px;padding:26px 52px;border-radius:99px;font-size:36px;font-weight:650;color:var(--on-accent);background:var(--accent);background:linear-gradient(180deg,color-mix(in srgb,var(--accent) 86%,#fff),var(--accent));box-shadow:inset 0 2px 0 rgba(255,255,255,.35),0 18px 50px -10px var(--accent)}
    .l-browser{display:flex;flex-direction:column;border-radius:26px;overflow:hidden;background:var(--pane);border:1.5px solid var(--line);box-shadow:inset 0 1.5px 0 var(--edge),0 4px 10px rgba(0,0,0,.12),0 60px 140px -20px rgba(0,0,0,.6),0 0 220px -30px var(--halo)}
    .l-browser>header{display:flex;align-items:center;gap:12px;height:68px;padding:0 26px;border-bottom:1.5px solid var(--line);flex:none}
    .l-browser>header>i{width:17px;height:17px;border-radius:50%;background:var(--line)}.l-browser>header>i:nth-child(1){background:#ff5f57}.l-browser>header>i:nth-child(2){background:#febc2e}.l-browser>header>i:nth-child(3){background:#28c840}
    .l-browser>header>span{margin:0 auto;padding:8px 40px;border-radius:12px;background:color-mix(in srgb,var(--ink) 7%,transparent);color:var(--muted);font-size:24px}
    .l-browser>main{position:relative;flex:1;overflow:hidden}
    .l-phone{position:relative;width:460px;height:950px;border-radius:76px;padding:16px;background:linear-gradient(145deg,#3a3d46,#101116 40%,#2a2c33);box-shadow:0 60px 130px -20px rgba(0,0,0,.6),0 0 200px -20px var(--halo),inset 0 0 0 2px rgba(255,255,255,.12)}
    .l-phone>main{position:relative;height:100%;border-radius:62px;overflow:hidden;background:var(--pane)}.l-phone>b{position:absolute;z-index:2;left:50%;top:34px;width:126px;height:36px;margin-left:-63px;border-radius:20px;background:#000}
    .l-stat{display:flex;flex-direction:column;gap:10px}.l-stat small{font-size:28px;color:var(--muted);font-weight:500}.l-stat strong{font-size:60px;line-height:1.1;letter-spacing:-.03em;font-weight:750;font-variant-numeric:tabular-nums}.l-stat em{font-style:normal;font-size:27px;font-weight:600;color:var(--good)}
    .l-toast{display:inline-flex;align-items:center;gap:24px;padding:24px 40px 24px 26px;border-radius:26px;background:linear-gradient(180deg,var(--card-up),var(--card));border:1.5px solid var(--line);box-shadow:inset 0 1.5px 0 var(--edge),0 30px 70px -14px rgba(0,0,0,.55),0 0 90px -20px var(--halo);text-align:left}
    .l-toast>i{display:grid;place-items:center;width:64px;height:64px;border-radius:18px;color:var(--on-accent);background:var(--accent)}.l-toast b{display:block;font-size:34px;font-weight:650}.l-toast span{font-size:28px;color:var(--muted)}
    .l-face{display:inline-grid;place-items:center;border-radius:50%;font-weight:700;color:#fff}
    .l-cursor{position:absolute;left:0;top:0;width:0;height:0;z-index:50}.l-cursor>svg{position:absolute;left:-11px;top:-5px;filter:drop-shadow(0 8px 12px rgba(0,0,0,.35))}.l-cursor>i{position:absolute;left:-40px;top:-40px;width:80px;height:80px;border-radius:50%;border:4px solid var(--accent)}
    .split{position:absolute;inset:0;display:grid;grid-template-columns:1fr 1.15fr;align-items:center;gap:90px;padding:100px 120px;text-align:left}
    .l-shine{position:absolute;top:-20%;bottom:-20%;left:-60%;width:32%;transform:rotate(14deg);background:linear-gradient(90deg,transparent,rgba(255,255,255,.16),transparent);pointer-events:none;opacity:0}
    .button{position:relative;overflow:hidden}
    .a-app{display:flex;height:100%;text-align:left}
    .a-side{flex:none;width:300px;padding:34px 22px;border-right:1.5px solid var(--line);display:flex;flex-direction:column;gap:8px}
    .a-name{display:flex;align-items:center;gap:16px;font-size:34px;font-weight:750;padding:0 14px 28px}.a-name>i,.a-logo>i{display:grid;place-items:center;width:52px;height:52px;border-radius:15px;color:var(--on-accent);background:linear-gradient(135deg,var(--accent),var(--accent2));box-shadow:0 10px 30px -8px var(--accent)}
    .a-nav{display:flex;align-items:center;gap:16px;height:64px;padding:0 16px;border-radius:16px;font-size:27px;font-weight:550;color:var(--muted);white-space:nowrap}.a-nav.on{color:var(--ink);background:var(--card-up);box-shadow:inset 0 0 0 1.5px var(--line),inset 0 1.5px 0 var(--edge)}.a-nav.on svg{color:var(--accent)}
    .a-main{flex:1;min-width:0;padding:32px 36px;display:flex;flex-direction:column;gap:26px}
    .a-head{display:flex;align-items:center;gap:20px;font-size:42px;font-weight:750;letter-spacing:-.015em;white-space:nowrap}.a-head>span:not(.l-face){margin-left:auto}.a-head .button{padding:16px 30px;font-size:27px}
    .a-stats{display:grid;grid-auto-flow:column;grid-auto-columns:1fr;gap:24px}.a-stats .card{padding:26px 28px;border-radius:24px}
    .a-low{flex:1;min-height:0;display:flex;gap:24px}.a-panel{display:flex;flex-direction:column;gap:18px;min-width:0;padding:26px 28px;border-radius:24px;overflow:hidden}.a-panel>b{display:flex;justify-content:space-between;font-size:29px;font-weight:650;white-space:nowrap}.a-panel>b>em{font-style:normal;color:var(--good)}
    .a-row{display:flex;align-items:center;gap:18px;line-height:1.28;font-size:27px;font-weight:600;white-space:nowrap}.a-row small{display:block;font-size:24px;font-weight:450;color:var(--muted)}.a-row>strong{margin-left:auto;font-weight:650;font-variant-numeric:tabular-nums}.a-row>div{overflow:hidden}
    .a-mobile{height:100%;padding:92px 28px 28px;display:flex;flex-direction:column;gap:22px;text-align:left}.a-mobile .a-head{font-size:34px}.a-mobile .a-panel{padding:22px;gap:12px}.a-mobile .a-panel>b{font-size:26px}.a-mobile .a-row{font-size:26px;gap:14px}
    .a-big small{display:block;font-size:26px;color:var(--muted)}.a-big strong{display:block;font-size:70px;line-height:1.15;font-weight:800;letter-spacing:-.03em;font-variant-numeric:tabular-nums}.a-big em{font-style:normal;font-size:26px;font-weight:650;color:var(--good)}
    .a-logo{display:inline-flex;align-items:center;gap:.32em;font-weight:800;letter-spacing:-.03em}.a-logo>i{width:1.15em;height:1.15em;border-radius:.32em}
    .l-ring{position:relative;display:inline-grid;place-items:center;text-align:center}.l-ring>svg{position:absolute;inset:0;transform:rotate(-90deg)}.l-ring strong{display:block;font-weight:800;letter-spacing:-.03em}.l-ring small{font-size:36px;color:var(--muted)}
    [data-fit]{text-wrap:balance}
    .d-in{position:absolute;inset:0;padding:100px 120px;display:flex;flex-direction:column}
    .d-in>*{flex:none}
    .d-mid{align-items:center;justify-content:center;text-align:center}.d-low{padding-top:50px;padding-bottom:270px}
    .d-kick{display:inline-flex;align-items:center;gap:14px;font-size:34px;font-weight:650;color:var(--accent)}.d-kick::before{content:'';width:44px;height:5px;border-radius:9px;background:linear-gradient(90deg,var(--accent),var(--accent2))}.d-mid .d-kick::after{content:'';width:44px;height:5px;border-radius:9px;background:linear-gradient(270deg,var(--accent),var(--accent2))}
    .d-in h1,.d-in h2{max-width:100%}.d-in p{font-size:46px;line-height:1.4}
    .d-word{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;text-align:center;padding:0 100px}
    .d-note{position:absolute;width:470px;display:flex;align-items:center;gap:22px;padding:26px 30px;border-radius:28px;text-align:left}.d-note b{display:block;font-size:34px;line-height:1.3;font-weight:650}.d-note div>span{display:block;font-size:28px;color:var(--muted)}
    .d-done{background:linear-gradient(var(--card-up),var(--card-up)),var(--bg);border:2px solid var(--accent);box-shadow:0 40px 90px -10px rgba(0,0,0,.6),0 0 90px -20px var(--accent)}
    .d-tile{flex:none;display:grid;place-items:center;width:96px;height:96px;border-radius:28px;color:var(--on-accent);background:linear-gradient(135deg,var(--accent),var(--accent2));box-shadow:0 16px 40px -12px var(--accent),inset 0 2px 0 rgba(255,255,255,.35)}.d-note .d-tile{width:72px;height:72px;border-radius:21px}.d-dim .d-tile,.d-tile.d-dim{color:var(--muted);background:var(--card-up);box-shadow:inset 0 0 0 1.5px var(--line)}
    .d-grid{display:grid;gap:34px;width:100%}.d-box{position:relative;overflow:hidden;padding:48px;border-radius:38px;text-align:left;display:flex;flex-direction:column;gap:20px}.d-box h3{font-size:58px;margin-top:auto}.d-box p{font-size:40px;line-height:1.42}.d-box::after{content:'';position:absolute;right:-120px;top:-120px;width:360px;height:360px;border-radius:50%;background:radial-gradient(circle,var(--halo),transparent 68%);opacity:.55}
    .d-huge{font-weight:800;letter-spacing:-.05em;line-height:1!important;font-variant-numeric:tabular-nums;white-space:nowrap}.d-huge.l-joined{line-height:1.25!important}
    .d-under{position:absolute;left:0;right:0;bottom:0;opacity:.75}.d-under svg{display:block;width:100%;height:auto}
    .d-step{display:flex;flex-direction:column;align-items:center;gap:26px;text-align:center;flex:1}.d-step i{position:relative;display:grid;place-items:center;width:168px;height:168px;border-radius:50%;font-style:normal;font-size:78px;font-weight:800;color:var(--on-accent);background:linear-gradient(135deg,var(--accent),var(--accent2));box-shadow:0 0 0 14px var(--bg),0 0 90px -10px var(--accent)}.d-step h3{font-size:62px}.d-step p{font-size:42px;max-width:480px}
    .d-side{position:relative;overflow:hidden;flex:1;padding:52px;border-radius:40px;text-align:left;display:flex;flex-direction:column;gap:34px}.d-side>b{font-size:56px;font-weight:700}.d-side div{display:flex;align-items:center;gap:26px;font-size:46px;font-weight:550}.d-side.d-dim{opacity:.72;color:var(--muted)}.d-side.d-win{border-color:var(--accent);box-shadow:inset 0 1.5px 0 var(--edge),0 0 160px -30px var(--halo),0 50px 120px -30px rgba(0,0,0,.5)}.d-side .d-tile{width:58px;height:58px;border-radius:18px}
    .d-orb{position:absolute;left:50%;top:50%;border-radius:50%;border:2px solid var(--line)}.d-sat{position:absolute;left:50%;top:50%;width:124px;height:124px;margin:-62px 0 0 -62px;border-radius:34px;display:grid;place-items:center;color:var(--ink);background:linear-gradient(180deg,var(--card-up),var(--card));border:1.5px solid var(--line);box-shadow:inset 0 1.5px 0 var(--edge),0 24px 60px -14px rgba(0,0,0,.45)}
    #lime-bar{position:fixed;left:0;right:0;bottom:0;height:4px;background:rgba(128,128,128,.3);opacity:0;transition:opacity .2s}#lime-bar i{display:block;height:100%;background:var(--accent)}#lime-bar.on{opacity:1}`;

  const icons = {
    check: 'M4 12.5l5 5L20 6.5', bolt: 'M13 2L4 14h7l-1 8 9-12h-7z', chart: 'M4 20V10M10 20V4M16 20v-7M21 20H2', trend: 'M3 17l6-6 4 4 8-9M15 6h6v6', user: 'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21c0-4 3.6-6.5 8-6.5s8 2.500 8 6.500', users: 'M9 11a3.500 3.500 0 100-7 3.500 3.500 0 000 7zM2.500 20c0-3.500 2.900-5.500 6.500-5.500s6.500 2 6.500 5.500M16 4.300a3.500 3.500 0 010 6.500M18 14.800c2.200.700 3.500 2.500 3.500 5.200', bell: 'M6 9a6 6 0 1112 0c0 6 2.500 7 2.500 7h-17S6 15 6 9zM10 20a2.200 2.200 0 004 0', mail: 'M3 6h18v12H3zM3 7l9 7 9-7', lock: 'M5 11h14v10H5zM8 11V7a4 4 0 018 0v4', search: 'M11 18a7 7 0 100-14 7 7 0 000 14zM16 16l5 5', play: 'M7 4l13 8-13 8z', arrow: 'M4 12h16M13 5l7 7-7 7', star: 'M12 3l2.700 5.800 6.300.800-4.600 4.300 1.200 6.200L12 17l-5.600 3.100 1.200-6.200L3 9.600l6.300-.800z', heart: 'M12 20S3 14.500 3 8.700A4.700 4.700 0 0112 6.500a4.700 4.700 0 019 2.200C21 14.500 12 20 12 20z', clock: 'M12 21a9 9 0 100-18 9 9 0 000 18zM12 7v5l3.500 2', card: 'M2.500 5.500h19v13h-19zM2.500 10h19M6 15h4', cart: 'M2 3h3l2.500 12h11L21 7H6M9 20.500a1 1 0 100-2 1 1 0 000 2zM17 20.500a1 1 0 100-2 1 1 0 000 2z', cloud: 'M7 19a5 5 0 01-.500-9.950A6 6 0 0118 9.500 4.800 4.800 0 0117.500 19z', code: 'M8 7l-5 5 5 5M16 7l5 5-5 5M14 4l-4 16', globe: 'M12 21a9 9 0 100-18 9 9 0 000 18zM3 12h18M12 3c5 5 5 13 0 18M12 3c-5 5-5 13 0 18', shield: 'M12 3l8 3v6c0 5-3.500 8-8 9.500C7.500 20 4 17 4 12V6zM8.500 12l2.500 2.500 4.500-5', spark: 'M12 3l1.800 6.200L20 11l-6.200 1.800L12 19l-1.800-6.200L4 11l6.200-1.800zM19 16v5M16.500 18.500h5', gear: 'M12 15.500a3.500 3.500 0 100-7 3.500 3.500 0 000 7zM12 2v3M12 19v3M2 12h3M19 12h3M5 5l2 2M17 17l2 2M19 5l-2 2M7 17l-2 2', layers: 'M12 3l9 5-9 5-9-5zM3 13l9 5 9-5', calendar: 'M4 5h16v16H4zM4 10h16M8 3v4M16 3v4', chat: 'M4 4h16v12H10l-5 4.500V16H4z', plus: 'M12 5v14M5 12h14', close: 'M6 6l12 12M18 6L6 18', phone: 'M7 2.500h10v19H7zM11 18.500h2', image: 'M3 4h18v16H3zM3 16l5-5 5 5 3-3 5 5M15.500 9a1 1 0 100-2 1 1 0 000 2z', link: 'M10 14a4.500 4.500 0 006.500 0l3-3a4.500 4.500 0 00-6.500-6.500l-1 1M14 10a4.500 4.500 0 00-6.500 0l-3 3a4.500 4.500 0 006.500 6.500l1-1'
  };
  const attrs = o => (o.id ? ' id="' + o.id + '"' : '') + (o.style ? ' style="' + o.style + '"' : '');
  const curveThrough = p => p.reduce((d, [x, y], i) => { if (!i) return 'M' + x + ' ' + y; const [a, b] = p[i - 1], m = (a + x) / 2; return d + ' C' + m + ' ' + b + ' ' + m + ' ' + y + ' ' + x + ' ' + y; }, '');
  const row = o => '<div class="a-row"' + attrs(o) + '>' + (o.icon ? '<span class="l-face" style="flex:none;width:60px;height:60px;border-radius:18px;background:var(--card-up);box-shadow:inset 0 0 0 1.5px var(--line);color:var(--accent)">' + ui.icon(o.icon, 30) + '</span>' : ui.face({ name: o.name, size: 60, style: 'flex:none' })) + '<div>' + (o.name || '') + (o.text ? '<small>' + o.text + '</small>' : '') + '</div>' + (o.value ? '<strong>' + o.value + '</strong>' : '') + '</div>';
  const panel = (title, more, body, style) => '<div class="card a-panel" style="' + (style || '') + '"><b><span>' + (title || '') + '</span>' + (more ? '<em>' + more + '</em>' : '') + '</b>' + body + '</div>';
  const plot = (c, w, h) => c.bars ? ui.bars({ values: c.bars, height: h, gap: Math.round(w / c.bars.length * .3), bar: Math.floor(w / c.bars.length * .68) }) : ui.chart({ values: c.values, width: w, height: h });
  const ui = {
    /** A whole app window that looks like a real product. */
    app: (o = {}) => {
      const w = o.width || 1560, h = o.height || 880, nav = o.nav || ['Overview', 'Customers', 'Payments', 'Reports'], signs = ['layers', 'users', 'card', 'chart', 'chat', 'calendar', 'gear'], stats = (o.stats || []).slice(0, 4), rows = o.rows || [], c = o.chart, side = o.nav === false ? 0 : 300;
      const stack = h > w && c && rows.length, inner = w - side - 75, low = h - 68 - 64 - 60 - 26 - (stats.length ? 210 + 26 : 0), cw = rows.length && !stack ? Math.round(inner * .6) : inner, ch = stack ? Math.round(low * .48) : low, rh = stack ? low - ch - 24 : low;
      return ui.browser({ id: o.id, class: o.class, style: o.style, url: o.url, width: w, height: h, body: '<div class="a-app">' + (side ? '<div class="a-side"><div class="a-name"><i>' + ui.icon(o.icon || 'bolt', 30, { stroke: 2.4 }) + '</i>' + (o.name || 'App') + '</div>' + nav.map((n, i) => { const t = typeof n === 'string' ? { text: n } : n; return '<div class="a-nav' + (i === (o.active || 0) ? ' on' : '') + '">' + ui.icon(t.icon || signs[i % signs.length], 32) + t.text + '</div>'; }).join('') + '</div>' : '') +
        '<div class="a-main"><div class="a-head">' + (o.title || nav[o.active || 0] || '') + '<span></span>' + (o.action ? '<div class="button" id="' + (o.id || 'app') + '-action">' + o.action + '</div>' : '') + ui.face({ name: o.person || 'Sam Lee', size: 60 }) + '</div>' +
        (stats.length ? '<div class="a-stats">' + stats.map(x => ui.stat(x)).join('') + '</div>' : '') + (o.body || '') +
        (c || rows.length ? '<div class="a-low"' + (stack ? ' style="flex-direction:column"' : '') + '>' + (c ? panel(c.title, c.change, plot(c, cw - 60, Math.max(120, ch - 118)), stack ? 'height:' + ch + 'px;flex:none' : rows.length ? 'width:' + cw + 'px;flex:none' : 'flex:1') : '') + (rows.length ? panel(o.list || '', '', rows.slice(0, Math.max(1, Math.floor((rh - 74) / 86))).map(row).join(''), 'flex:1') : '') + '</div>' : '') + '</div></div>' });
    },
    /** The same product on a phone. */
    mobile: (o = {}) => ui.phone({ id: o.id, class: o.class, style: o.style, body: '<div class="a-mobile"><div class="a-head">' + (o.title || '') + '<span></span>' + ui.face({ name: o.person || 'Sam Lee', size: 54 }) + '</div>' + (o.value ? '<div class="a-big"><small>' + (o.label || '') + '</small><strong>' + o.value + '</strong>' + (o.change ? '<em>' + o.change + '</em>' : '') + '</div>' : '') +
      (o.chart ? panel(o.chart.title, o.chart.change, plot(o.chart, 324, 170)) : '') + (o.rows || []).slice(0, 4).map(row).join('') + (o.body || '') + '</div>' }),
    logo: (o = {}) => '<div class="a-logo ' + (o.class || '') + '"' + attrs(Object.assign({}, o, { style: 'font-size:' + (o.size || 96) + 'px;' + (o.style || '') })) + '><i>' + ui.icon(o.icon || 'bolt', Math.round((o.size || 96) * .68), { stroke: 2.3 }) + '</i>' + (o.name || '') + '</div>',
    ring: (o = {}) => { const z = o.size || 320, b = o.width || Math.round(z * .1), q = z / 2 - b / 2, v = clamp((o.value || 0) / 100), c = 'cx="' + z / 2 + '" cy="' + z / 2 + '" r="' + q + '" fill="none" stroke-width="' + b + '"'; return '<div class="l-ring ' + (o.class || '') + '"' + attrs(Object.assign({}, o, { style: 'width:' + z + 'px;height:' + z + 'px;' + (o.style || '') })) + '><svg width="' + z + '" height="' + z + '"><circle ' + c + ' stroke="var(--line)"/><path class="l-line" d="M' + (z / 2 + q) + ' ' + z / 2 + ' A' + q + ' ' + q + ' 0 ' + (v > .5 ? 1 : 0) + ' 1 ' + (z / 2 + q * Math.cos(2 * Math.PI * Math.min(v, .9999))).toFixed(2) + ' ' + (z / 2 + q * Math.sin(2 * Math.PI * Math.min(v, .9999))).toFixed(2) + '" fill="none" stroke="var(--accent)" stroke-width="' + b + '" stroke-linecap="round"/></svg><div><strong style="font-size:' + Math.round(z * .24) + 'px">' + (o.text || Math.round(v * 100) + '%') + '</strong>' + (o.label ? '<small>' + o.label + '</small>' : '') + '</div></div>'; },
    icon: (name, size = 40, o = {}) => { if (!icons[name]) say('There is no icon "' + name + '".'); return '<svg class="l-icon"' + attrs(o) + ' width="' + size + '" height="' + size + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="' + (o.stroke || 1.9) + '" stroke-linecap="round" stroke-linejoin="round"><path d="' + (icons[name] || icons.spark) + '"/></svg>'; },
    browser: (o = {}) => '<div class="l-browser ' + (o.class || '') + '"' + attrs(Object.assign({}, o, { style: 'width:' + (o.width || 1240) + 'px;height:' + (o.height || 760) + 'px;' + (o.style || '') })) + '><header><i></i><i></i><i></i><span>' + (o.url || 'app.example.com') + '</span></header><main>' + (o.body || '') + '</main></div>',
    phone: (o = {}) => '<div class="l-phone ' + (o.class || '') + '"' + attrs(o) + '><b></b><main>' + (o.body || '') + '</main></div>',
    stat: (o = {}) => '<div class="card l-stat ' + (o.class || '') + '"' + attrs(o) + '><small>' + (o.label || '') + '</small><strong>' + (o.value || '') + '</strong>' + (o.change ? '<em>' + o.change + '</em>' : '') + '</div>',
    toast: (o = {}) => '<div class="l-toast ' + (o.class || '') + '"' + attrs(o) + '><i>' + ui.icon(o.icon || 'check', 36, { stroke: 2.4 }) + '</i><div><b>' + (o.title || '') + '</b><span>' + (o.text || '') + '</span></div></div>',
    face: (o = {}) => '<span class="l-face ' + (o.class || '') + '"' + attrs(Object.assign({}, o, { style: 'width:' + (o.size || 72) + 'px;height:' + (o.size || 72) + 'px;font-size:' + (o.size || 72) * .4 + 'px;background:' + (o.colour || 'linear-gradient(135deg,var(--accent),var(--accent2))') + ';' + (o.style || '') })) + '>' + (o.name || 'A').split(' ').map(w => w[0]).join('').slice(0, 2) + '</span>',
    chart: (o = {}) => { const v = o.values || [3, 5, 4, 7, 6, 9, 12], w = o.width || 800, h = o.height || 300, hi = Math.max(...v), lo = Math.min(0, ...v), p = v.map((n, i) => [+(i / (v.length - 1) * (w - 16) + 8).toFixed(1), +(h - 10 - (n - lo) / (hi - lo || 1) * (h - 28)).toFixed(1)]), d = curveThrough(p), g = 'l-fill-' + Math.round(random(w + h + hi + v.length) * 1e6), c = o.colour || 'var(--accent)';
      return '<svg class="l-chart ' + (o.class || '') + '"' + attrs(o) + ' width="' + w + '" height="' + h + '" viewBox="0 0 ' + w + ' ' + h + '" fill="none"><defs><linearGradient id="' + g + '" x1="0" y1="0" x2="0" y2="1"><stop stop-color="' + c + '" stop-opacity=".38"/><stop offset="1" stop-color="' + c + '" stop-opacity="0"/></linearGradient></defs>' + [.25, .5, .75].map(y => '<line class="l-guide" x1="0" x2="' + w + '" y1="' + h * y + '" y2="' + h * y + '" stroke="var(--line)" stroke-width="1.500"/>').join('') + '<path class="l-area" d="' + d + ' L' + p[p.length - 1][0] + ' ' + h + ' L' + p[0][0] + ' ' + h + 'Z" fill="url(#' + g + ')"/><path class="l-line" d="' + d + '" stroke="' + c + '" stroke-width="6" stroke-linecap="round"/><circle class="l-dot" cx="' + p[p.length - 1][0] + '" cy="' + p[p.length - 1][1] + '" r="9" fill="' + c + '" stroke="var(--card)" stroke-width="4" style="transform-box:fill-box;transform-origin:center"/></svg>'; },
    bars: (o = {}) => { const v = o.values || [4, 7, 5, 9, 6, 11], hi = Math.max(...v), h = o.height || 280; return '<div class="l-bars row ' + (o.class || '') + '"' + attrs(Object.assign({}, o, { style: 'align-items:flex-end;gap:' + (o.gap || 18) + 'px;height:' + h + 'px;' + (o.style || '') })) + '>' + v.map((n, i) => '<i class="l-bar" style="display:block;transform-origin:50% 100%;width:' + (o.bar || 46) + 'px;height:' + (n / hi * 100).toFixed(1) + '%;border-radius:12px 12px 5px 5px;background:' + (i === (o.lit === undefined ? v.length - 1 : o.lit) ? 'linear-gradient(180deg,var(--accent),var(--accent2))' : 'color-mix(in srgb,var(--ink) 14%,transparent)') + '"></i>').join('') + '</div>'; }
  };

  // ------------------------------------------------------------------ scenes that are designed already
  // An AI gives the words, the names and the numbers. Places, sizes and movement are decided here.
  const safe = t => String(t === undefined ? '' : t).replace(/&/g, '&amp;').replace(/</g, '&lt;');
  /** *These words* get the colours. */
  const rich = t => safe(t).replace(/\*([^*]+)\*/g, '<span class="gradient">$1</span>');
  const tallFilm = () => film.height > film.width;
  const big = (tag, t, size, lines, width, css) => '<' + tag + ' class="d-t" data-fit="' + lines + ' ' + size + '" style="font-size:' + size + 'px;' + (width ? 'width:' + width + 'px;' : '') + (css || '') + '">' + rich(t) + '</' + tag + '>';
  const kick = t => t ? '<div class="d-kick">' + safe(t) + '</div>' : '';
  const under = (t, css) => t ? '<p class="d-p" style="' + (css || '') + '">' + rich(t) + '</p>' : '';
  const tile = (icon, size = 40) => '<span class="d-tile">' + ui.icon(icon || 'spark', size, { stroke: 2.1 }) + '</span>';
  const note = (n, css) => '<div class="card d-note" style="' + css + '">' + tile(n.icon || 'bell', 36) + '<div><b>' + safe(n.title) + '</b>' + (n.text ? '<span>' + safe(n.text) + '</span>' : '') + '</div></div>';
  const list = (v, name, scene, most) => { const a = Array.isArray(v) ? v : []; if (!a.length) say('Scene ' + scene + ': it needs ' + name + '.'); if (a.length > most) say('Scene ' + scene + ': only ' + most + ' ' + name + ' have room.'); return a.slice(0, most); };
  /** One after the other gets a little larger, so that a full scene keeps moving. */
  const pulse = (m, what, from) => { const all = m.all(what), each = Math.max(.35, (m.length - from) / all.length); all.forEach((el, i) => { const at = from + i * each; m.to(el, { at, for: .35, ease: 'inOut', from: { scale: 1 }, to: { scale: 1.035 } }); m.to(el, { at: at + Math.max(.35, each - .25), for: .35, ease: 'inOut', from: { scale: 1 }, to: { scale: .966 } }); }); };
  const words = (m, at = .15) => { at = Math.max(0, at - .1); if (m.has('.d-kick')) m.to('.d-kick', { at, for: .7, from: { y: 30, opacity: 0 } }); if (m.has('.d-t')) m.text('.d-t', { at: at + .12, style: 'mask', for: 1, stagger: .07 }); if (m.has('.d-p')) m.to('.d-p', { at: at + .65, for: .9, from: { y: 36, opacity: 0, blur: 10 } }); };
  const idOf = o => String(o.name === undefined ? o.start : o.name).replace(/[^\w-]/g, c => c.charCodeAt(0).toString(36));
  const horizon = () => film.background && film.background.pattern === 'horizon' ? ' d-low' : '';
  const designs = {
    /** kicker, title, text */
    title: o => ({ html: () => o.at === 'left' && !tallFilm() ? '<div class="d-in' + horizon() + '" style="justify-content:center;gap:40px">' + kick(o.kicker) + big('h1', o.title, 210, 3, 1500) + under(o.text, 'max-width:1000px') + '</div>' : '<div class="d-in d-mid' + horizon() + '" style="gap:40px">' + kick(o.kicker) + big('h1', o.title, tallFilm() ? 170 : 190, tallFilm() ? 4 : 2, film.width - (tallFilm() ? 140 : 300)) + under(o.text, 'max-width:1300px') + '</div>',
      draw: m => { words(m, .1); m.camera([{ zoom: 1.14 }, { at: 0, for: 1.5, zoom: 1, ease: 'out' }, { at: 1.5, for: m.length - 1.5, zoom: 1.05, ease: 'linear' }]); } }),
    /** words: one after the other, each over the whole picture */
    words: o => { const w = list(o.words, 'words', o.name, 6); return { html: () => w.map((x, i) => '<div data-out class="d-word' + horizon() + '">' + big('h1', i === w.length - 1 && !/\*/.test(x) ? '*' + x + '*' : x, tallFilm() ? 230 : 330, 2, film.width - 200) + '</div>').join(''),
      draw: m => { const each = (m.length - .5) / w.length; m.all('.d-word').forEach((el, i) => { const at = i * each; m.to(el, { at, for: .4, ease: 'out', from: { scale: tallFilm() ? 1.12 : 1.35, blur: 18 } }); m.to(el, { at, for: .07, ease: 'linear', from: { opacity: 0 } }); if (i < w.length - 1) m.to(el, { at: at + each - .05, for: .22, ease: 'linear', to: { scale: .86, opacity: 0, blur: 12 } }); }); } }; },
    /** title, items: icon, title, text. What annoys people today */
    problem: o => { const n = list(o.items, 'items', o.name, 6), at = tallFilm() ? [[60, 190, -4], [540, 380, 5], [60, 1340, 4], [530, 1540, -4], [90, 560, 3], [120, 1720, -3]] : [[110, 110, -5], [1330, 130, 4], [100, 790, 4], [1350, 800, -5], [700, 60, 2], [740, 890, -2]];
      return { html: () => '<div class="d-dim">' + n.map((x, i) => note(x, 'left:' + at[i][0] + 'px;top:' + at[i][1] + 'px')).join('') + '</div><div class="d-in d-mid" style="gap:34px">' + big('h1', o.title, tallFilm() ? 140 : 160, tallFilm() ? 4 : 2, tallFilm() ? 900 : 1240) + under(o.text) + '</div>',
        draw: m => { m.all('.d-note').forEach((el, i) => { m.to(el, { at: .1 + i * .16, for: .9, ease: 'spring', from: { scale: .3, opacity: 0, rotate: at[i][2] * 4 }, to: { rotate: at[i][2] } }); m.float(el, { y: 14, every: 3.4 + i * .4, rotate: 1.2 }); }); words(m, .5); } }; },
    /** title, app: what ui.app takes, focus: action, number, chart or rows */
    app: o => { const id = 'app-' + idOf(o), focus = { action: '#' + id + '-action', number: '.l-stat', chart: '.a-panel', rows: '.a-panel:last-child' }[o.focus];
      return { html: () => { const t = tallFilm(); return '<div class="d-in d-mid" style="justify-content:flex-start;padding:' + (t ? '150px' : o.title ? '52px' : '100px') + ' 0 0;gap:' + (o.title ? t ? 70 : 32 : 0) + 'px">' + (o.title ? big('h2', o.title, t ? 116 : 100, t ? 2 : 1, t ? 940 : 1600) : '') + ui.app(Object.assign({ url: 'app.' + (o.app && o.app.name || 'example').toLowerCase().replace(/[^a-z0-9]/g, '') + '.com' }, o.app, { id }, t ? { width: 980, height: 1330, nav: false } : { width: 1560, height: o.title ? 790 : 860 })) + '</div>' + (o.done && o.focus === 'action' ? note(Object.assign({ icon: 'check' }, o.done), 'left:0;top:0;z-index:4').replace('d-note', 'd-note d-done') : ''); },
        draw: m => { words(m, .1); m.app('#' + id, { at: o.title ? .35 : 0 }); const at = Math.max(2.2, m.length * .52);
          if (focus && m.length > 3.4) { const a = m.place(focus); if (o.focus === 'action') m.cursor([{ at: at - 1, x: film.width * .8, y: film.height * .92 }, { at: at + .5, on: focus, click: true }]); if (o.focus === 'action' && o.done) { const x = Math.min(a.x - 330, film.width - 500), y = a.y + 62; m.to('.d-done', { at: 0, for: .01, from: { x, y }, to: { x, y } }); m.to('.d-done', { at: at + .75, for: .8, ease: 'spring', from: { scale: .4, opacity: 0 } }); } m.camera([{ zoom: 1 }, { at: 0, for: at, zoom: 1.03, ease: 'linear' }, { at: at - .4, for: 1.3, on: focus, zoom: tallFilm() ? 1.45 : o.focus === 'action' ? 1.9 : 1.75 }]); } } }; },
    /** title, text, phone: what ui.mobile takes, notes: two of icon, title, text */
    phone: o => { const n = (o.notes || []).slice(0, 2); return { html: () => { const t = tallFilm(), mid = o.at === 'center' || t, phone = ui.mobile(Object.assign({}, o.phone, t && n.length ? { rows: ((o.phone || {}).rows || []).slice(0, 2) } : {}, { id: 'phone-' + idOf(o), style: '' }));
        return t ? '<div class="d-in d-mid" style="justify-content:flex-start;padding:140px 60px 0;gap:60px">' + big('h2', o.title, 130, 3, 940) + '<div class="d-ph" style="transform:scale(1.32);transform-origin:50% 0">' + phone + '</div></div>' + n.map((x, i) => note(x, 'left:' + (i ? 40 : 570) + 'px;top:' + (i ? 1730 : 1640) + 'px')).join('')
          : mid ? '<div class="d-in d-mid" style="padding:0"><div class="d-ph" style="margin-top:250px;transform:scale(1.18)">' + phone + '</div></div><div style="position:absolute;left:110px;top:0;bottom:0;width:560px;display:flex;flex-direction:column;justify-content:center;gap:30px;text-align:left">' + big('h2', o.title, 120, 3, 560) + '</div>' + n.map((x, i) => note(x, 'left:1330px;top:' + (330 + i * 230) + 'px')).join('')
          : '<div class="split" style="grid-template-columns:800px 1fr;gap:40px;padding:65px 0 65px 120px"><div style="display:flex;flex-direction:column;gap:36px">' + kick(o.kicker) + big('h2', o.title, 150, 3, 780) + under(o.text, 'max-width:760px') + '</div><div style="position:relative;height:950px"><div class="d-ph" style="position:absolute;left:40px;top:0">' + phone + '</div>' + n.map((x, i) => note(x, 'width:400px;left:' + (i ? 440 : 400) + 'px;top:' + (i ? 770 : 176) + 'px')).join('') + '</div></div>'; },
        draw: m => { words(m, .2); const id = '#phone-' + idOf(o); m.app(id, { at: .05 }); m.to(id, { at: 0, for: m.length, ease: 'linear', from: { tiltY: -20 }, to: { tiltY: 4 } }); m.float(id, { y: 10, every: 4 }); if (n.length) { m.all('.d-note').forEach((el, i) => m.to(el, { at: 1.5 + i * .45, for: 1, ease: 'spring', from: { y: 110, scale: .6, opacity: 0 } })); m.float('.d-note', { y: 11 }); } } }; },
    /** value, label, text, values: a line behind it */
    number: o => ({ html: () => '<div class="d-under">' + ui.chart({ values: o.values || [2, 3, 2.6, 4, 3.8, 5.6, 5.2, 7.4, 8.4, 11], width: film.width + 40, height: Math.round(film.height * .52) }) + '</div><div class="d-in d-mid" style="padding-bottom:' + film.height * .24 + 'px;gap:20px">' + kick(o.label) + '<div class="d-huge" style="font-size:' + (tallFilm() ? 270 : 400) + 'px" data-fit="1 ' + (tallFilm() ? 270 : 400) + '"><span class="gradient d-n">' + safe(o.value) + '</span></div>' + under(o.text) + '</div>',
      draw: m => { m.to('.d-huge', { at: 0, for: 1, from: { scale: .7, opacity: 0, blur: 20 } }); m.tally('.d-n', { at: .1, for: Math.min(2, m.length * .55) }); words(m, .3); m.line('.l-line', { at: .1, for: Math.min(2.2, m.length * .6) }); m.to('.l-area', { at: 1, for: 1.2, from: { opacity: 0 } }); m.to('.l-dot', { at: Math.min(2.1, m.length * .58), for: .6, ease: 'spring', from: { scale: 0 } }); m.to('.l-guide', { at: 0, for: .1, from: { opacity: 0 }, to: { opacity: 0 } }); } }),
    /** title, items: three or four of icon, title, text */
    cards: o => { const n = list(o.items, 'items', o.name, 4); return { html: () => { const t = tallFilm(); return '<div class="d-in" style="justify-content:center;gap:' + (o.title ? 60 : 0) + 'px;' + (t ? 'padding:120px 70px' : '') + '">' + (o.title ? big('h2', o.title, t ? 120 : 124, t ? 3 : 1, 0, 'width:100%') : '') + '<div class="d-grid" style="grid-template-columns:repeat(' + (t ? 1 : n.length === 4 ? 4 : n.length) + ',1fr);grid-auto-rows:' + (t ? 330 : 500) + 'px">' + n.map(x => '<div class="card d-box">' + tile(x.icon, 44) + '<h3>' + rich(x.title) + '</h3>' + (x.text ? '<p style="min-height:' + (t ? 0 : 2.84) + 'em">' + safe(x.text) + '</p>' : '') + '</div>').join('') + '</div></div>'; },
        draw: m => { words(m, .1); m.to('.d-box', { at: .5, for: 1, stagger: .16, from: { y: 190, tiltX: 26, opacity: 0 } }); m.to('.d-box .d-tile', { at: .95, for: .8, stagger: .16, ease: 'spring', from: { scale: 0, rotate: -40 } }); m.shine('.d-box', { at: 1.5, for: 1.5 }); pulse(m, '.d-box', 1.8); } }; },
    /** title, items: three of title, text */
    steps: o => { const n = list(o.items, 'items', o.name, 3), bn = n.some(x => JOINED.test(x.title)); return { html: () => { const t = tallFilm(); return '<div class="d-in d-mid" style="gap:' + (t ? 90 : 110) + 'px">' + big('h2', o.title, t ? 120 : 124, t ? 3 : 1, 0, 'width:100%') + '<div style="position:relative;display:flex;width:100%;' + (t ? 'flex-direction:column;gap:64px' : '') + '">' + (t ? '' : '<svg style="position:absolute;left:0;top:81px" width="1680" height="6"><line class="d-l" x1="' + 1680 / n.length / 2 + '" x2="' + (1680 - 1680 / n.length / 2) + '" y1="3" y2="3" stroke="var(--accent)" stroke-width="6"/></svg>') + n.map((x, i) => '<div class="d-step"><i>' + (bn ? '১২৩'[i] : i + 1) + '</i><h3>' + rich(x.title) + '</h3>' + (x.text ? '<p>' + safe(x.text) + '</p>' : '') + '</div>').join('') + '</div></div>'; },
        draw: m => { words(m, .1); const gap = Math.min(.75, m.length / 6); if (m.has('.d-l')) m.line('.d-l', { at: .6, for: gap * n.length, ease: 'inOut' }); m.all('.d-step').forEach((el, i) => { const at = .5 + i * gap; m.to([el.children[0]], { at, for: .9, ease: 'spring', from: { scale: 0 } }); m.to([el.children[1], el.children[2]].filter(Boolean), { at: at + .2, for: .8, stagger: .1, from: { y: 40, opacity: 0 } }); }); pulse(m, '.d-step', .5 + gap * n.length + .3); } }; },
    /** title, before and after: title, items (words) */
    compare: o => { const side = (x, win) => '<div class="card d-side ' + (win ? 'd-win' : 'd-dim') + '"><b>' + rich(x && x.title) + '</b>' + list(x && x.items, 'items', o.name, 4).map(t => '<div>' + tile(win ? 'check' : 'close', 32) + '<span>' + safe(t) + '</span></div>').join('') + '</div>'; return { html: () => '<div class="d-in d-mid" style="gap:64px;' + (tallFilm() ? 'padding:110px 70px' : '') + '">' + (o.title ? big('h2', o.title, 120, tallFilm() ? 3 : 1, 0, 'width:100%') : '') + '<div style="display:flex;gap:44px;width:100%;' + (tallFilm() ? 'flex-direction:column' : '') + '">' + side(o.before) + side(o.after, true) + '</div></div>',
        draw: m => { words(m, .1); m.to('.d-side.d-dim', { at: .4, for: .9, from: { x: -160, opacity: 0 }, to: { opacity: .72 } }); m.to('.d-dim>div', { at: .7, stagger: .1, from: { opacity: 0, x: -30 } }); m.to('.d-win', { at: 1.2, for: 1.1, ease: 'spring', from: { x: 200, scale: .85, opacity: 0 } }); m.to('.d-win>div', { at: 1.5, stagger: .16, from: { opacity: 0, x: 40 } }); m.to('.d-win .d-tile', { at: 1.55, stagger: .16, for: .7, ease: 'spring', from: { scale: 0 } }); m.shine('.d-win', { at: 2 }); m.to('.d-win', { at: 2, for: 1.2, ease: 'inOut', from: { scale: 1 }, to: { scale: 1.03 } }); } }; },
    /** text, name, role */
    quote: o => ({ html: () => '<div class="d-in d-mid' + horizon() + '" style="gap:50px"><div class="d-q gradient" style="font:800 260px/0.7 Georgia,serif;height:110px">“</div>' + big('h2', o.text, tallFilm() ? 100 : 104, tallFilm() ? 7 : 3, film.width - 340) + '<div class="row d-who" style="gap:26px;text-align:left">' + ui.face({ name: o.person || 'A', size: 104 }) + '<div><b style="display:block;font-size:42px">' + safe(o.person) + '</b><span style="font-size:34px;color:var(--muted)">' + safe(o.role) + '</span></div></div></div>',
      draw: m => { m.to('.d-q', { at: 0, for: .9, ease: 'spring', from: { scale: .2, opacity: 0 } }); m.text('.d-t', { at: .25, style: 'blur', stagger: .07, for: .9 }); m.to('.d-who', { at: 1.1, for: .9, from: { y: 50, opacity: 0 } }); } }),
    /** title, icons, name, icon. Everything around one middle */
    orbit: o => { const n = list(o.icons, 'icons', o.name, 8), inner = Math.floor(n.length / 2.6); return { html: () => { const t = tallFilm(), x = t ? 50 : 72, y = t ? 62 : 50; return '<div style="position:absolute;left:' + x + '%;top:' + y + '%">' + [520, 860].map(d => '<i class="d-orb" style="left:0;top:0;width:' + d + 'px;height:' + d + 'px;margin:-' + d / 2 + 'px 0 0 -' + d / 2 + 'px"></i>').join('') + n.map(i => '<span class="d-sat" style="left:0;top:0">' + ui.icon(i, 58) + '</span>').join('') + '<span class="d-tile d-sun" style="position:absolute;left:-120px;top:-120px;width:240px;height:240px;border-radius:66px">' + ui.icon(o.icon || 'bolt', 124, { stroke: 2 }) + '</span></div><div style="position:absolute;' + (t ? 'left:70px;right:70px;top:190px;text-align:center;align-items:center' : 'left:120px;top:0;bottom:0;width:780px;justify-content:center') + ';display:flex;flex-direction:column;gap:34px">' + kick(o.kicker) + big('h2', o.title, t ? 124 : 136, t ? 3 : 4, t ? 940 : 760) + under(o.text) + '</div>'; },
        draw: m => { words(m, .2); m.to('.d-sun', { at: .05, for: 1.1, ease: 'spring', from: { scale: 0, rotate: -60 } }); m.to('.d-orb', { at: .2, for: 1.2, stagger: .15, from: { scale: .3, opacity: 0 } }); m.all('.d-sat').forEach((el, i) => { const near = i < inner, r = (near ? 260 : 430) * m.at(.35 + i * .07, 1.2), a = (near ? i / inner : (i - inner) / (n.length - inner)) * 6.2832 + (near ? .32 : -.2) * m.t + .5; m.to(el, { at: 0, for: .01, to: { x: Math.cos(a) * r, y: Math.sin(a) * r } }); m.to(el, { at: .35 + i * .07, for: .7, from: { opacity: 0, scale: .4 } }); }); } }; },
    /** title, value, change, values or bars */
    chart: o => ({ html: () => { const t = tallFilm(), w = t ? 940 : 1680, h = t ? 620 : 470; return '<div class="d-in" style="justify-content:center;gap:50px;' + (t ? 'padding:110px 70px' : 'padding:70px 120px') + '">' + big('h2', o.title, 112, t ? 3 : 1, 0, 'width:100%') + '<div class="card d-c" style="padding:46px 50px;border-radius:40px;position:relative;overflow:hidden"><div class="row" style="align-items:baseline;gap:34px;margin-bottom:34px"><strong class="d-n" style="font-size:120px;line-height:1.1;font-weight:800;letter-spacing:-.04em">' + safe(o.value) + '</strong>' + (o.change ? '<em style="font-style:normal;font-size:46px;font-weight:700;color:var(--good)">' + safe(o.change) + '</em>' : '') + '</div>' + (o.bars ? ui.bars({ values: o.bars, height: h, gap: 28, bar: Math.floor((w - 103 - 28 * (o.bars.length - 1)) / o.bars.length) }) : ui.chart({ values: o.values, width: w - 100, height: h })) + '</div></div>'; },
      draw: m => { words(m, .1); m.to('.d-c', { at: .3, for: 1.2, from: { y: 200, tiltX: 22, opacity: 0 } }); if (o.value) m.tally('.d-n', { at: .7 }); if (o.bars) m.to('.l-bar', { at: .8, for: 1, stagger: .08, ease: 'back', from: { scaleY: 0 } }); else { m.line('.l-line', { at: .8, for: 1.7 }); m.to('.l-area', { at: 1.6, for: 1, from: { opacity: 0 } }); m.to('.l-dot', { at: 2.4, for: .6, ease: 'spring', from: { scale: 0 } }); } m.shine('.d-c', { at: 2.2, for: 1.6 }); } }),
    /** title, text, value in percent, label */
    goal: o => ({ html: () => { const t = tallFilm(); return '<div class="' + (t ? 'd-in d-mid' : 'split') + '" style="' + (t ? 'gap:110px' : '') + '"><div style="display:flex;flex-direction:column;gap:36px;' + (t ? 'align-items:center' : '') + '">' + kick(o.kicker) + big('h2', o.title, t ? 130 : 146, 3, t ? 900 : 780) + under(o.text) + '</div><div class="row" style="justify-content:center">' + ui.ring({ value: parseFloat(plain(o.value)) || 0, text: safe(JOINED.test(o.title + o.label) ? local(parseFloat(plain(o.value)) || 0) : parseFloat(plain(o.value)) || 0) + '%', size: t ? 720 : 700, label: safe(o.label), class: 'd-r' }) + '</div></div>'; },
      draw: m => { words(m, .2); m.to('.d-r', { at: .1, for: 1.2, from: { scale: .6, opacity: 0, rotate: -30 } }); m.line('.d-r .l-line', { at: .4, for: 1.8 }); m.tally('.d-r strong', { at: .4, for: 1.8 }); m.float('.d-r', { y: 12 }); } }),
    /** brand, icon, title, button, url */
    end: o => ({ html: () => '<div class="d-in d-mid' + horizon() + '" style="gap:36px">' + ui.logo({ name: safe(o.brand), icon: o.icon, size: tallFilm() ? 170 : 176, class: 'd-lg' }) + (o.title ? big('h2', o.title, 84, 2, film.width - 300, 'font-weight:600') : '') + (o.button ? '<div class="button d-b" style="font-size:52px;padding:32px 70px">' + safe(o.button) + ui.icon('arrow', 48, { stroke: 2.4 }) + '</div>' : '') + (o.url ? '<p class="d-p" style="font-size:40px">' + safe(o.url) + '</p>' : '') + '</div>',
      draw: m => { m.float('.d-lg', { y: 8, every: 3.6 }); m.to('.d-lg', { at: 0, for: 1.2, ease: 'spring', from: { scale: .3, opacity: 0 } }); words(m, .5); if (o.button) { m.to('.d-b', { at: 1, for: 1, ease: 'spring', from: { y: 90, scale: .7, opacity: 0 } }); m.shine('.d-b', { at: 1.9 }); m.float('.d-b', { y: 6 }); } } })
  };

  // ------------------------------------------------------------------ the film
  const light = c => { const v = colour(c) || [0, 0, 0]; return (v[0] * 299 + v[1] * 587 + v[2] * 114) / 1000 > 150; };
  // The stage is larger than a phone. In a frame of its own it does not make the page wider,
  // because a phone would then show only a corner of it.
  let frame = null;
  const fit = () => {
    if (!stage || !frame) return;
    const w = frame.clientWidth, h = frame.clientHeight, k = Math.min(w / film.width, h / film.height);
    if (k > 0) stage.style.transform = 'translate(' + ((w - film.width * k) / 2).toFixed(2) + 'px,' + ((h - film.height * k) / 2).toFixed(2) + 'px) scale(' + k + ')';
  };
  const hex = v => '#' + v.map(x => Math.round(clamp(x, 0, 255)).toString(16).padStart(2, '0')).join('');
  const lum = c => { const v = (colour(c) || [0, 0, 0]).map(x => { x /= 255; return x <= .04 ? x / 12.92 : Math.pow((x + .055) / 1.055, 2.4); }); return .2126 * v[0] + .7152 * v[1] + .0722 * v[2]; };
  const contrast = (a, b) => { const x = lum(a), y = lum(b); return (Math.max(x, y) + .05) / (Math.min(x, y) + .05); };
  /** Moves a colour towards another one until it stands out enough. */
  const apart = (c, from, to, want) => { if (!colour(c) || !colour(from)) return c; for (let i = 0; i < 24 && contrast(c, from) < want; i++) c = hex(colour(c).map((v, j) => mix(v, colour(to)[j], .06))); return c; };
  /** Colours, fonts and background that belong together. The second font is for Bangla. */
  const styles = {
    midnight: { font: 'Plus Jakarta Sans', bangla: 'Anek Bangla', colours: { bg: '#07080f', ink: '#f7f8ff', accent: '#7c86ff', accent2: '#c48bff' }, background: { pattern: 'horizon' } },
    sky: { font: 'Inter Tight', bangla: 'Anek Bangla', colours: { bg: '#eef2ff', ink: '#0d1230', muted: '#59607f', accent: '#2f5bff', accent2: '#8a4bff' }, background: { pattern: 'beams' } },
    aurora: { font: 'Sora', bangla: 'Hind Siliguri', colours: { bg: '#03110e', ink: '#f1fffa', accent: '#2ee6a6', accent2: '#5cc8ff', card: '#0b211c', line: '#1f4038' }, background: { pattern: 'beams' } },
    ember: { font: 'Space Grotesk', bangla: 'Hind Siliguri', colours: { bg: '#110705', ink: '#fff6f0', accent: '#ff7a45', accent2: '#ffc65c', card: '#221310', line: '#442a22' }, background: { pattern: 'horizon' } },
    paper: { font: 'Bricolage Grotesque', bangla: 'Hind Siliguri', colours: { bg: '#f7f4ec', ink: '#1a1712', muted: '#6d6557', accent: '#e8501f', accent2: '#f0a020', card: '#fffdf8', line: '#e6dfd0' }, background: { pattern: 'dots' } },
    lime: { font: 'Geist', bangla: 'Anek Bangla', colours: { bg: '#0a0b0a', ink: '#fbfff2', accent: '#c8ff3d', accent2: '#5dffa5', card: '#171a15', line: '#33392c' }, background: { pattern: 'grid' } }
  };
  let made = false;
  const build = () => {
    if (made) return; made = true;
    const look = film.style && styles[film.style];
    if (film.style && !look) say('There is no style "' + film.style + '". There are ' + Object.keys(styles).join(', ') + '.');
    if (look) { film.colours = Object.assign({}, look.colours, film.colours); film.background = Object.assign({}, look.background, film.background); film.font = look.font; film.fonts = [look.bangla]; film.css = ''; }
    const o = film, c = o.colours = Object.assign({ bg: '#0b0c12', ink: '#f6f7fb', muted: '#9aa0b2', accent: '#7c8cff', accent2: '#c084fc', good: '#34d399' }, o.colours);
    const day = light(c.bg);
    c.card = c.card || (day ? '#ffffff' : '#161822'); c.line = c.line || (day ? '#e4e6ee' : '#2a2d3a');
    for (const k in c) if (colour(c[k])) c[k] = hex(colour(c[k]));
    if (!day) { c.card = apart(c.card, c.bg, '#c8d0ff', 1.2); c.line = apart(c.line, c.card, '#d5dcff', 1.32); }
    c.muted = apart(c.muted, day ? c.bg : c.card, day ? '#000000' : '#ffffff', day ? 4.6 : 6.2); c.ink = apart(c.ink, c.bg, day ? '#000000' : '#ffffff', 12);
    c.accent = apart(c.accent, c.bg, day ? '#000000' : '#ffffff', 3.4);
    const lift = (x, k) => colour(x) ? hex(colour(x).map((v, i) => mix(v, (day ? [255, 255, 255] : [200, 210, 255])[i], k))) : x;
    c['card-up'] = lift(c.card, day ? 1 : .07); c.pane = day ? '#f7f8fb' : hex((colour(c.bg) || [11, 12, 18]).map((v, i) => mix(v, (colour(c.card) || [22, 24, 34])[i], .55)));
    c.edge = day ? 'rgba(255,255,255,.9)' : 'rgba(255,255,255,.11)'; c.halo = c.accent + (day ? '40' : '80');
    o.background = Object.assign({ glow: [c.accent + '66', c.accent2 + '55'], pattern: 'none', grain: .35, shade: day ? 0 : .34 }, o.background);
    const head = D.createElement('style');
    head.textContent = ':root{' + Object.entries(c).map(([k, v]) => '--' + k + ':' + v).join(';') + ';--on-accent:' + (light(c.accent) ? '#0b0c12' : '#ffffff') + ";--font:'" + (o.font || 'Inter') + "'" + (o.fonts || []).map(f => ",'" + f + "'").join('') + '}' + CSS + (o.css || '');
    D.head.prepend(head);
    // Each font has a request of its own, so that a name that does not exist only costs that font.
    W.limeFont = Promise.all([o.font || 'Inter'].concat(o.fonts || []).concat('Noto Sans Bengali').filter((n, i, a) => a.indexOf(n) === i).map(n => new Promise(ok => {
      const f = D.createElement('link'); f.rel = 'stylesheet'; f.onload = f.onerror = ok; setTimeout(ok, 5000);
      f.href = 'https://fonts.googleapis.com/css2?family=' + n.replace(/ /g, '+') + ':wght@400;500;600;700;800&display=swap'; D.head.append(f);
    })));
    stage = D.createElement('div'); stage.id = 'lime-stage'; stage.style.width = o.width + 'px'; stage.style.height = o.height + 'px'; if (o.lang) stage.lang = o.lang;
    const layer = (n, css) => { const e = D.createElement('div'); e.className = n; e.style.cssText = css || ''; stage.append(e); return e; };
    backdrop = layer('l-back');
    const ink = 'color-mix(in srgb,var(--ink) ', b = o.background;
    if (b.pattern === 'grid') world = layer('l-world', 'background-image:linear-gradient(' + ink + '7%,transparent) 1.500px,transparent 1.500px),linear-gradient(90deg,' + ink + '7%,transparent) 1.500px,transparent 1.500px);background-size:96px 96px;-webkit-mask-image:radial-gradient(ellipse at center,#000 20%,transparent 78%)');
    if (b.pattern === 'dots') world = layer('l-world', 'background-image:radial-gradient(' + ink + '18%,transparent) 2px,transparent 2.500px);background-size:44px 44px;-webkit-mask-image:radial-gradient(ellipse at center,#000 15%,transparent 80%)');
    if (b.pattern === 'beams') world = layer('l-world', 'inset:-30% -20%;transform-origin:50% 0;background:repeating-conic-gradient(from 150deg at 50% -8%,transparent 0deg,' + c.accent + '30 5deg,transparent 11deg,' + c.accent2 + '22 17deg,transparent 24deg);-webkit-mask-image:radial-gradient(ellipse 70% 90% at 50% 10%,#000,transparent 75%)');
    if (b.pattern === 'horizon') { const w = Math.max(o.width * .7, o.height * .8), h = o.height * .65; world = layer('l-world', 'background:radial-gradient(ellipse ' + w + 'px ' + h + 'px at 50% ' + (o.height * .79 + h) + 'px,' + c.bg + ' 0%,' + c.bg + ' 72%,' + c.accent + '2b 97%,' + c.accent + 'dd 99.7%,' + c.ink + 'cc 100%,' + c.accent + 'aa 100.6%,' + c.accent + '66 105%,' + c.accent2 + '30 120%,transparent 158%)'); }
    for (const s of scenes) addScene(s);
    if (b.shade) layer('l-shade', 'background:radial-gradient(ellipse at center,transparent 45%,rgba(0,0,0,' + b.shade + '))');
    if (b.grain) grain = layer('l-grain', 'opacity:' + b.grain + ";background-image:url(\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='240' height='240'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='.85' numOctaves='2' stitchTiles='stitch'/%3E%3CfeColorMatrix values='0 0 0 0 .5 0 0 0 0 .5 0 0 0 0 .5 0 0 0 .55 0'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)'/%3E%3C/svg%3E\")");
    let view = D.querySelector('meta[name="viewport"]');
    if (!view) { view = D.createElement('meta'); view.name = 'viewport'; D.head.append(view); }
    view.content = 'width=device-width, initial-scale=1, minimum-scale=1, maximum-scale=1';
    frame = D.createElement('div'); frame.id = 'lime-frame'; frame.append(stage); D.body.append(frame);
    const sign = D.createElement('div'); sign.id = 'lime-play'; frame.append(sign);
    bar = D.createElement('div'); bar.id = 'lime-bar'; bar.innerHTML = '<i></i>'; D.body.append(bar);
    fitWords(); fit(); W.addEventListener('resize', fit); if (W.ResizeObserver) new ResizeObserver(fit).observe(frame);
    W.duration = o.length || Math.max(1, ...scenes.map(s => s.end));
    if (!scenes.length) say('There is no scene.');
    scenes.forEach((s, i) => { const n = scenes[i + 1]; if (n && n.start > s.end + .05) say('Nothing is shown between ' + s.end + ' s and ' + n.start + ' s.'); });
    W.ready = (async () => {
      await W.limeFont;
      try { await Promise.race([Promise.all(['500', '700', '800'].map(w => D.fonts.load(w + " 40px '" + (o.font || 'Inter') + "'"))).then(() => D.fonts.ready), new Promise(ok => setTimeout(ok, 4000))]); } catch (e) {}
      await Promise.all(Array.from(D.images).map(i => i.complete ? 0 : new Promise(ok => { i.addEventListener('load', ok); i.addEventListener('error', ok); setTimeout(ok, 8000); })));
      fitWords(); W.limeReady = true;
    })();
    let from = 0, ended = false, begun = false;
    const begin = () => {
      if (begun) return; begun = true;
      from = performance.now();
      const step = () => { if (still) return; if (playing) { const t = (performance.now() - from) / 1000; draw(Math.min(t, W.duration - .001)); if (t > W.duration) { playing = false; ended = true; bar.classList.add('on'); sign.classList.add('on'); } } requestAnimationFrame(step); };
      step();
    };
    // A slow connection must not keep the video from starting. The fonts then come in while it plays.
    W.ready.then(begin); setTimeout(begin, 1500);
    // Taps before it plays, or right after, are those that opened it.
    D.addEventListener('click', () => { if (still || !begun || !ended && performance.now() - from < 700) return; playing = !playing; bar.classList.toggle('on', !playing); sign.classList.toggle('on', !playing); if (playing) { from = performance.now() - (ended ? 0 : now * 1000); ended = false; } });
  };
  const joinUp = root => { for (const el of [root, ...root.querySelectorAll('*')]) if (JOINED.test(Array.from(el.childNodes).filter(n => n.nodeType === 3).map(n => n.data).join(''))) for (let e = el; e && e !== root.parentElement; e = e.parentElement) { if (e !== el && !/^H\d$/.test(e.tagName)) continue; e.classList.add('l-joined'); } };
  const fitWords = () => {
    for (const el of stage.querySelectorAll('[data-fit]')) {
      const [lines, most] = el.dataset.fit.split(' ').map(Number); let size = most;
      for (let i = 0; i < 40; i++) {
        el.style.fontSize = size.toFixed(1) + 'px';
        const high = parseFloat(getComputedStyle(el).lineHeight) || size * 1.2;
        if (Math.round(el.offsetHeight / high) <= lines && el.scrollWidth <= el.clientWidth + 2) break;
        size *= .95;
      }
    }
  };
  const addScene = s => {
    s.box = D.createElement('section'); s.box.className = 'l-box'; s.root = D.createElement('div'); s.root.className = 'l-scene'; s.root.id = 'scene-' + s.name; s.box.append(s.root); s.found = new Map();
    s.root.innerHTML = typeof s.html === 'function' ? s.html(ui) : s.html || ''; s.box.style.visibility = 'hidden';
    if (s.css) { const c = D.createElement('style'); c.textContent = '#scene-' + CSS_escape(s.name) + '{' + s.css + '}'; D.head.append(c); }
    joinUp(s.root); stage.append(s.box);
  };
  const CSS_escape = n => String(n).replace(/[^\w-]/g, '-');

  // ------------------------------------------------------------------ what is wrong with the picture
  const visible = el => { let o = 1; for (let e = el; e && e !== stage; e = e.parentElement) { const s = getComputedStyle(e); if (s.visibility === 'hidden' || s.display === 'none') return 0; o *= +s.opacity; } return o; };
  const inspect = (s, settled) => {
    const out = [], frame = stage.getBoundingClientRect(), k = frame.width / film.width, words = [];
    let seen = 0;
    for (const el of s.root.querySelectorAll('*')) {
      if (el.closest('.l-cursor,.l-face') || visible(el) < .6) continue;
      const r = el.getBoundingClientRect(); if (r.width < 2 || r.height < 2) continue;
      if (/^(?:IMG|svg|path|CANVAS|VIDEO)$/.test(el.tagName) || el.matches('.card,.l-browser,.l-phone,.button')) seen++;
      const own = Array.from(el.childNodes).filter(n => n.nodeType === 3 && n.data.trim()), holds = el.classList.contains('l-part') ? null : el.limeParts ? el : own.length ? el : null;
      if (!holds || el.closest('.l-word')) continue;
      seen++;
      const said = el.textContent.trim().replace(/\s+/g, ' ').slice(0, 40), inside = el.closest('.l-browser,.l-phone,.card,.glass,.l-toast,[data-small]');
      const range = D.createRange(); range.selectNodeContents(el); if (!el.limeParts) { range.setStartBefore(own[0]); range.setEndAfter(own[own.length - 1]); } let t = range.getBoundingClientRect();
      if (el.querySelector('.l-mask') || el.classList.contains('l-mask')) { const air = parseFloat(getComputedStyle(el).fontSize) * k * s.zoom * .3; t = { left: t.left, right: t.right, width: t.width, top: t.top + air, bottom: t.bottom - air, height: t.height - air * 2 }; }
      // Some fonts have much air above and below, and only the letters count.
      const tall = parseFloat(getComputedStyle(el).fontSize) * k * s.zoom; if (t.height < tall * 2 && t.height > tall) { const mid = (t.top + t.bottom) / 2; t = { left: t.left, right: t.right, width: t.width, top: mid - tall / 2, bottom: mid + tall / 2, height: tall }; }
      if (s.zoom < 1.03 && !el.closest('[data-out]')) {
        if (t.left < frame.left - 6 * k || t.right > frame.right + 6 * k || t.top < frame.top - 6 * k || t.bottom > frame.bottom + 6 * k) { if (!inside || !inside.matches('.l-browser,.l-phone')) out.push('"' + said + '" runs out of the picture'); }
        else if (!inside && parseFloat(getComputedStyle(el).fontSize) * 1080 / Math.min(film.width, film.height) < 30) out.push('"' + said + '" is too small to read');
        if (inside && !el.closest('.l-browser>header') && parseFloat(getComputedStyle(el).fontSize) * 1080 / Math.min(film.width, film.height) < 22) out.push('"' + said + '" is too small to read, make it 26 px or more');
        if (inside && inside !== el) { const b = inside.getBoundingClientRect(); if (inside.matches('.card,.glass,.l-toast') && (t.right > b.right + 3 * k || t.bottom > b.bottom + 3 * k)) out.push('"' + said + '" runs out of its card'); }
      }
      if (!el.closest('.d-done')) words.push({ el, t, said });
    }
    for (let i = 0; i < words.length; i++) for (let j = i + 1; j < words.length; j++) {
      const a = words[i], b = words[j]; if (a.el.contains(b.el) || b.el.contains(a.el)) continue;
      const w = Math.min(a.t.right, b.t.right) - Math.max(a.t.left, b.t.left), h = Math.min(a.t.bottom, b.t.bottom) - Math.max(a.t.top, b.t.top);
      if (w > 0 && h > 0 && w * h > .3 * Math.min(a.t.width * a.t.height, b.t.width * b.t.height)) out.push('"' + a.said + '" and "' + b.said + '" lie on top of each other');
    }
    if (!seen) out.push('nothing can be seen');
    else if (settled) {
      const all = Array.from(s.root.querySelectorAll('.l-browser,.l-phone,.card,.glass,img,svg')).filter(e => visible(e) > .5).map(e => e.getBoundingClientRect()).concat(words.map(w => w.t)).filter(r => r.width > 2 && r.height > 2);
      const cut = (v, a, b) => Math.min(b, Math.max(a, v)), wide = (Math.max(...all.map(r => cut(r.right, frame.left, frame.right))) - Math.min(...all.map(r => cut(r.left, frame.left, frame.right)))) / frame.width, high = (Math.max(...all.map(r => cut(r.bottom, frame.top, frame.bottom))) - Math.min(...all.map(r => cut(r.top, frame.top, frame.bottom)))) / frame.height;
      if (all.length && wide < .4 && high < .45) out.push('the picture is nearly empty, make the main thing much bigger');
    }
    return out;
  };
  /** Looks at every scene and tells what a person would see at once. */
  const report = () => {
    still = true;
    const list = [], shots = [], state = () => { let h = ''; looks.forEach((l, el) => { if (!el.classList.contains('l-box')) h += Object.values(l).map(v => typeof v === 'number' ? v.toFixed(2) : v).join(); }); return h + Array.from(stage.querySelectorAll('.l-scene')).map(e => e.textContent.length > 0 ? e.textContent : '').join('') + Array.from(stage.querySelectorAll('[style*="dashoffset"]')).map(e => e.style.strokeDashoffset).join(); };
    for (const s of scenes) {
      const long = s.end - s.start, found = new Map(); let last = '', since = s.start, calm = 0;
      for (let t = s.start + .75; t < s.end - .05; t += .4) { draw(t); const n = state(); if (n !== last) { last = n; since = t; } else calm = Math.max(calm, t - since); }
      for (const q of long > 3.5 ? [.35, .6, .92] : [.55, .92]) { const t = s.start + long * q; draw(t); for (const p of inspect(s, q === .6 || long <= 3.5 && q === .55)) if (!found.has(p)) found.set(p, t); }
      found.forEach((t, p) => list.push('Scene ' + s.name + ' at ' + t.toFixed(1) + ' s: ' + p + '.'));
      if (calm > 2.2) list.push('Scene ' + s.name + ': nothing moves for ' + calm.toFixed(1) + ' seconds.');
      shots.push(+(s.start + long * .38).toFixed(2), +(s.start + long * .85).toFixed(2));
    }
    draw(0);
    return { width: film.width, height: film.height, duration: W.duration, scenes: scenes.map(s => ({ name: s.name, start: s.start, end: s.end })), shots, problems: problems.concat(list).slice(0, 24) };
  };

  W.renderAt = t => { still = true; const sign = D.getElementById('lime-play'); if (sign) sign.classList.remove('on'); if (!made) build(); draw(clamp(t, 0, W.duration - .001)); };
  W.Lime = {
    video: o => { film = Object.assign(film, o); }, ease, ui, random, clamp, mix, report,
    scene: o => {
      if (o.use) {
        const d = designs[o.use];
        if (!d) say('There is no design "' + o.use + '". There are ' + Object.keys(designs).join(', ') + '.');
        else try { o = Object.assign({ into: ['zoom', 'push', 'blur'][scenes.length % 3] }, o, d(o)); } catch (e) { say('Scene ' + o.name + ': the design could not be filled: ' + e.message); }
        if (d) { delete o.css; o.calm = !/^(title|words|quote|end)$/.test(o.use); }
      }
      const n = String(o.name !== undefined ? o.name : scenes.length + 1), s = Object.assign({ into: 'fade' }, o, { name: CSS_escape(n), start: +o.start || 0 }); s.end = +o.end || s.start + 4;
      const at = scenes.findIndex(x => x.name === s.name); if (at >= 0) scenes[at] = s; else scenes.push(s);
      scenes.sort((a, b) => a.start - b.start);
    }
  };
  if (D.readyState === 'complete') setTimeout(build); else W.addEventListener('DOMContentLoaded', () => setTimeout(build));
})();
