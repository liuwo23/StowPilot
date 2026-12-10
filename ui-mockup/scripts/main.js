const $ = (id) => document.getElementById(id);
const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));
const fmt = (n) => Math.round(n).toLocaleString("en-US");

/* ---------- data ---------- */
const DEFAULT_ITEMS = [
  { code: "CO1", w: 60, h: 40, d: 30, qty: 6 },
  { code: "CO2", w: 50, h: 40, d: 40, qty: 5 },
  { code: "CO3", w: 40, h: 30, d: 30, qty: 6 },
  { code: "CO4", w: 30, h: 30, d: 20, qty: 6 },
  { code: "CO5", w: 25, h: 20, d: 20, qty: 6 }
];
const DEFAULT_CONTAINER = { w: 130, h: 100, d: 120 };
const HUES = [226, 189, 163, 38, 268, 340, 92, 14];

let items = DEFAULT_ITEMS.map((x) => ({ ...x }));
let result = null;
let selected = -1;
let hovered = -1;
let colorMap = new Map();
let pending = null;

const escapeAttr = (s) => String(s).replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;");
const themeColor = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
const css = (c, dl = 0) => `hsl(${c.h} ${c.s}% ${Math.max(24, c.l + dl)}%)`;
const colorOf = (code) => colorMap.get(code) || { h: 220, s: 70, l: 62 };

function boxStyle(i) {
  const s = parseFloat(themeColor("--box-s")) || 68;
  const l = parseFloat(themeColor("--box-l")) || 63;
  return { h: HUES[i % HUES.length], s, l: l - (i % 3) * 4 };
}

/* ---------- theme ---------- */
function applyTheme(theme) {
  document.documentElement.dataset.theme = theme;
  $("themeBtn").querySelector("use").setAttribute("href", theme === "dark" ? "#i-sun" : "#i-moon");
  $("themeLabel").textContent = theme === "dark" ? "浅色" : "深色";
  try { localStorage.setItem("cargodeck-theme", theme); } catch (_) { /* storage unavailable */ }
  if (result) {
    colorMap = new Map([...colorMap.keys()].map((code, i) => [code, boxStyle(i)]));
    renderLegend(); renderScene(); renderDetail();
  }
}

/* ---------- input ---------- */
function readContainer() {
  return {
    w: Math.max(1, Number($("cL").value) || 1),
    h: Math.max(1, Number($("cW").value) || 1),
    d: Math.max(1, Number($("cH").value) || 1)
  };
}
function readItems() {
  return $$("#cargoBody tr").map((tr) => {
    const v = (name) => Number(tr.querySelector(`[data-f="${name}"]`).value) || 0;
    return {
      code: tr.querySelector('[data-f="code"]').value.trim() || "—",
      w: Math.max(1, v("w")), h: Math.max(1, v("h")), d: Math.max(1, v("d")),
      qty: Math.max(0, Math.floor(v("qty")))
    };
  });
}
function writeContainer(c) {
  $("cL").value = c.w; $("cW").value = c.h; $("cH").value = c.d;
}
function renderCargoRows() {
  $("cargoBody").innerHTML = items.map((it, i) => `
    <tr data-i="${i}">
      <td class="code"><input data-f="code" value="${escapeAttr(it.code)}" aria-label="编码" /></td>
      <td class="num"><input data-f="w" type="number" min="1" value="${it.w}" aria-label="长" /></td>
      <td class="num"><input data-f="h" type="number" min="1" value="${it.h}" aria-label="宽" /></td>
      <td class="num"><input data-f="d" type="number" min="1" value="${it.d}" aria-label="高" /></td>
      <td class="num"><input data-f="qty" type="number" min="0" value="${it.qty}" aria-label="件数" /></td>
      <td><button class="btn icon-only" data-del="${i}" title="删除这一行" aria-label="删除"><svg class="icon" style="width:13px;height:13px"><use href="#i-trash"/></svg></button></td>
    </tr>`).join("");
  updateHints();
}
function updateHints() {
  const c = readContainer();
  $("volHint").textContent = fmt(c.w * c.h * c.d);
  const rows = readItems();
  $("totalHint").textContent = `${rows.length} 类 · ${rows.reduce((s, r) => s + r.qty, 0)} 件`;
}

