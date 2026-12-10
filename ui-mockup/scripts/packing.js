/* 3D bin packing - extreme point heuristic, pure logic, no DOM.
 * Axes: x = length, y = width, z = height (vertical).
 */
(function (root) {
  "use strict";

  const EPS = 1e-6;

  function rotations(w, h, d) {
    const seen = new Set();
    const out = [];
    [[w, h, d], [w, d, h], [h, w, d], [h, d, w], [d, w, h], [d, h, w]].forEach(function (r) {
      const key = r.join("x");
      if (!seen.has(key)) { seen.add(key); out.push({ w: r[0], h: r[1], d: r[2] }); }
    });
    return out;
  }

  function overlaps(a, b) {
    return a.x < b.x + b.w - EPS && a.x + a.w > b.x + EPS &&
           a.y < b.y + b.h - EPS && a.y + a.h > b.y + EPS &&
           a.z < b.z + b.d - EPS && a.z + a.d > b.z + EPS;
  }

  /** pack(items, container)
   * items: [{ code, w, h, d, qty, color, note }]
   * container: { w, h, d }
   */
  function pack(items, container) {
    const C = { w: +container.w, h: +container.h, d: +container.d };
    if (!(C.w > 0 && C.h > 0 && C.d > 0)) throw new Error("容器尺寸必须大于 0");

    const pieces = [];
    (items || []).forEach(function (it) {
      const qty = Math.max(0, Math.floor(+it.qty || 0));
      for (let i = 0; i < qty; i++) {
        pieces.push({ code: it.code, w: +it.w, h: +it.h, d: +it.d, color: it.color, note: it.note });
      }
    });
    // 大件优先：体积降序，同体积按最长边降序
    pieces.sort(function (a, b) {
      const va = a.w * a.h * a.d, vb = b.w * b.h * b.d;
      return vb - va || Math.max(b.w, b.h, b.d) - Math.max(a.w, a.h, a.d);
    });

    const points = [{ x: 0, y: 0, z: 0 }];
    const placed = [];
    const unplaced = [];

    function addPoint(x, y, z) {
      if (x > C.w + EPS || y > C.h + EPS || z > C.d + EPS) return;
      for (let i = 0; i < points.length; i++) {
        const p = points[i];
        if (Math.abs(p.x - x) < EPS && Math.abs(p.y - y) < EPS && Math.abs(p.z - z) < EPS) return;
      }
      points.push({ x: x, y: y, z: z });
    }

    pieces.forEach(function (piece) {
      let best = null;
      // 底层优先 → 靠前排布，让结果更像现场从里往外装
      points.sort(function (a, b) { return a.z - b.z || a.y - b.y || a.x - b.x; });
      for (let i = 0; i < points.length && !best; i++) {
        const p = points[i];
        const rs = rotations(piece.w, piece.h, piece.d);
        for (let j = 0; j < rs.length; j++) {
          const r = rs[j];
          if (p.x + r.w > C.w + EPS || p.y + r.h > C.h + EPS || p.z + r.d > C.d + EPS) continue;
          const box = { x: p.x, y: p.y, z: p.z, w: r.w, h: r.h, d: r.d,
                        code: piece.code, color: piece.color, note: piece.note };
          let hit = false;
          for (let k = 0; k < placed.length; k++) { if (overlaps(box, placed[k])) { hit = true; break; } }
          if (hit) continue;
          best = box;
          break;
        }
      }
      if (!best) { unplaced.push(piece); return; }
      placed.push(best);
      addPoint(best.x + best.w, best.y, best.z);
      addPoint(best.x, best.y + best.h, best.z);
      addPoint(best.x, best.y, best.z + best.d);
    });

    const containerVol = C.w * C.h * C.d;
    const usedVol = placed.reduce(function (s, p) { return s + p.w * p.h * p.d; }, 0);
    const totalVol = pieces.reduce(function (s, p) { return s + p.w * p.h * p.d; }, 0);

    return {
      container: C,
      placed: placed,
      unplaced: unplaced,
      totalPieces: pieces.length,
      loaded: placed.length,
      utilization: containerVol ? (usedVol / containerVol) * 100 : 0,
      cargoUtilization: totalVol ? (usedVol / totalVol) * 100 : 0,
      height: placed.reduce(function (m, p) { return Math.max(m, p.z + p.d); }, 0)
    };
  }

  const api = { pack: pack, rotations: rotations, overlaps: overlaps };
  root.Packing = api;
  if (typeof module !== "undefined" && module.exports) module.exports = api;
})(typeof window !== "undefined" ? window : globalThis);
