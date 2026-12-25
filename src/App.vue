<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { invoke } from '@tauri-apps/api/core'
import ThreeViewer from './components/ThreeViewer.vue'
import { DEFAULT_VEHICLE_ID, VEHICLES, findVehicle } from './config/vehicles'

/* ---------- types ---------- */
interface CargoItem {
  code: string
  length: number
  width: number
  height: number
  qty: number
}

interface Placement {
  no: number
  cargoCode: string
  x: number
  y: number
  z: number
  length: number
  width: number
  height: number
}

interface PackResult {
  containerCode: string
  containerLength: number
  containerWidth: number
  containerHeight: number
  utilizationPercent: number
  placements: Placement[]
  sourcePath: string
}

interface CargoStat {
  code: string
  count: number
  color: string
}

/* ---------- state ---------- */
const DEFAULT_ITEMS: CargoItem[] = [
  { code: 'CO1', length: 60, width: 40, height: 30, qty: 6 },
  { code: 'CO2', length: 50, width: 40, height: 40, qty: 5 },
  { code: 'CO3', length: 40, width: 30, height: 30, qty: 6 },
  { code: 'CO4', length: 30, width: 30, height: 20, qty: 6 },
  { code: 'CO5', length: 25, width: 20, height: 20, qty: 6 },
]

const theme = ref<'light' | 'dark'>('dark')
const selectedVehicleId = ref(DEFAULT_VEHICLE_ID)
const container = ref({ ...findVehicle(DEFAULT_VEHICLE_ID)!.inner })
const items = ref<CargoItem[]>(DEFAULT_ITEMS.map((x) => ({ ...x })))
const result = ref<PackResult | null>(null)
const stats = ref<CargoStat[]>([])
const hovered = ref<Placement | null>(null)
const selected = ref<Placement | null>(null)
const running = ref(false)
const overlay = ref<'empty' | 'loading' | 'error' | 'idle'>('empty')
const overlayTitle = ref('还没有装箱结果')
const overlayText = ref('在左侧填写容器与货物，点击「生成装箱方案」开始计算。')
const statusMessage = ref('')
const elapsedMs = ref(0)
const activeView = ref<string>('')
const stageScope = ref<'vehicle' | 'container'>('vehicle')

const viewerRef = ref<InstanceType<typeof ThreeViewer> | null>(null)
const cargoFileInput = ref<HTMLInputElement | null>(null)
const containerFileInput = ref<HTMLInputElement | null>(null)
const importMessage = ref('')

/* ---------- derived ---------- */
const volume = computed(() =>
  container.value.length * container.value.width * container.value.height,
)
const totalPieces = computed(() =>
  items.value.reduce((sum, item) => sum + Math.max(0, Math.floor(item.qty || 0)), 0),
)
const colorMap = computed(() => new Map(stats.value.map((s) => [s.code, s.color])))
const statColor = (code: string): string => colorMap.value.get(code) ?? '#f59e0b'
const loadedCount = computed(() => result.value?.placements.length ?? 0)
const unplacedCount = computed(() => Math.max(0, totalPieces.value - loadedCount.value))
const utilization = computed(() => result.value?.utilizationPercent ?? 0)
const fulfillment = computed(() =>
  totalPieces.value > 0 ? (loadedCount.value / totalPieces.value) * 100 : 0,
)
const stackHeight = computed(() =>
  result.value
    ? Math.max(0, ...result.value.placements.map((p) => p.z + p.height))
    : 0,
)
const stackPct = computed(() =>
  result.value && result.value.containerHeight > 0
    ? Math.round((stackHeight.value / result.value.containerHeight) * 100)
    : 0,
)
const fmt = (n: number) => Math.round(n).toLocaleString('en-US')

/** 体积加权水平重心相对容器中心的偏移（0% = 居中） */
const cogShift = computed(() => {
  const r = result.value
  if (!r || !r.placements.length) return 0
  let mass = 0, cx = 0, cy = 0
  for (const p of r.placements) {
    const v = p.length * p.width * p.height
    mass += v
    cx += (p.x + p.length / 2) * v
    cy += (p.y + p.width / 2) * v
  }
  cx /= mass; cy /= mass
  const dx = (cx - r.containerLength / 2) / (r.containerLength / 2)
  const dy = (cy - r.containerWidth / 2) / (r.containerWidth / 2)
  return Math.round(Math.hypot(dx, dy) * 100)
})