/* ---------- pack + paint ---------- */
function pack(c, its) {
  const r = window.Packing.pack(its, c);
  const codes = [...new Set(r.placed.map((p) => p.code))];
  return { result: r, colorMap: new Map(codes.map((code, i) => [code, boxStyle(i)])) };
}

function paintResult(c) {
  renderMetrics(); renderLegend(); renderScene(); renderDetail();
  $("viewStatus").textContent = `已装入 ${result.loaded} / ${result.totalPieces} · 等距视图`;
  $("stageMeta").textContent = `容器 ${c.w} × ${c.h} × ${c.d} cm`;
}

function setOverlay(mode, title, text) {
  $("overlaySpinner").style.display = mode === "loading" ? "block" : "none";
  $("overlayTitle").textContent = title;
  $("overlayText").textContent = text;
  $("overlay").classList.toggle("show", mode !== "none");
}

function run() {
  const c = readContainer();
  const its = readItems().filter((x) => x.qty > 0);
  selected = -1; hovered = -1;
  $("runBtn").disabled = true;
  setOverlay("loading", "正在计算装箱方案", "大件优先 · 6 向旋转 · 逐层填充");
  setTimeout(() => {
    try {
      const bundle = pack(c, its);
      result = bundle.result; colorMap = bundle.colorMap;
      paintResult(c);
      setOverlay("none");
    } catch (e) {
      setOverlay("error", "计算失败", e.message || "请检查输入数据");
    } finally {
      $("runBtn").disabled = false;
    }
  }, 260);
}

function renderMetrics() {
  $("mLoaded").innerHTML = `${result.loaded}<small> / ${result.totalPieces}</small>`;
  $("mUtil").innerHTML = `${result.utilization.toFixed(1)}<small>%</small>`;
  $("mLeft").innerHTML = `${result.unplaced.length}<small> 件</small>`;
  $("mHeight").innerHTML = `${fmt(result.height)}<small> cm</small>`;
  $("mLeft").parentElement.classList.toggle("warn", result.unplaced.length > 0);
}
function renderLegend() {
  $("legend").innerHTML = [...colorMap.entries()].map(([code, c]) =>
    `<span><i class="dot" style="background:${css(c)}"></i>${escapeAttr(code)}</span>`).join("");
}

