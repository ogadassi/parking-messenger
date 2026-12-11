/* Forest Glass · phone colors (Material You) on Android 12+.
   Forest's own palette is the default. When the app passes the phone's Material You primary
   (the same `colors` object ac-notification and parking-messenger already hand their pages),
   the palette takes the phone's hue, and some of its colourfulness, while every token keeps
   its own lightness, measured as WCAG luminance. So every contrast ratio stays what it is in
   Forest, in both themes, whatever the wallpaper.
     · accent family (mint, ground, nebula, surfaces, inks, focus, tint, scrim and the colours
       inside the shadows): hue → the phone's, offsets from the anchor up to 30° kept (a tinted
       neutral further off, like a navy ground under an emerald accent, takes the phone's hue); chroma × k, where
       k = min(1, phone chroma / REF_CHROMA); luminance unchanged.
     · signals (amber, danger): keep their hue unless the phone's hue comes within MIN_GAP of
       one; then that signal turns the shortest way to MIN_GAP away from the accent and from
       the other signal. Luminance unchanged.
     · white and black (glass fills, rims, highlights, glass ink in dark): untouched.
   API: FGDynamic.apply(colors, el?, palette?) · FGDynamic.clear(el?) · FGDynamic.derive(base, primary, palette?)
   The same file serves other apps with their own palette: see FOREST below. */