/** 边界越界件数 */
const boundsViolations = computed(() => {
  const r = result.value
  if (!r) return 0
  const eps = 0.01
  return r.placements.filter((p) =>
    p.x < -eps || p.y < -eps || p.z < -eps ||
    p.x + p.length > r.containerLength + eps ||
    p.y + p.width > r.containerWidth + eps ||
    p.z + p.height > r.containerHeight + eps,
  ).length
})

/** 货物两两 AABB 重叠数 */
const overlapCount = computed(() => {
  const ps = result.value?.placements ?? []
  const eps = 0.01
  let n = 0
  for (let i = 0; i < ps.length; i++) {
    for (let j = i + 1; j < ps.length; j++) {
      const a = ps[i], b = ps[j]
      const sep =
        a.x + a.length <= b.x + eps || b.x + b.length <= a.x + eps ||
        a.y + a.width <= b.y + eps || b.y + b.width <= a.y + eps ||
        a.z + a.height <= b.z + eps || b.z + b.height <= a.z + eps
      if (!sep) n++
    }
  }
  return n
})

/** 装载体检项 */
const checks = computed(() => {
  if (!result.value) return []
  return [
    { name: '边界合规', ok: boundsViolations.value === 0, desc: boundsViolations.value === 0 ? '全部在容器内' : `${boundsViolations.value} 件越界` },
    { name: '无重叠', ok: overlapCount.value === 0, desc: overlapCount.value === 0 ? '0 处重叠' : `${overlapCount.value} 处重叠` },
    { name: '重心稳定', ok: cogShift.value <= 35, desc: `水平偏移 ${cogShift.value}%` },
    { name: '装载完整', ok: unplacedCount.value === 0, desc: unplacedCount.value === 0 ? '全部装入' : `剩余 ${unplacedCount.value} 件` },
  ]
})

/** 按货物类别的体积占比（装载分析） */
const categoryStats = computed(() => {
  const map = new Map<string, { count: number; vol: number }>()
  for (const p of result.value?.placements ?? []) {
    const s = map.get(p.cargoCode) ?? { count: 0, vol: 0 }
    s.count++
    s.vol += p.length * p.width * p.height
    map.set(p.cargoCode, s)
  }
  const totalVol = [...map.values()].reduce((a, s) => a + s.vol, 0) || 1
  return [...map.entries()]
    .map(([code, s]) => ({ code, count: s.count, pct: (s.vol / totalVol) * 100, color: statColor(code) }))
    .sort((a, b) => b.pct - a.pct)
})

/** 高度剖面：按 10 层统计件数 */
const profileBars = computed(() => {
  const r = result.value
  if (!r || !r.placements.length) return []
  const bins = 10
  const counts = new Array<number>(bins).fill(0)
  for (const p of r.placements) {
    const idx = Math.min(bins - 1, Math.max(0, Math.floor(((p.z + p.height / 2) / r.containerHeight) * bins)))
    counts[idx]++
  }
  const max = Math.max(...counts, 1)
  return counts.map((n, i) => ({ level: i + 1, count: n, height: (n / max) * 100 }))
})

/* ---------- theme ---------- */
function applyTheme(next: 'light' | 'dark'): void {
  theme.value = next
  document.documentElement.dataset.theme = next
  try { localStorage.setItem('cargodeck-theme', next) } catch { /* storage unavailable */ }
}

function toggleTheme(): void {
  applyTheme(theme.value === 'dark' ? 'light' : 'dark')
}

/* ---------- actions ---------- */
const selectedVehicle = computed(() => findVehicle(selectedVehicleId.value) ?? null)

function onVehicleChange(): void {
  const v = selectedVehicle.value
  viewerRef.value?.setVehicle(v)
  if (!v) {
    importMessage.value = '自定义容器：可手填尺寸或导入 Container.csv'
    return
  }
  container.value = { ...v.inner }
  importMessage.value = `已选 ${v.name} · 货厢内净 ${v.inner.length} × ${v.inner.width} × ${v.inner.height} cm`
}