/* ---------- isometric scene ---------- */
function renderScene() {
  const C = result.container;
  const raw = (x, y, z) => ({ x: (x - y) * 0.8660254, y: (x + y) * 0.5 - z });
  const corners = [[0,0,0],[C.w,0,0],[0,C.h,0],[C.w,C.h,0],[0,0,C.d],[C.w,0,C.d],[0,C.h,C.d],[C.w,C.h,C.d]]
    .map((p) => raw(p[0], p[1], p[2]));
  const minX = Math.min(...corners.map((p) => p.x)), maxX = Math.max(...corners.map((p) => p.x));
  const minY = Math.min(...corners.map((p) => p.y)), maxY = Math.max(...corners.map((p) => p.y));
  const scale = Math.min(690 / (maxX - minX || 1), 430 / (maxY - minY || 1));
  const ox = (800 - (maxX - minX) * scale) / 2 - minX * scale;
  const oy = (520 - (maxY - minY) * scale) / 2 - minY * scale + 16;
  const P = (x, y, z) => { const p = raw(x, y, z); return [p.x * scale + ox, p.y * scale + oy]; };
  const pts = (a) => a.map((p) => p.map((n) => n.toFixed(1)).join(",")).join(" ");
  const gridColor = themeColor("--grid-line") || "#cbd5e1";
  const wireColor = themeColor("--wire-line") || "#94a3b8";

  const svg = [];
  const step = Math.max(10, Math.round(Math.max(C.w, C.h) / 8 / 10) * 10);
  for (let x = 0; x <= C.w; x += step) svg.push(`<line x1="${P(x,0,0)[0]}" y1="${P(x,0,0)[1]}" x2="${P(x,C.h,0)[0]}" y2="${P(x,C.h,0)[1]}" stroke="${gridColor}" stroke-width=".6" opacity=".55"/>`);
  for (let y = 0; y <= C.h; y += step) svg.push(`<line x1="${P(0,y,0)[0]}" y1="${P(0,y,0)[1]}" x2="${P(C.w,y,0)[0]}" y2="${P(C.w,y,0)[1]}" stroke="${gridColor}" stroke-width=".6" opacity=".55"/>`);
  const edges = [[0,1],[1,3],[3,2],[2,0],[4,5],[5,7],[7,6],[6,4],[0,4],[1,5],[2,6],[3,7]];
  edges.forEach(([a, b]) => {
    const p1 = corners[a], p2 = corners[b];
    const A = [p1.x * scale + ox, p1.y * scale + oy], B = [p2.x * scale + ox, p2.y * scale + oy];
    svg.push(`<line x1="${A[0]}" y1="${A[1]}" x2="${B[0]}" y2="${B[1]}" stroke="${wireColor}" stroke-width="1" ${a === 0 || a === 2 || a === 4 || a === 6 ? 'stroke-dasharray="3 3" opacity=".45"' : 'opacity=".8"'}/>`);
  });
  const ordered = result.placed.map((b, i) => ({ b, i }))
    .sort((a, b) => (a.b.x + a.b.y + a.b.z) - (b.b.x + b.b.y + b.b.z));
  ordered.forEach(({ b, i }) => {
    const top = [P(b.x,b.y,b.z+b.d), P(b.x+b.w,b.y,b.z+b.d), P(b.x+b.w,b.y+b.h,b.z+b.d), P(b.x,b.y+b.h,b.z+b.d)];
    const front = [P(b.x,b.y+b.h,b.z), P(b.x+b.w,b.y+b.h,b.z), P(b.x+b.w,b.y+b.h,b.z+b.d), P(b.x,b.y+b.h,b.z+b.d)];
    const side = [P(b.x+b.w,b.y,b.z), P(b.x+b.w,b.y+b.h,b.z), P(b.x+b.w,b.y+b.h,b.z+b.d), P(b.x+b.w,b.y,b.z+b.d)];
    const c = colorOf(b.code);
    svg.push(`<g data-box="${i}"><polygon class="box-face" data-i="${i}" points="${pts(side)}" fill="${css(c,-15)}" stroke="${css(c,-25)}" stroke-width=".5"/><polygon class="box-face" data-i="${i}" points="${pts(front)}" fill="${css(c,-7)}" stroke="${css(c,-23)}" stroke-width=".5"/><polygon class="box-face" data-i="${i}" points="${pts(top)}" fill="${css(c,4)}" stroke="${css(c,-20)}" stroke-width=".7"/></g>`);
  });
  $("scene").innerHTML = svg.join("");
}
function renderDetail() {
  $("detailCount").textContent = `${result.placed.length} 条摆放记录`;
  $("detailBody").innerHTML = result.placed.map((b, i) => `
    <tr data-i="${i}">
      <td class="num muted">${i + 1}</td>
      <td><i class="dot" style="background:${css(colorOf(b.code))}"></i>${escapeAttr(b.code)}</td>
      <td class="num">${fmt(b.x)}</td><td class="num">${fmt(b.y)}</td><td class="num">${fmt(b.z)}</td>
      <td class="num">${fmt(b.w)} × ${fmt(b.h)} × ${fmt(b.d)}</td>
    </tr>`).join("");
}

/* ---------- interaction ---------- */
function applyHighlight() {
  const active = hovered >= 0 ? hovered : selected;
  $$(".box-face").forEach((f) => {
    f.classList.toggle("hot", Number(f.dataset.i) === active);
    f.classList.toggle("dim", active >= 0 && Number(f.dataset.i) !== active);
  });
  $$("#detailBody tr").forEach((tr) => tr.classList.toggle("active", Number(tr.dataset.i) === selected));
}
function showTip(event, i) {
  const b = result.placed[i];
  if (!b) return;
  const r = $("stage").getBoundingClientRect();
  $("tooltip").innerHTML = `<b>${escapeAttr(b.code)}</b> · ${fmt(b.w)}×${fmt(b.h)}×${fmt(b.d)} cm<br/>位置 ${fmt(b.x)}, ${fmt(b.y)}, ${fmt(b.z)} cm`;
  $("tooltip").style.left = `${event.clientX - r.left}px`;
  $("tooltip").style.top = `${event.clientY - r.top}px`;
  $("tooltip").classList.add("show");
}
const hideTip = () => $("tooltip").classList.remove("show");

