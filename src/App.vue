<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { invoke } from '@tauri-apps/api/core'
import ThreeViewer from './components/ThreeViewer.vue'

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

const theme = ref<'light' | 'dark'>('light')
const container = ref({ length: 130, width: 100, height: 120 })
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
const statColor = (code: string): string => colorMap.value.get(code) ?? '#6366f1'
const loadedCount = computed(() => result.value?.placements.length ?? 0)
const unplacedCount = computed(() => Math.max(0, totalPieces.value - loadedCount.value))
const utilization = computed(() => result.value?.utilizationPercent ?? 0)
const stackHeight = computed(() =>
  result.value
    ? Math.max(0, ...result.value.placements.map((p) => p.z + p.height))
    : 0,
)
const fmt = (n: number) => Math.round(n).toLocaleString('en-US')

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
  try {
    const data = await invoke<PackResult>('pack_from_data', {
      container: container.value,
      cargo: items.value,
    })
    result.value = data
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
  container.value = { length: 130, width: 100, height: 120 }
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
    importMessage.value = `已应用容器 ${container.value.length} × ${container.value.width} × ${container.value.height} cm`
  } catch (error) {
    importMessage.value = `导入失败：${error}`
  }
}

/* ---------- init ---------- */
onMounted(() => {
  let saved: string | null = null
  try { saved = localStorage.getItem('cargodeck-theme') } catch { /* noop */ }
  applyTheme(saved === 'dark' || saved === 'light' ? saved : 'light')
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
    <symbol id="i-sun" viewBox="0 0 24 24"><circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M4.9 4.9l1.4 1.4m11.4 11.4 1.4 1.4M2 12h2m16 0h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/></symbol>
    <symbol id="i-moon" viewBox="0 0 24 24"><path d="M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z"/></symbol>
  </svg>

  <div class="app">
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark">◈</div>
        <div><b>CargoDeck</b><small>3D 装柜工作台 · 本地计算</small></div>
      </div>
      <div class="top-actions">
        <button class="btn theme-btn" @click="toggleTheme" aria-label="切换深浅主题">
          <svg class="icon"><use :href="theme === 'dark' ? '#i-sun' : '#i-moon'" /></svg>
          <span>{{ theme === 'dark' ? '浅色' : '深色' }}</span>
        </button>
        <button class="btn" @click="loadExample"><svg class="icon"><use href="#i-refresh" /></svg>载入示例</button>
        <button class="btn primary" :disabled="running" @click="runPacking">
          <svg class="icon"><use href="#i-spark" /></svg>{{ running ? '计算中…' : '生成装箱方案' }}
        </button>
      </div>
    </header>

    <main class="workspace">
      <!-- LEFT -->
      <aside class="panel">
        <section class="card">
          <div class="card-head">
            <h2>容器尺寸</h2>
            <div class="head-actions">
              <span class="tag">CM</span>
              <button class="btn tiny" @click="containerFileInput?.click()" aria-label="导入容器尺寸文件" title="导入容器尺寸文件">
                <svg class="icon" style="width:12px;height:12px"><use href="#i-upload" /></svg>导入
              </button>
            </div>
          </div>
          <div class="card-body">
            <div class="dim-row">
              <label class="field"><span>长 Length</span><input v-model.number="container.length" type="number" min="1" /></label>
              <label class="field"><span>宽 Width</span><input v-model.number="container.width" type="number" min="1" /></label>
              <label class="field"><span>高 Height</span><input v-model.number="container.height" type="number" min="1" /></label>
            </div>
            <div class="hint-line">
              <svg class="icon" style="width:13px;height:13px"><use href="#i-box" /></svg>容积 <b>{{ fmt(volume) }}</b> cm³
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
            <div class="head-actions">
              <button class="btn tiny" @click="cargoFileInput?.click()" aria-label="导入货物清单文件" title="导入货物清单文件">
                <svg class="icon" style="width:12px;height:12px"><use href="#i-upload" /></svg>导入
              </button>
              <button class="btn tiny" @click="addItem"><svg class="icon" style="width:12px;height:12px"><use href="#i-plus" /></svg>添加</button>
            </div>
          </div>
          <div class="card-body import-body">
            <input ref="cargoFileInput" type="file" accept=".csv,.txt,text/csv" multiple hidden @change="importCargo(($event.target as HTMLInputElement).files); ($event.target as HTMLInputElement).value = ''" />
          </div>
          <div class="table-wrap">
            <table class="grid">
              <thead><tr><th>编码</th><th class="num">长</th><th class="num">宽</th><th class="num">高</th><th class="num">件数</th><th></th></tr></thead>
              <tbody>
                <tr v-for="(item, index) in items" :key="index">
                  <td class="code"><input v-model="item.code" aria-label="编码" /></td>
                  <td class="num"><input v-model.number="item.length" type="number" min="1" aria-label="长" /></td>
                  <td class="num"><input v-model.number="item.width" type="number" min="1" aria-label="宽" /></td>
                  <td class="num"><input v-model.number="item.height" type="number" min="1" aria-label="高" /></td>
                  <td class="num"><input v-model.number="item.qty" type="number" min="0" aria-label="件数" /></td>
                  <td><button class="btn icon-only" :disabled="items.length <= 1" @click="removeItem(index)" title="删除这一行" aria-label="删除"><svg class="icon" style="width:13px;height:13px"><use href="#i-trash" /></svg></button></td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="card-foot"><span>{{ items.length }} 类 · {{ totalPieces }} 件</span><span class="mono">输入即时修改</span></div>
        </section>
      </aside>

      <!-- RIGHT -->
      <section class="panel">
        <div class="metrics">
          <div class="metric"><small>装入件数</small><b>{{ loadedCount }}<small> / {{ totalPieces }}</small></b></div>
          <div class="metric"><small>体积利用率</small><b>{{ utilization.toFixed(1) }}<small>%</small></b></div>
          <div class="metric" :class="{ warn: unplacedCount > 0 }"><small>未装入</small><b>{{ unplacedCount }}<small> 件</small></b></div>
          <div class="metric"><small>装载高度</small><b>{{ fmt(stackHeight) }}<small> cm</small></b></div>
        </div>

        <section class="card stage-card">
          <div class="card-head">
            <h2><svg class="icon" style="width:13px;height:13px;vertical-align:-2px;margin-right:5px"><use href="#i-layers" /></svg>装箱结果</h2>
            <div class="legend">
              <span v-for="stat in stats" :key="stat.code"><i class="dot" :style="{ background: stat.color }" />{{ stat.code }}</span>
            </div>
          </div>
          <div class="stage">
            <ThreeViewer ref="viewerRef" @loaded="onViewerLoaded" @selected="onSelected" @hovered="onHovered" />
            <div class="corner tl">3D VIEW · X × Y × Z</div>
            <div class="corner br mono">{{ result ? `容器 ${result.containerLength} × ${result.containerWidth} × ${result.containerHeight} cm` : '—' }}</div>
            <div class="view-chip"><i></i><span>{{ result ? `已装入 ${loadedCount} / ${totalPieces}` : '等待生成' }}</span></div>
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

        <section class="card detail-card">
          <div class="card-head"><h2>摆放明细</h2><span class="sub muted mono">{{ result ? `${result.placements.length} 条摆放记录` : '—' }}</span></div>
          <div class="table-wrap">
            <table class="grid">
              <thead><tr><th class="num">#</th><th>编码</th><th class="num">X</th><th class="num">Y</th><th class="num">Z</th><th class="num">摆放尺寸 (长×宽×高)</th></tr></thead>
              <tbody>
                <tr v-for="(p, index) in result?.placements ?? []" :key="p.no" :class="{ active: selected?.no === p.no }">
                  <td class="num muted">{{ index + 1 }}</td>
                  <td><i class="dot" :style="{ background: statColor(p.cargoCode) }" />{{ p.cargoCode }}</td>
                  <td class="num">{{ fmt(p.x) }}</td><td class="num">{{ fmt(p.y) }}</td><td class="num">{{ fmt(p.z) }}</td>
                  <td class="num">{{ fmt(p.length) }} × {{ fmt(p.width) }} × {{ fmt(p.height) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </section>
    </main>
  </div>
</template>

<style scoped>
.load-status {
  position: absolute; left: 12px; top: 30px; z-index: 6;
  padding: 4px 9px; border-radius: 5px; font-size: 11px;
  color: var(--ok); background: var(--surface); border: 1px solid var(--line);
  box-shadow: var(--sh-1); pointer-events: none;
}
.load-status.is-error { color: var(--danger); }
</style>
