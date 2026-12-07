<script setup lang="ts">
import { ref } from 'vue'
import { invoke } from '@tauri-apps/api/core'
import { open } from '@tauri-apps/plugin-dialog'
import ThreeViewer from './components/ThreeViewer.vue'

interface LoadStatus {
  ok: boolean
  message: string
}

interface PackingRunResult {
  resultPath: string
  removedPath: string | null
  stdout: string
  stderr: string
}

const viewerRef = ref<InstanceType<typeof ThreeViewer> | null>(null)
const reloading = ref(false)
const loadStatus = ref<LoadStatus | null>(null)

/** 选输入目录 → 运行装箱 jar → 读输出目录的 result.csv → ThreeViewer 渲染 */
async function handleRunPacking(): Promise<void> {
  if (reloading.value) return
  const reload = viewerRef.value?.reload
  if (!reload) return

  let dir: string | null
  try {
    dir = await open({
      multiple: false,
      directory: true,
      title: '选择输入目录（含 Container.csv 与 CargoOrder.csv）',
    })
  } catch (error) {
    loadStatus.value = {
      ok: false,
      message: `打开目录对话框失败：${error}（网页调试模式不支持，请用 npm run tauri dev）`,
    }
    return
  }
  if (!dir) return // 用户取消

  reloading.value = true
  loadStatus.value = null
  try {
    const run = await invoke<PackingRunResult>('run_packing', { inputDir: dir })
    const status = await reload(run.resultPath)
    if (!status.ok) {
      loadStatus.value = status
    } else {
      loadStatus.value = {
        ok: true,
        message: `装箱完成：${status.message}` +
          (run.removedPath ? '；有移出项，详见 packing-removed.csv' : ''),
      }
    }
  } catch (error) {
    loadStatus.value = { ok: false, message: `装箱失败：${error}` }
  } finally {
    reloading.value = false
  }
}

interface CargoStat {
  code: string
  count: number
  color: string
}

interface LoadedInfo {
  containerCode: string
  utilizationPercent: number
  total: number
  stats: CargoStat[]
}

interface SelectedBox {
  no: number
  cargoCode: string
  x: number
  y: number
  z: number
  length: number
  width: number
  height: number
}

const loaded = ref<LoadedInfo | null>(null)
const selected = ref<SelectedBox | null>(null)
const hovered = ref<SelectedBox | null>(null)

function onLoaded(info: LoadedInfo): void {
  loaded.value = info
}

function onSelected(box: SelectedBox | null): void {
  selected.value = box
}

function onHovered(box: SelectedBox | null): void {
  hovered.value = box
}
</script>

<template>
  <main class="container">
    <header class="page-header">
      <h1>装柜 · 3D 装箱可视化</h1>
      <p class="subtitle">Tauri 2 + Vue 3 + TypeScript + Three.js</p>
    </header>

    <!-- 3D 展示框：从 result.csv 加载货物并按 viewer 的逻辑渲染 -->
    <section class="viewer-card">
      <div class="viewer-header">
        <span class="viewer-title">三维展示区</span>
        <div class="viewer-header-actions">
          <button class="reload-btn" :disabled="reloading" @click="handleRunPacking">
            {{ reloading ? '装箱中…' : '选择输入目录并装箱' }}
          </button>
          <span class="viewer-badge">
            {{ loaded ? `已加载 ${loaded.total} 件` : '加载中…' }}
          </span>
        </div>
      </div>
      <div v-if="loadStatus" class="load-status" :class="{ 'is-error': !loadStatus.ok }">
        {{ loadStatus.message }}
      </div>
      <div class="viewer-body">
        <ThreeViewer ref="viewerRef" @loaded="onLoaded" @selected="onSelected" @hovered="onHovered" />
        <div v-if="hovered" class="box-info hover-info">
          <div class="box-info-title">{{ hovered.cargoCode }} <span>#{{ hovered.no }}</span></div>
          <div>位置 {{ hovered.x }}, {{ hovered.y }}, {{ hovered.z }}</div>
          <div>尺寸 {{ hovered.length }} × {{ hovered.width }} × {{ hovered.height }}</div>
        </div>
        <div v-if="selected" class="box-info">
          <div class="box-info-title">{{ selected.cargoCode }} <span>#{{ selected.no }}</span></div>
          <div>位置 {{ selected.x }}, {{ selected.y }}, {{ selected.z }}</div>
          <div>尺寸 {{ selected.length }} × {{ selected.width }} × {{ selected.height }}</div>
        </div>
        <div class="viewer-hint">点击货物查看明细 · 拖拽旋转 · 滚轮缩放</div>
      </div>
      <div v-if="loaded" class="result-bar">
        <span class="result-item">容器 <b>{{ loaded.containerCode }}</b></span>
        <span class="result-item">利用率 <b>{{ loaded.utilizationPercent.toFixed(2) }}%</b></span>
        <span class="result-item">共 <b>{{ loaded.total }}</b> 件</span>
        <span v-for="stat in loaded.stats" :key="stat.code" class="legend-item">
          <i class="swatch" :style="{ background: stat.color }" />
          {{ stat.code }} × {{ stat.count }}
        </span>
      </div>
    </section>

    <section class="notes">
      <h2>开发命令</h2>
      <ul>
        <li><code>npm run tauri dev</code> — 启动桌面窗口（含热更新）</li>
        <li><code>npm run dev</code> — 仅启动 Vite 网页调试</li>
        <li><code>npm run tauri build</code> — 打包安装包</li>
      </ul>
    </section>
  </main>
</template>

<style scoped>
.viewer-header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.reload-btn {
  font: inherit;
  font-size: 12px;
  padding: 4px 12px;
  border: 1px solid #d0d7de;
  border-radius: 6px;
  background: #fff;
  color: #24292f;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}
.reload-btn:hover:not(:disabled) { background: #f3f4f6; border-color: #8c959f; }
.reload-btn:disabled { opacity: 0.6; cursor: default; }
.load-status {
  padding: 6px 16px;
  font-size: 12px;
  color: #1a7f37;
  background: #eaf6ee;
  border-bottom: 1px solid #d0d7de;
  word-break: break-all;
}
.load-status.is-error { color: #cf222e; background: #ffebe9; }

.box-info {
  position: absolute;
  top: 12px;
  right: 12px;
  min-width: 150px;
  padding: 8px 10px;
  border-radius: 6px;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  font-size: 12px;
  line-height: 1.6;
  pointer-events: none;
}
.box-info-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 2px;
}
.box-info-title span { opacity: 0.7; font-weight: 400; }
.hover-info {
  left: 12px;
  right: auto;
  border-left: 3px solid #ff5252;
}

.result-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 18px;
  padding: 10px 16px;
  border-top: 1px solid #d0d7de;
  background: #f6f8fa;
  font-size: 12px;
  color: #57606a;
}
.result-item b { color: #1f2328; margin-left: 2px; }
.legend-item { display: inline-flex; align-items: center; gap: 5px; }
.swatch {
  width: 11px;
  height: 11px;
  border-radius: 2px;
  display: inline-block;
  box-shadow: inset 0 0 0 1px rgba(0, 0, 0, 0.2);
}
</style>