$("scene").addEventListener("mousemove", (e) => {
  const face = e.target.closest("[data-i]");
  if (!face || !result) { hovered = -1; hideTip(); applyHighlight(); return; }
  hovered = Number(face.dataset.i); showTip(e, hovered); applyHighlight();
});
$("scene").addEventListener("mouseleave", () => { hovered = -1; hideTip(); applyHighlight(); });
$("scene").addEventListener("click", (e) => {
  const face = e.target.closest("[data-i]"); if (!face) return;
  selected = Number(face.dataset.i); applyHighlight();
  $(`#detailBody tr[data-i="${selected}"]`)?.scrollIntoView({ block: "nearest", behavior: "smooth" });
});
$("detailBody").addEventListener("mouseover", (e) => {
  const tr = e.target.closest("tr[data-i]"); if (!tr) return;
  hovered = Number(tr.dataset.i); applyHighlight();
});
$("detailBody").addEventListener("mouseleave", () => { hovered = -1; applyHighlight(); });
$("detailBody").addEventListener("click", (e) => {
  const tr = e.target.closest("tr[data-i]"); if (!tr) return;
  selected = Number(tr.dataset.i); applyHighlight();
});
$("cargoBody").addEventListener("input", updateHints);
$("cargoBody").addEventListener("click", (e) => {
  const btn = e.target.closest("[data-del]"); if (!btn) return;
  if (items.length <= 1) return;
  items = readItems(); items.splice(Number(btn.dataset.del), 1); renderCargoRows();
});
["cL", "cW", "cH"].forEach((id) => $(id).addEventListener("input", updateHints));
$("addBtn").addEventListener("click", () => {
  items = readItems();
  items.push({ code: `CO${String(items.length + 1).padStart(2, "0")}`, w: 40, h: 30, d: 20, qty: 5 });
  renderCargoRows();
  $$("#cargoBody tr").at(-1)?.scrollIntoView({ block: "nearest" });
});
$("resetBtn").addEventListener("click", () => {
  items = DEFAULT_ITEMS.map((x) => ({ ...x })); writeContainer(DEFAULT_CONTAINER);
  renderCargoRows(); run();
});
$("themeBtn").addEventListener("click", () =>
  applyTheme(document.documentElement.dataset.theme === "dark" ? "light" : "dark"));