(function () {
  var REF_CHROMA = 0.10;   // OKLCH chroma of a vivid Material You primary (tone 80); at or above it, Forest's full colourfulness
  var MIN_GAP = 40;        // degrees of hue an accent keeps from amber and danger, and they from each other
  var ACHROMATIC = 0.004;  // below this chroma a colour is white, black or grey: left alone
  var MAX_OFFSET = 30;     // a token within this many degrees of the anchor keeps its offset; further off, it is a tinted neutral and takes the phone's hue

  // Every token whose value holds a colour. Keep in step with tokens.json (color and shadow families).
  var TOKENS = ['ground', 'nebula-1', 'nebula-2', 'nebula-3', 'surface-solid', 'surface-solid-deep',
    'ink', 'ink-2', 'ink-3', 'ink-glass', 'ink-glass-2', 'ink-glass-3', 'mint', 'mint-deep', 'on-mint',
    'spirit', 'amber', 'danger', 'glass-fill-top', 'glass-fill-bottom', 'glass-edge', 'glass-highlight',
    'frost-fill', 'glass-tint', 'liquid-edge', 'rim', 'rim-soft', 'focus-fill-top', 'focus-fill-bottom',
    'focus-edge', 'focus-glow', 'scrim', 'shadow-highlight', 'shadow-focus', 'shadow-action', 'shadow-move',
    'shadow-panel', 'shadow-liquid', 'shadow-inner-glow', 'text-haze'];

  // A palette tells the engine which tokens to read, which one is the accent the phone's hue lands on,
  // and which are signals, with the dark value each signal's hue is measured from (so both themes
  // turn a signal by the same angle). channels: tokens to also publish as `--<name>-rgb: r g b`,
  // for `rgb(var(--<name>-rgb) / .12)` in stylesheets. Forest Glass's own is the default; another app
  // passes its own (parking-messenger does).
  var FOREST = { anchor: 'mint', tokens: TOKENS, signals: { amber: '#f9bd22', danger: '#ffb4ab' }, channels: [] };

  // ── colour math: sRGB ⇄ OKLab/OKLCH, WCAG luminance ──
  function toLin(v) { v /= 255; return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }
  function toSrgb(v) { v = v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055; return v * 255; }
  function lum(rgb) { return 0.2126 * toLin(rgb[0]) + 0.7152 * toLin(rgb[1]) + 0.0722 * toLin(rgb[2]); }
  function oklch(rgb) {
    var r = toLin(rgb[0]), g = toLin(rgb[1]), b = toLin(rgb[2]);
    var l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
    var m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
    var s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
    var L = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
    var A = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s;
    var B = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
    var h = Math.atan2(B, A) * 180 / Math.PI;
    return [L, Math.sqrt(A * A + B * B), h < 0 ? h + 360 : h];
  }
  function linFromOklch(L, C, h) {
    var A = C * Math.cos(h * Math.PI / 180), B = C * Math.sin(h * Math.PI / 180);
    var l = L + 0.3963377774 * A + 0.2158037573 * B, m = L - 0.1055613458 * A - 0.0638541728 * B,
        s = L - 0.0894841775 * A - 1.2914855480 * B;
    l = l * l * l; m = m * m * m; s = s * s * s;
    return [4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
           -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
           -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s];
  }
  function inGamut(c) { return c[0] >= -1e-4 && c[0] <= 1.0001 && c[1] >= -1e-4 && c[1] <= 1.0001 && c[2] >= -1e-4 && c[2] <= 1.0001; }
  function fit(L, C, h) {           // the colour at L and h with the most chroma up to C that sRGB can show
    var lo = 0, hi = C, c = linFromOklch(L, C, h);
    if (inGamut(c)) return c;
    for (var i = 0; i < 24; i++) { var mid = (lo + hi) / 2; if (inGamut(linFromOklch(L, mid, h))) lo = mid; else hi = mid; }
    return linFromOklch(L, lo, h);
  }
  function linLum(c) { return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]; }
  function atLuminance(Y, C, h) {   // the OKLCH lightness whose fitted colour has WCAG luminance Y
    var lo = 0, hi = 1, c;
    for (var i = 0; i < 32; i++) { var mid = (lo + hi) / 2; c = fit(mid, C, h); if (linLum(c) < Y) lo = mid; else hi = mid; }
    c = fit((lo + hi) / 2, C, h);
    return c.map(function (v) { return Math.round(Math.min(255, Math.max(0, toSrgb(Math.min(1, Math.max(0, v)))))); });
  }
  function hueGap(a, b) { var d = Math.abs(a - b) % 360; return d > 180 ? 360 - d : d; }

  function parse(str) {
    var m = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(str.trim());
    if (m) {
      var x = m[1].length === 3 ? m[1].replace(/./g, '$&$&') : m[1], n = parseInt(x, 16);
      return [n >> 16, (n >> 8) & 255, n & 255, 1];
    }
    m = /rgba?\(([^)]+)\)/i.exec(str);
    if (m) { var p = m[1].split(/[\s,\/]+/).filter(Boolean).map(parseFloat); return [p[0], p[1], p[2], p.length > 3 ? p[3] : 1]; }
    return null;
  }
  function fmt(rgb, a) {
    if (a >= 1) return '#' + rgb.map(function (v) { return (v < 16 ? '0' : '') + v.toString(16); }).join('');
    return 'rgba(' + rgb.join(',') + ',' + (+a.toFixed(3)) + ')';
  }
  var COLOR = /#[0-9a-f]{6}\b|#[0-9a-f]{3}\b|rgba?\([^)]*\)/gi;

  // ── the derivation, pure: base = {token: css value} for one theme, primary = '#rrggbb' ──
  function derive(base, primary, palette) {
    palette = palette || FOREST;
    var p = parse(primary || ''); if (!p) return null;
    var P = oklch(p), anchor = oklch(parse(base[palette.anchor])), k = Math.min(1, P[1] / REF_CHROMA);
    var accentHue = P[2];
    // where the two signals sit: kept, or turned the shortest way clear of the accent and each other
    var sig = {}, placed = [accentHue];
    var names = Object.keys(palette.signals);
    names.forEach(function (name) {
      var h0 = oklch(parse(palette.signals[name]))[2], best = h0;
      for (var d = 0; d <= 180; d++) {
        var ok = function (h) { return placed.every(function (q) { return hueGap(h, q) >= MIN_GAP; }); };
        var towardAway = (((h0 - accentHue) % 360) + 540) % 360 - 180 >= 0 ? 1 : -1;  // try the side away from the accent first
        if (ok(h0 + towardAway * d)) { best = h0 + towardAway * d; break; }
        if (ok(h0 - towardAway * d)) { best = h0 - towardAway * d; break; }
      }
      sig[name] = { from: h0, to: (best + 360) % 360 };
      placed.push(sig[name].to);
    });
    function one(str) {
      var c = parse(str); if (!c) return str;
      var o = oklch(c); if (o[1] < ACHROMATIC) return str;
      var Y = lum(c), h, C;
      var s = null;
      names.forEach(function (n) { if (!s && o[1] > 0.05 && hueGap(o[2], sig[n].from) < 25) s = sig[n]; });
      if (s) { h = o[2] + (s.to - s.from); C = o[1]; }                 // a signal: turned only if it must be
      else {                                                           // the accent family: the phone's hue
        var off = ((o[2] - anchor[2]) % 360 + 540) % 360 - 180;
        h = accentHue + (Math.abs(off) <= MAX_OFFSET ? off : 0); C = o[1] * k;
      }
      return fmt(atLuminance(Y, C, (h + 360) % 360), c[3]);
    }
    var out = {};
    Object.keys(base).forEach(function (name) { out[name] = base[name].replace(COLOR, one); });
    (palette.channels || []).forEach(function (name) {
      var c = out[name] && parse(out[name]); if (c) out[name + '-rgb'] = c[0] + ' ' + c[1] + ' ' + c[2];
    });
    return out;
  }

  // ── applying it to a page, or to one element and what is inside it ──
  var bound = [];
  function props(palette) {
    return palette.tokens.concat((palette.channels || []).map(function (n) { return n + '-rgb'; }));
  }
  function read(el, palette) {
    var cs = getComputedStyle(el), base = {};
    palette.tokens.forEach(function (t) { var v = cs.getPropertyValue('--' + t).trim(); if (v) base[t] = v; });
    return base;
  }
  function unpaint(el, palette) { props(palette).forEach(function (t) { el.style.removeProperty('--' + t); }); }
  function paint(el, primary, palette) {
    unpaint(el, palette);                                       // read the palette's own values for this theme
    var out = derive(read(el, palette), primary, palette); if (!out) return;
    Object.keys(out).forEach(function (t) { el.style.setProperty('--' + t, out[t]); });
    el.setAttribute('data-fg-dynamic', primary);
  }
  function clear(el) {
    el = el || document.documentElement;
    bound = bound.filter(function (b) {
      if (b.el !== el) return true;
      b.stop(); unpaint(el, b.palette); return false;
    });
    el.removeAttribute('data-fg-dynamic');
  }
  // colors: the bridge's object ({primary, …}) or null. No primary → the palette's own colours.
  // Calling it again with the same primary does nothing, so it is safe on every state update.
  function apply(colors, el, palette) {
    el = el || document.documentElement; palette = palette || FOREST;
    var primary = colors && colors.primary;
    if (primary && !parse(primary)) primary = null;
    for (var i = 0; i < bound.length; i++)
      if (bound[i].el === el && bound[i].primary === primary && bound[i].palette === palette) return !!primary;
    clear(el);
    if (!primary) return false;
    paint(el, primary, palette);
    // the theme is chosen above el (data-theme) or by the OS: repaint when either changes
    var mo = new MutationObserver(function () { paint(el, primary, palette); });
    mo.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    var mq = window.matchMedia && matchMedia('(prefers-color-scheme: dark)');
    var onMq = function () { paint(el, primary, palette); };
    if (mq && mq.addEventListener) mq.addEventListener('change', onMq);
    bound.push({ el: el, primary: primary, palette: palette,
      stop: function () { mo.disconnect(); if (mq && mq.removeEventListener) mq.removeEventListener('change', onMq); } });
    return true;
  }

  var api = { apply: apply, clear: clear, derive: derive, FOREST: FOREST, TOKENS: TOKENS, REF_CHROMA: REF_CHROMA, MIN_GAP: MIN_GAP };
  if (typeof window !== 'undefined') window.FGDynamic = api;
  if (typeof module !== 'undefined') module.exports = api;
})();
