// The gauge in the hero: a plane, a moment of the flight or a frequency gives a value, the value gives the colour
// of the whole field, as in the apps. Without this script the page shows one value and stays complete.
(() => {
  const root = document.querySelector("[data-gauge]");
  if (!root) return;
  const value = root.querySelector("[data-value]"), first = root.querySelector("[data-first]"), second = root.querySelector("[data-second]");
  const css = getComputedStyle(document.documentElement);
  const token = (name) => css.getPropertyValue(name).trim();
  const number = (n, digits = 0) => n.toLocaleString("it-IT", { minimumFractionDigits: digits, maximumFractionDigits: digits, useGrouping: "always" });
  // The six stops of the apps' scale, mixed the way the apps mix them
  const scale = (t) => {
    const at = Math.min(Math.max(t, 0), 1) * 5, i = Math.min(Math.floor(at), 4);
    return `color-mix(in oklab, var(--scale-${i + 1}) ${((at - i) * 100).toFixed(1)}%, var(--scale-${i}))`;
  };
  const show = (colour, v, a, b) => {
    root.style.setProperty("--field", colour);
    value.textContent = v; first.textContent = a; second.textContent = b;
  };
  const still = matchMedia("(prefers-reduced-motion: reduce)").matches;

  // Canvas helpers: the colours are resolved by the browser from the same tokens
  const canvas = root.querySelector("canvas"), track = root.querySelector(".track");
  const probe = document.createElement("i"); probe.hidden = true; document.body.append(probe);
  const resolved = Array.from({ length: 65 }, (_, i) => { probe.style.color = scale(i / 64); return getComputedStyle(probe).color; });
  const colour = (t) => resolved[Math.round(Math.min(Math.max(t, 0), 1) * 64)];
  probe.remove();
  let paint = () => {};
  const fit = () => {
    const r = canvas.getBoundingClientRect(), d = Math.min(devicePixelRatio || 1, 2);
    canvas.width = Math.round(r.width * d); canvas.height = Math.round(r.height * d); paint();
  };
  const pill = (c, x, y, w, h) => { c.beginPath(); c.roundRect(x, y, w, h, Math.min(w, h) / 2); c.fill(); };

  const kinds = {
    aerei() {
      const planes = [...root.querySelectorAll(".plane")];
      const pick = (b) => {
        const { ft, kt, stato } = b.dataset;
        planes.forEach((p) => p.setAttribute("aria-pressed", String(p === b)));
        show(scale(ft / 40000), number(+ft), `piedi, ${number(ft * 0.3048)} m`, `${b.dataset.nome} ${stato}, ${number(kt * 1.852)} km/h`);
      };
      planes.forEach((b) => b.addEventListener("click", () => pick(b)));
    },

    volo() {
      // Minutes and metres of a made-up flight
      const line = [[0, 0], [9, 0], [12, 900], [20, 5200], [31, 10600], [36, 11278], [74, 11278], [84, 7600], [95, 2500], [103, 0], [110, 0]];
      const TOP = 12192, END = 110, BARS = 44;
      const at = (m) => { const i = Math.max(1, line.findIndex((p) => p[0] >= m)); const [a, b] = [line[i - 1], line[i]]; return a[1] + (b[1] - a[1]) * (m - a[0]) / (b[0] - a[0]); };
      const phase = (m) => m < 9 ? "Rullaggio" : m < 12 ? "Decollo" : m < 36 ? "Salita" : m <= 74 ? "Crociera" : m < 103 ? "Discesa" : "Atterrato";
      let minute = 0;
      paint = () => {
        const c = canvas.getContext("2d"), { width: w, height: h } = canvas, step = w / BARS;
        c.clearRect(0, 0, w, h);
        for (let i = 0; i < BARS; i++) {
          const m = (i + 0.5) / BARS * END, alt = at(m), bar = Math.max(step * 0.62, alt / TOP * h);
          c.globalAlpha = m <= minute + END / BARS / 2 ? 1 : 0.28; c.fillStyle = colour(alt / TOP);
          pill(c, i * step + step * 0.19, h - bar, step * 0.62, bar);
        }
        c.globalAlpha = 1;
      };
      const set = (m) => {
        minute = m; const alt = at(m), p = phase(m);
        show(scale(alt / TOP), number(Math.round(alt)), `metri, ${p.toLowerCase()}`, `minuto ${Math.round(m)} di un volo di prova`);
        track.style.setProperty("--track", scale(alt / TOP));
        track.setAttribute("aria-valuetext", `minuto ${Math.round(m)}, ${number(Math.round(alt))} metri, ${p}`);
        paint();
      };
      return { set, start: 3, rest: +track.value };
    },

    sintonia() {
      // What the search of the app calls these frequencies. The strengths are made up.
      const S = [[99.4, "Radio FM", "musica e notiziari", .95], [121.5, "Emergenza aerea", "torri, controllo e piloti", .35], [128.125, "Banda aerea", "torri, controllo e piloti", .6], [144.8, "APRS", "posizioni dei radioamatori", .78],
        [145.6, "Ponte radioamatori", "banda dei 2 metri", .42], [156.8, "Marina canale 16", "chiamata e soccorso", .88], [161.975, "AIS", "posizioni delle navi", .55], [433.5, "Radioamatori", "banda dei 70 centimetri", .25], [446.00625, "PMR446 canale 1", "radioline libere", 1], [868.3, "Sensori 868", "termometri, allarmi, domotica", .7]];
      const BARS = 48, ROWS = 26, LAST = S.length - 1;
      const noise = (n) => { const x = Math.sin(n * 127.1) * 43758.5453; return x - Math.floor(x); };
      const spectrum = (p, seed) => Array.from({ length: BARS }, (_, i) => {
        const x = p + (i - (BARS - 1) / 2) / BARS * 1.5;
        let v = 0.05 + 0.05 * noise(i * 3.7 + seed);
        S.forEach(([, , , k], j) => { v = Math.max(v, k * Math.exp(-(((x - j) / 0.07) ** 2))); });
        return v;
      });
      const rows = [];
      paint = () => {
        const c = canvas.getContext("2d"), { width: w, height: h } = canvas, step = w / BARS, top = h * 0.5, line = (h - top) / ROWS;
        c.clearRect(0, 0, w, h);
        (rows[0] || []).forEach((v, i) => { c.fillStyle = colour(1 - v); c.globalAlpha = v > 0.12 ? 1 : 0.35; const bar = Math.max(step * 0.62, v * (top - step)); pill(c, i * step + step * 0.19, top - step * 0.6 - bar, step * 0.62, bar); });
        rows.forEach((r, y) => r.forEach((v, i) => { if (v < 0.12) return; c.fillStyle = colour(1 - v); c.globalAlpha = 0.95; c.fillRect(i * step, top + y * line, step + 0.5, line * 0.8); }));
        c.globalAlpha = 1;
      };
      let seed = 0;
      const set = (raw) => {
        const p = raw / 100, i = Math.round(p), near = Math.abs(p - i), s = S[Math.min(i, LAST)], on = near < 0.09;
        const a = Math.min(Math.floor(p), LAST - 1), f = on ? s[0] : S[a][0] + (S[a + 1][0] - S[a][0]) * (p - a);
        const c = on ? scale(1 - s[3]) : "var(--color-idle)";
        show(c, number(f, 3), on ? `MHz, ${s[1]}` : "MHz, solo rumore", on ? s[2] : "continua a girare");
        track.style.setProperty("--track", c);
        track.setAttribute("aria-valuetext", `${number(f, 3)} megahertz, ${on ? s[1] : "nessun segnale"}`);
        if (!rows.length) for (let y = 0; y < ROWS; y++) rows.push(noise(y * 5.3) > 0.38 ? spectrum(on ? i : p, y) : spectrum(p + 40, y));
        rows.unshift(spectrum(on ? i : p, ++seed)); rows.length = ROWS; paint();
      };
      return { set, start: +track.value, rest: +track.value };
    },
  };

  const gauge = kinds[root.dataset.gauge]();
  if (!gauge) return;
  let entering = false;
  track.addEventListener("input", () => { entering = false; gauge.set(+track.value); });
  gauge.set(gauge.rest); fit();
  new ResizeObserver(fit).observe(canvas);
  // One entrance: the flight climbs to its cruise, then waits for a hand
  if (!still && gauge.start !== gauge.rest) {
    entering = true;
    const t0 = performance.now(), D = 1400;
    const step = (t) => {
      if (!entering) return;
      const k = Math.min(Math.max((t - t0) / D, 0), 1), e = 1 - (1 - k) ** 3, m = gauge.start + (gauge.rest - gauge.start) * e;
      track.value = m; gauge.set(m);
      if (k < 1) requestAnimationFrame(step); else entering = false;
    };
    requestAnimationFrame(step);
  }
})();