/* ---------- CSV parsing ---------- */
const KEYS = {
  code: ["code", "编码", "编号", "货号", "sku", "item", "名称", "name", "no"],
  w: ["length", "长", "长度", "dim1", "l"],
  h: ["width", "宽", "宽度", "dim2", "w"],
  d: ["height", "高", "高度", "dim3", "h"],
  qty: ["count", "qty", "quantity", "数量", "件数", "pcs", "num"]
};
function colIndex(headers, key) {
  const hs = headers.map((h) => h.toLowerCase().replace(/[\s_\-()（）]/g, "").replace(/cm$/, ""));
  const ks = KEYS[key];
  let i = hs.findIndex((h) => ks.some((k) => h === k));
  if (i < 0) i = hs.findIndex((h) => ks.some((k) => h.includes(k)));
  return i;
}
function splitDelimited(text, delim) {
  const rows = []; let row = [], field = "", quoted = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quoted) {
      if (ch === '"' && text[i + 1] === '"') { field += '"'; i++; }
      else if (ch === '"') quoted = false;
      else field += ch;
    } else if (ch === '"') quoted = true;
    else if (ch === delim) { row.push(field.trim()); field = ""; }
    else if (ch === "\n") { row.push(field.trim()); if (row.some(Boolean)) rows.push(row); row = []; field = ""; }
    else if (ch !== "\r") field += ch;
  }
  row.push(field.trim());
  if (row.some(Boolean)) rows.push(row);
  return rows;
}
function parseTable(text) {
  const lines = text.replace(/^\uFEFF/, "").split(/\r?\n/).filter((l) => l.trim());
  if (lines.length < 2) return null;
  const delim = [",", ";", "\t"].sort((a, b) => lines[0].split(b).length - lines[0].split(a).length)[0];
  const rows = splitDelimited(lines.join("\n"), delim);
  if (rows.length < 2) return null;
  const idx = { code: colIndex(rows[0], "code"), w: colIndex(rows[0], "w"), h: colIndex(rows[0], "h"), d: colIndex(rows[0], "d"), qty: colIndex(rows[0], "qty") };
  if (idx.w < 0 || idx.h < 0 || idx.d < 0) return null;
  const data = rows.slice(1).map((r) => ({
    code: idx.code >= 0 ? (r[idx.code] || "—") : "—",
    w: parseFloat(r[idx.w]) || 0, h: parseFloat(r[idx.h]) || 0, d: parseFloat(r[idx.d]) || 0,
    qty: idx.qty >= 0 ? (parseInt(r[idx.qty], 10) || 0) : 1
  })).filter((x) => x.w > 0 && x.h > 0 && x.d > 0);
  return { data, hasCode: idx.code >= 0, hasQty: idx.qty >= 0 };
}
async function parseFiles(files) {
  let container = null, its = null;
  for (const f of files) {
    let table = null;
    try { table = parseTable(await f.text()); } catch (_) { /* skip unreadable */ }
    if (!table || !table.data.length) continue;
    const name = f.name.toLowerCase();
    const containerLike = /container|柜|box/.test(name) || (!table.hasCode && table.data.length <= 3);
    if (containerLike && !container) {
      const r = table.data[0]; container = { w: r.w, h: r.h, d: r.d };
    } else if (!its) its = table.data;
  }
  return { container, items: its };
}

/* ---------- modal ---------- */
function openModal() {
  pending = null;
  $("modalIdle").hidden = false; $("modalLoading").hidden = true; $("modalResult").hidden = true;
  $("modalError").hidden = true; $("fileChips").innerHTML = ""; $("fileInput").value = "";
  $("applyBtn").disabled = true;
  $("genModal").classList.add("show");
}
const closeModal = () => $("genModal").classList.remove("show");

function renderPending(p) {
  const c = p.container, r = p.bundle.result;
  $("modalIdle").hidden = true; $("modalResult").hidden = false; $("modalError").hidden = true;
  $("pContainer").textContent = `${c.w} × ${c.h} × ${c.d}`;
  $("pKinds").textContent = p.items.length;
  $("pPieces").textContent = p.items.reduce((s, i) => s + i.qty, 0);
  $("parseNote").textContent = `${r.placed.length} 件已装`;
  $("pPreview").innerHTML = p.items.slice(0, 8).map((it) => `
    <tr><td>${escapeAttr(it.code)}</td><td class="num">${it.w}</td><td class="num">${it.h}</td><td class="num">${it.d}</td><td class="num">${it.qty}</td></tr>`).join("");
  $("rLoaded").textContent = `${r.loaded}/${r.totalPieces}`;
  $("rUtil").textContent = `${r.utilization.toFixed(1)}%`;
  $("rLeft").textContent = `${r.unplaced.length} 件`;
  $("rHeight").textContent = `${fmt(r.height)} cm`;
  $("applyBtn").disabled = false;
}
function modalError(msg) {
  $("modalLoading").hidden = true; $("modalIdle").hidden = false; $("modalResult").hidden = true;
  $("modalError").textContent = msg; $("modalError").hidden = false;
  $("applyBtn").disabled = true;
}
async function handleFiles(files) {
  if (!files || !files.length) return;
  $("modalIdle").hidden = false; $("modalLoading").hidden = false; $("modalResult").hidden = true;
  $("modalError").hidden = true;
  $("fileChips").innerHTML = [...files].map((f) => `<span class="file-chip">${escapeAttr(f.name)}</span>`).join("");
  try {
    const parsed = await parseFiles(files);
    if (!parsed.items || !parsed.items.length) throw new Error("未识别到有效货物数据：CSV 需包含长 / 宽 / 高列，且至少有一件货物。");
    const c = parsed.container || readContainer();
    pending = { container: c, items: parsed.items, bundle: pack(c, parsed.items) };
    renderPending(pending);
  } catch (e) {
    modalError(e.message || "文件解析失败");
  } finally {
    $("modalLoading").hidden = true;
  }
}
function useCurrent() {
  const c = readContainer(), its = readItems().filter((x) => x.qty > 0);
  if (!its.length) { modalError("当前表格没有可计算的货物，请先填写件数或导入文件。"); return; }
  pending = { container: c, items: its.map((x) => ({ ...x })), bundle: pack(c, its) };
  renderPending(pending);
}
function applyPending() {
  if (!pending) return;
  items = pending.items.map((x) => ({ ...x }));
  writeContainer(pending.container);
  renderCargoRows();
  result = pending.bundle.result; colorMap = pending.bundle.colorMap;
  selected = -1; hovered = -1;
  $("overlay").classList.remove("show");
  paintResult(pending.container);
  closeModal();
}