function onContainerManualChange(): void {
  if (selectedVehicleId.value !== 'CUSTOM') {
    selectedVehicleId.value = 'CUSTOM'
    viewerRef.value?.setVehicle(null)
  }
}

function addItem(): void {
  items.value.push({
    code: `CO${String(items.value.length + 1).padStart(2, '0')}`,
    length: 40, width: 30, height: 20, qty: 5,
  })
}

function removeItem(index: number): void {
  if (items.value.length <= 1) return
  items.value.splice(index, 1)
}

async function runPacking(): Promise<void> {
  if (running.value) return
  running.value = true
  overlay.value = 'loading'
  overlayTitle.value = '正在计算装箱方案'
  overlayText.value = '调用本地装箱引擎 · 大件优先 · 6 向旋转'
  statusMessage.value = ''
  const t0 = performance.now()
  try {
    const data = await invoke<PackResult>('pack_from_data', {
      container: container.value,
      cargo: items.value,
    })
    result.value = data
    elapsedMs.value = performance.now() - t0
    await viewerRef.value?.reload(data.sourcePath)
    overlay.value = 'idle'
    statusMessage.value =
      `已装入 ${loadedCount.value} / ${totalPieces.value} 件 · 利用率 ${utilization.value.toFixed(1)}%`
  } catch (error) {
    overlay.value = 'error'
    overlayTitle.value = '计算失败'
    overlayText.value = String(error)
    statusMessage.value = `装箱失败：${error}`
  } finally {
    running.value = false
  }
}

function loadExample(): void {
  items.value = DEFAULT_ITEMS.map((x) => ({ ...x }))
  if (selectedVehicle.value) container.value = { ...selectedVehicle.value.inner }
  void runPacking()
}

function onViewerLoaded(info: { stats: CargoStat[] }): void {
  stats.value = info.stats
}

function onHovered(box: Placement | null): void {
  hovered.value = box
}

function onSelected(box: Placement | null): void {
  selected.value = box
}

function setView(preset: 'iso' | 'top' | 'front' | 'side' | 'cabin' | 'reset'): void {
  activeView.value = preset
  viewerRef.value?.setView(preset)
}

function setStageScope(scope: 'vehicle' | 'container'): void {
  stageScope.value = scope
  viewerRef.value?.setStageScope(scope)
}

const RESULT_HEADER =
  'No,ContainerCode,ContainerLength,ContainerWidth,ContainerHeight,UtilizationPercent,CargoCode,X,Y,Z,Length,Width,Height'

function csvCell(value: string | number): string {
  const s = String(value)
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}