$("runBtn").addEventListener("click", openModal);
$("closeModal").addEventListener("click", closeModal);
$("cancelModal").addEventListener("click", closeModal);
$("applyBtn").addEventListener("click", applyPending);
$("useCurrentBtn").addEventListener("click", useCurrent);
$("fileInput").addEventListener("change", (e) => handleFiles(e.target.files));
const dz = $("dropzone");
["dragenter", "dragover"].forEach((t) => dz.addEventListener(t, (e) => { e.preventDefault(); dz.classList.add("drag"); }));
["dragleave", "drop"].forEach((t) => dz.addEventListener(t, (e) => { e.preventDefault(); dz.classList.remove("drag"); }));
dz.addEventListener("drop", (e) => handleFiles(Array.from(e.dataTransfer.files)));
$("genModal").addEventListener("click", (e) => {
  if (e.target === $("genModal") || e.target.closest("#closeModal") || e.target.closest("#cancelModal")) closeModal();
});
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && $("genModal").classList.contains("show")) closeModal();
});

/* ---------- inline import ---------- */
function setImportStatus(id, html, isError = false) {
  const el = $(id);
  el.innerHTML = html;
  el.setAttribute("role", isError ? "alert" : "status");
}
const fileChip = (name) => `<span class="file-chip mono">${escapeAttr(name)}</span>`;
async function importInto(files, target) {
  if (!files || !files.length) return;
  const list = Array.from(files);
  const statusId = target === "container" ? "cImportStatus" : "gImportStatus";
  setImportStatus(statusId, `${fileChip(list[0].name)} <span>正在解析…</span>`);
  try {
    const parsed = await parseFiles(list);
    if (target === "container") {
      if (!parsed.container) throw new Error("未识别容器尺寸：CSV 需包含长 / 宽 / 高列");
      writeContainer(parsed.container);
      updateHints();
      setImportStatus(statusId, `${fileChip(list[0].name)} <span class="ok">已应用 ${parsed.container.w} × ${parsed.container.h} × ${parsed.container.d} cm</span>`);
    } else {
      if (!parsed.items || !parsed.items.length) throw new Error("未识别货物数据：CSV 需包含长 / 宽 / 高列");
      items = parsed.items.map((x) => ({ ...x }));
      renderCargoRows();
      const total = items.reduce((s, x) => s + x.qty, 0);
      setImportStatus(statusId, `${fileChip(list[0].name)} <span class="ok">已导入 ${items.length} 类 · ${total} 件</span>`);
    }
  } catch (e) {
    setImportStatus(statusId, `${fileChip(list[0].name)} <span class="err">${escapeAttr(e.message || "解析失败")}</span>`, true);
  }
}
function bindImport(inputId, btnId, target) {
  const input = $(inputId);
  $(btnId).addEventListener("click", () => input.click());
  input.addEventListener("change", (e) => {
    importInto(e.target.files, target);
    e.target.value = "";
  });
}
bindImport("cImportInput", "cImportBtn", "container");
bindImport("gImportInput", "gImportBtn", "cargo");

/* ---------- init ---------- */
let savedTheme = "light";
try { savedTheme = localStorage.getItem("cargodeck-theme") || "light"; } catch (_) { /* storage unavailable */ }
applyTheme(savedTheme);
renderCargoRows();
run();