/** 导出与 outexample/result.csv 同口径的装箱结果 */
function exportResultCsv(): void {
  const r = result.value
  if (!r) return
  const lines = [RESULT_HEADER]
  for (const p of r.placements) {
    lines.push([
      p.no, r.containerCode, r.containerLength, r.containerWidth, r.containerHeight,
      r.utilizationPercent.toFixed(2), p.cargoCode, p.x, p.y, p.z, p.length, p.width, p.height,
    ].map(csvCell).join(','))
  }
  const blob = new Blob(['\uFEFF', lines.join('\r\n'), '\r\n'], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'result.csv'
  a.click()
  URL.revokeObjectURL(url)
}

/* ---------- CSV import ---------- */
const KEYS: Record<string, string[]> = {
  code: ['code', '编码', '编号', '货号', 'sku', 'item', '名称', 'name', 'no'],
  length: ['length', '长', '长度', 'dim1', 'l'],
  width: ['width', '宽', '宽度', 'dim2', 'w'],
  height: ['height', '高', '高度', 'dim3', 'h'],
  qty: ['count', 'qty', 'quantity', '数量', '件数', 'pcs', 'num'],
}

function colIndex(headers: string[], key: string): number {
  const hs = headers.map((h) => h.toLowerCase().replace(/[\s_\-()（）]/g, '').replace(/cm$/, ''))
  const ks = KEYS[key]
  let i = hs.findIndex((h) => ks.some((k) => h === k))
  if (i < 0) i = hs.findIndex((h) => ks.some((k) => h.includes(k)))
  return i
}

function splitDelimited(text: string, delim: string): string[][] {
  const rows: string[][] = []
  let row: string[] = [], field = '', quoted = false
  for (let i = 0; i < text.length; i++) {
    const ch = text[i]
    if (quoted) {
      if (ch === '"' && text[i + 1] === '"') { field += '"'; i++ }
      else if (ch === '"') quoted = false
      else field += ch
    } else if (ch === '"') quoted = true
    else if (ch === delim) { row.push(field.trim()); field = '' }
    else if (ch === '\n') { row.push(field.trim()); if (row.some(Boolean)) rows.push(row); row = []; field = '' }
    else if (ch !== '\r') field += ch
  }
  row.push(field.trim())
  if (row.some(Boolean)) rows.push(row)
  return rows
}

function parseTable(text: string): string[][] {
  const lines = text.replace(/^\uFEFF/, '').split(/\r?\n/).filter((l) => l.trim())
  if (!lines.length) return []
  const delim = lines[0].includes(';') && !lines[0].includes(',') ? ';' : ','
  return splitDelimited(lines.join('\n'), delim)
}

async function importCargo(files: FileList | null): Promise<void> {
  if (!files?.length) return
  try {
    const parsed: CargoItem[] = []
    for (const file of Array.from(files)) {
      const rows = parseTable(await file.text())
      if (rows.length < 2) continue
      const idx = {
        code: colIndex(rows[0], 'code'), length: colIndex(rows[0], 'length'),
        width: colIndex(rows[0], 'width'), height: colIndex(rows[0], 'height'),
        qty: colIndex(rows[0], 'qty'),
      }
      for (const row of rows.slice(1)) {
        const num = (i: number) => Math.max(0, Number(row[i]) || 0)
        parsed.push({
          code: idx.code >= 0 ? row[idx.code] || '—' : '—',
          length: Math.max(1, num(idx.length)), width: Math.max(1, num(idx.width)),
          height: Math.max(1, num(idx.height)), qty: Math.floor(num(idx.qty)),
        })
      }
    }
    if (parsed.length) {
      items.value = parsed
      importMessage.value = `已导入 ${parsed.length} 类货物`
    } else {
      importMessage.value = '未解析到货物数据'
    }
  } catch (error) {
    importMessage.value = `导入失败：${error}`
  }
}

async function importContainer(files: FileList | null): Promise<void> {
  if (!files?.length) return
  try {
    const rows = parseTable(await files[0].text())
    if (rows.length < 2) throw new Error('文件没有数据行')
    const idx = {
      length: colIndex(rows[0], 'length'), width: colIndex(rows[0], 'width'),
      height: colIndex(rows[0], 'height'),
    }
    const row = rows[1]
    const num = (i: number) => Math.max(1, Number(row[i]) || 1)
    container.value = {
      length: num(idx.length), width: num(idx.width), height: num(idx.height),
    }
    selectedVehicleId.value = 'CUSTOM'
    viewerRef.value?.setVehicle(null)
    importMessage.value = `已应用容器 ${container.value.length} × ${container.value.width} × ${container.value.height} cm`
  } catch (error) {
    importMessage.value = `导入失败：${error}`
  }
}

/* ---------- init ---------- */
onMounted(() => {
  let saved: string | null = null
  try { saved = localStorage.getItem('cargodeck-theme') } catch { /* noop */ }
  applyTheme(saved === 'dark' || saved === 'light' ? saved : 'dark')
  viewerRef.value?.setVehicle(selectedVehicle.value)
})
</script>

<template>
  <svg class="sprite" aria-hidden="true" xmlns="http://www.w3.org/2000/svg">
    <symbol id="i-box" viewBox="0 0 24 24"><path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"/><path d="m3.3 7 8.7 5 8.7-5M12 22V12"/></symbol>
    <symbol id="i-spark" viewBox="0 0 24 24"><path d="M12 2v4M12 18v4M4.9 4.9l2.8 2.8M16.3 16.3l2.8 2.8M2 12h4M18 12h4M4.9 19.1l2.8-2.8M16.3 7.7l2.8-2.8"/><circle cx="12" cy="12" r="3"/></symbol>
    <symbol id="i-plus" viewBox="0 0 24 24"><path d="M12 5v14M5 12h14"/></symbol>
    <symbol id="i-trash" viewBox="0 0 24 24"><path d="M3 6h18M8 6V4h8v2M19 6l-1 15H6L5 6M10 11v6M14 11v6"/></symbol>
    <symbol id="i-refresh" viewBox="0 0 24 24"><path d="M21 2v6h-6M3 12a9 9 0 0 1 15-6.7L21 8M3 22v-6h6M21 12a9 9 0 0 1-15 6.7L3 16"/></symbol>
    <symbol id="i-layers" viewBox="0 0 24 24"><path d="m12 2 9 5-9 5-9-5 9-5zM3 12l9 5 9-5M3 17l9 5 9-5"/></symbol>
    <symbol id="i-upload" viewBox="0 0 24 24"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M12 16V4m-5 5 5-5 5 5"/></symbol>
    <symbol id="i-download" viewBox="0 0 24 24"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M12 4v12m-5-5 5 5 5-5"/></symbol>
    <symbol id="i-sun" viewBox="0 0 24 24"><circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M4.9 4.9l1.4 1.4m11.4 11.4 1.4 1.4M2 12h2m16 0h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/></symbol>
    <symbol id="i-moon" viewBox="0 0 24 24"><path d="M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z"/></symbol>
  </svg>

  <div class="app">
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark">C</div>
        <div><b>CARGO DECK</b><small>3D 装柜工作台 · 智能配载引擎</small></div>
      </div>
      <div class="top-meta">
        <span class="top-tag accent">TASK-001</span>
        <span class="top-tag mono">容器 {{ container.length }}×{{ container.width }}×{{ container.height }} cm</span>
        <span class="top-tag"><span class="live"></span>LOCAL ENGINE</span>
      </div>
      <div class="top-actions">
        <button class="btn theme-btn" @click="toggleTheme" aria-label="切换深浅主题">
          <svg class="icon"><use :href="theme === 'dark' ? '#i-sun' : '#i-moon'" /></svg>
          <span>{{ theme === 'dark' ? '浅色' : '深色' }}</span>
        </button>
        <button class="btn" @click="loadExample"><svg class="icon"><use href="#i-refresh" /></svg>载入示例</button>
        <button class="btn" :disabled="!result" @click="exportResultCsv"><svg class="icon"><use href="#i-download" /></svg>导出 result.csv</button>
        <button class="btn primary" :disabled="running" @click="runPacking">
          <svg class="icon"><use href="#i-spark" /></svg>{{ running ? '计算中…' : '生成装箱方案' }}
        </button>
      </div>
    </header>

    <div class="kpi-strip">
      <div class="kpi">
        <span class="kpi-label">容积利用率 <em>VOLUME UTIL</em></span>
        <span class="kpi-val">{{ utilization.toFixed(1) }}<small>%</small></span>
        <span class="kpi-sub">已装 {{ loadedCount }} 件</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">装载完成度 <em>FULFILLMENT</em></span>
        <span class="kpi-val">{{ fulfillment.toFixed(1) }}<small>%</small></span>
        <span class="kpi-sub">{{ loadedCount }} / {{ totalPieces }} 件</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">重心偏移 <em>COG SHIFT</em></span>
        <span class="kpi-val">{{ cogShift }}<small>%</small></span>
        <span class="kpi-sub">水平偏移 · 相对容器中心</span>
      </div>
      <div class="kpi" :class="result && unplacedCount === 0 && boundsViolations === 0 && overlapCount === 0 ? 'ok' : result ? 'warn' : ''">
        <span class="kpi-label">约束状态 <em>CONSTRAINT</em></span>
        <span class="kpi-val txt">{{ !result ? '待计算' : unplacedCount === 0 && boundsViolations === 0 && overlapCount === 0 ? '合规' : '待复核' }}</span>
        <span class="kpi-sub">越界 {{ boundsViolations }} · 重叠 {{ overlapCount }}</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">最大堆高 <em>STACK HEIGHT</em></span>
        <span class="kpi-val">{{ fmt(stackHeight) }}<small>cm</small></span>
        <span class="kpi-sub">占容器高 {{ stackPct }}%</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">计算耗时 <em>ELAPSED</em></span>
        <span class="kpi-val">{{ elapsedMs ? (elapsedMs / 1000).toFixed(2) : '—' }}<small>s</small></span>
        <span class="kpi-sub">本地引擎 · 单次求解</span>
      </div>
    </div>

    <main class="workspace">
      <!-- LEFT -->
      <aside class="panel">
        <section class="card">
          <div class="card-head">
            <h2>容器尺寸</h2>
            <span class="en">CONTAINER · CM</span>
            <div class="head-actions">
              <button class="btn tiny" @click="containerFileInput?.click()" aria-label="导入容器尺寸文件" title="导入容器尺寸文件">
                <svg class="icon" style="width:11px;height:11px"><use href="#i-upload" /></svg>导入
              </button>
            </div>
          </div>
          <div class="card-body">
            <div class="vehicle-row">
              <label class="vehicle-label" for="vehicleSelect">车型</label>
              <select id="vehicleSelect" v-model="selectedVehicleId" class="vehicle-select" @change="onVehicleChange">
                <option v-for="v in VEHICLES" :key="v.id" :value="v.id">{{ v.name }} · {{ v.inner.length }}×{{ v.inner.width }}×{{ v.inner.height }}</option>
                <option value="CUSTOM">自定义容器</option>
              </select>
            </div>
            <div class="dim-row">
              <label class="field"><span>长 L</span><input v-model.number="container.length" type="number" min="1" @input="onContainerManualChange" /></label>
              <label class="field"><span>宽 W</span><input v-model.number="container.width" type="number" min="1" @input="onContainerManualChange" /></label>
              <label class="field"><span>高 H</span><input v-model.number="container.height" type="number" min="1" @input="onContainerManualChange" /></label>
            </div>
            <div class="hint-line">
              <svg class="icon" style="width:12px;height:12px"><use href="#i-box" /></svg>容积 <b>{{ fmt(volume) }}</b> cm³
            </div>
            <input ref="containerFileInput" type="file" accept=".csv,.txt,text/csv" hidden @change="importContainer(($event.target as HTMLInputElement).files); ($event.target as HTMLInputElement).value = ''" />
            <div class="import-status" role="status" aria-live="polite">
              <span v-if="importMessage" class="ok">{{ importMessage }}</span>
              <span v-else class="muted">支持 Container.csv（长 / 宽 / 高）</span>
            </div>
          </div>
        </section>

        <section class="card grow">
          <div class="card-head">
            <h2>货物清单</h2>
            <span class="en">MANIFEST</span>
            <div class="head-actions">
              <button class="btn tiny" @click="cargoFileInput?.click()" aria-label="导入货物清单文件" title="导入货物清单文件">
                <svg class="icon" style="width:11px;height:11px"><use href="#i-upload" /></svg>导入
              </button>
              <button class="btn tiny" @click="addItem"><svg class="icon" style="width:11px;height:11px"><use href="#i-plus" /></svg>添加</button>
            </div>
          </div>
          <input ref="cargoFileInput" type="file" accept=".csv,.txt,text/csv" multiple hidden @change="importCargo(($event.target as HTMLInputElement).files); ($event.target as HTMLInputElement).value = ''" />
          <div class="table-wrap">
            <table class="grid fixed manifest-table">
              <thead><tr><th>编码</th><th class="num">长</th><th class="num">宽</th><th class="num">高</th><th class="num">件数</th><th></th></tr></thead>
              <tbody>
                <tr v-for="(item, index) in items" :key="index">
                  <td class="code"><input v-model="item.code" aria-label="编码" /></td>
                  <td class="num"><input v-model.number="item.length" type="number" min="1" aria-label="长" /></td>
                  <td class="num"><input v-model.number="item.width" type="number" min="1" aria-label="宽" /></td>
                  <td class="num"><input v-model.number="item.height" type="number" min="1" aria-label="高" /></td>
                  <td class="num"><input v-model.number="item.qty" type="number" min="0" aria-label="件数" /></td>
                  <td><button class="btn icon-only" :disabled="items.length <= 1" @click="removeItem(index)" title="删除这一行" aria-label="删除"><svg class="icon" style="width:12px;height:12px"><use href="#i-trash" /></svg></button></td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="card-foot"><span>{{ items.length }} 类 · {{ totalPieces }} 件</span><span class="mono">输入即时修改</span></div>
        </section>

        <section class="card">
          <div class="card-head"><h2>装载策略</h2><span class="en">STRATEGY</span></div>
          <div class="card-body">
            <div class="strategy-grid">
              <div class="strategy-cell"><small>SORT</small><b>大件优先</b></div>
              <div class="strategy-cell"><small>ROTATION</small><b>6 向旋转</b></div>
              <div class="strategy-cell"><small>CONSTRAINT</small><b>无重叠 · 边界内</b></div>
              <div class="strategy-cell"><small>CONTAINER</small><b>自动择优</b></div>
            </div>
          </div>
        </section>
      </aside>

      <!-- CENTER -->
      <section class="panel">
        <section class="card stage-card">
          <div class="card-head">
            <h2>3D 装箱视图</h2>
            <span class="en">3D VIEWPORT</span>
            <div class="legend">
              <span v-for="stat in stats" :key="stat.code"><i class="dot" :style="{ background: stat.color }" />{{ stat.code }}</span>
            </div>
          </div>
          <div class="stage">
            <ThreeViewer ref="viewerRef" @loaded="onViewerLoaded" @selected="onSelected" @hovered="onHovered" />
            <div class="corner tl">3D VIEW · X × Y × Z</div>
            <div class="controls-hint">左键旋转 · 滚轮缩放 · 右键平移</div>
            <div class="corner br mono">{{ result ? `容器 ${result.containerLength} × ${result.containerWidth} × ${result.containerHeight} cm` : '—' }}</div>
            <div class="view-chip"><i></i><span>{{ result ? `已装入 ${loadedCount} / ${totalPieces}` : '等待生成' }}</span></div>
            <div class="view-tools" role="toolbar" aria-label="舞台控制">
              <div class="hud-id">
                <b>{{ selectedVehicle?.code ?? 'CUSTOM' }}</b>
                <span>{{ selectedVehicle?.name ?? '自定义容器' }}</span>
              </div>
              <span class="tb-sep"></span>
              <div class="hud-views">
                <button :class="{ on: activeView === 'iso' }" @click="setView('iso')">等轴测</button>
                <button :class="{ on: activeView === 'top' }" @click="setView('top')">俯视</button>
                <button :class="{ on: activeView === 'front' }" @click="setView('front')">正视</button>
                <button :class="{ on: activeView === 'side' }" @click="setView('side')">侧视</button>
                <button :class="{ on: activeView === 'cabin' }" @click="setView('cabin')">尾门</button>
                <button @click="setView('reset')">复位</button>
              </div>
              <template v-if="selectedVehicle">
                <span class="tb-sep"></span>
                <div class="hud-views" role="group" aria-label="显示范围">
                  <button :class="{ on: stageScope === 'vehicle' }" @click="setStageScope('vehicle')">整车</button>
                  <button :class="{ on: stageScope === 'container' }" @click="setStageScope('container')">仅货厢</button>
                </div>
              </template>
              <span class="tb-sep"></span>
              <div class="hud-progress">
                <span class="mono">{{ fulfillment.toFixed(0) }}%</span>
                <div class="stage-progress"><i :style="{ width: `${Math.min(100, fulfillment)}%` }"></i></div>
              </div>
            </div>
            <div v-if="statusMessage" class="load-status" :class="{ 'is-error': overlay === 'error' }">{{ statusMessage }}</div>
            <div class="stage-overlay" :class="{ show: overlay !== 'idle' }">
              <div class="overlay-inner">
                <div v-if="overlay === 'loading'" class="spinner"></div>
                <div class="big">{{ overlayTitle }}</div>
                <p>{{ overlayText }}</p>
              </div>
            </div>
          </div>
        </section>
      </section>

      <!-- RIGHT -->
      <aside class="panel">
        <section class="card">
          <div class="card-head"><h2>装载分析</h2><span class="en">VOLUME SHARE</span></div>
          <div class="analysis-body">
            <template v-if="categoryStats.length">
              <div v-for="c in categoryStats" :key="c.code" class="bar-row">
                <span class="k"><i class="dot" :style="{ background: c.color }" />{{ c.code }}</span>
                <span class="bar-track"><i :style="{ width: `${c.pct}%`, background: c.color }"></i></span>
                <span class="v">{{ c.pct.toFixed(0) }}% · {{ c.count }}件</span>
              </div>
            </template>
            <span v-else class="muted" style="font-size:10px">生成方案后显示各类货物体积占比</span>
          </div>
        </section>

        <section class="card">
          <div class="card-head"><h2>高度剖面</h2><span class="en">HEIGHT PROFILE</span></div>
          <div class="profile-body">
            <template v-if="profileBars.length">
              <div class="profile-bars">
                <div v-for="b in profileBars" :key="b.level" class="profile-bar"
                  :style="{ height: `${Math.max(3, b.height)}%` }" :title="`第 ${b.level} 层 · ${b.count} 件`"></div>
              </div>
              <div class="profile-axis"><span>底 0</span><span>{{ container.height }} cm 顶</span></div>
            </template>
            <span v-else class="muted" style="font-size:10px">生成方案后显示各高度层的件数分布</span>
          </div>
        </section>

        <section class="card">
          <div class="card-head">
            <h2>装载体检</h2><span class="en">INTEGRITY</span>
            <span v-if="result" class="tag">{{ checks.every((c) => c.ok) ? '通过' : '复核' }}</span>
          </div>
          <div class="check-body">
            <template v-if="checks.length">
              <div v-for="c in checks" :key="c.name" class="check-row" :class="{ bad: !c.ok }">
                <span class="st">{{ c.ok ? 'PASS' : 'WARN' }}</span>
                <span>{{ c.name }}</span>
                <span class="desc">{{ c.desc }}</span>
              </div>
            </template>
            <span v-else class="muted" style="font-size:10px">生成方案后进行几何约束自检</span>
          </div>
        </section>

        <section class="card grow detail-card">
          <div class="card-head"><h2>摆放明细</h2><span class="en">PLACEMENTS</span><span class="sub muted mono">{{ result ? `${result.placements.length} 条` : '—' }}</span></div>
          <div class="table-wrap">
            <table class="grid fixed placements-table">
              <thead><tr><th class="num">#</th><th>编码</th><th class="num">X</th><th class="num">Y</th><th class="num">Z</th><th class="num">尺寸</th></tr></thead>
              <tbody>
                <tr v-for="(p, index) in result?.placements ?? []" :key="p.no" :class="{ active: selected?.no === p.no }">
                  <td class="num muted">{{ index + 1 }}</td>
                  <td><i class="dot" :style="{ background: statColor(p.cargoCode) }" />{{ p.cargoCode }}</td>
                  <td class="num">{{ fmt(p.x) }}</td><td class="num">{{ fmt(p.y) }}</td><td class="num">{{ fmt(p.z) }}</td>
                  <td class="num">{{ fmt(p.length) }}×{{ fmt(p.width) }}×{{ fmt(p.height) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </aside>
    </main>
  </div>
</template>

<style scoped>
.load-status {
  position: absolute; left: 10px; top: 26px; z-index: 6;
  padding: 3px 7px; font-size: 10px;
  color: var(--ok); background: var(--surface); border: 1px solid var(--line-2);
  pointer-events: none;
}
.load-status.is-error { color: var(--danger); }
.vehicle-row { display: flex; align-items: center; gap: 6px; margin-bottom: 8px; }
.vehicle-label { font: 9px var(--mono); color: var(--ink-3); letter-spacing: .4px; text-transform: uppercase; flex: none; }
.vehicle-select {
  flex: 1; min-width: 0; height: 28px; padding: 0 6px;
  border: 1px solid var(--line-2); border-radius: var(--r-sm);
  background: var(--surface-2); color: var(--ink-1);
  font: 11px var(--mono); outline: none; cursor: pointer;
}
.vehicle-select:focus, .vehicle-select:hover { border-color: var(--accent); }
</style>
