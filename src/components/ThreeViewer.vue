<script setup lang="ts">
/**
 * Three.js 装箱可视化 —— 移植自 3dbinpacking-origin/visualizer/viewer
 *
 * 参照：
 *   - ThreeScene.js: addScene() / render() 的场景、相机、网格、坐标轴与渲染循环
 *   - api.ts: StackableRenderer.add() 的 Container / Box 分支（箱体与货物的几何、材质、坐标）
 *
 * 数据来自 Rust command `load_packing_result`，读取 Java 程序产出的 result.csv。
 */
import { onBeforeUnmount, onMounted, reactive, shallowRef } from 'vue'
import { invoke } from '@tauri-apps/api/core'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import type { VehicleSpec } from '../config/vehicles'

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

interface PackingResult {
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

interface LoadedInfo {
  containerCode: string
  utilizationPercent: number
  total: number
  stats: CargoStat[]
}

const emit = defineEmits<{
  loaded: [info: LoadedInfo]
  selected: [placement: Placement | null]
  hovered: [placement: Placement | null]
}>()

// Three 对象不能用 Vue 的 deep reactive 包裹，否则内部矩阵/矩阵数组会被代理。
const mountEl = shallowRef<HTMLDivElement | null>(null)

let scene: THREE.Scene | null = null
let camera: THREE.PerspectiveCamera | null = null
let renderer: THREE.WebGLRenderer | null = null
let controls: OrbitControls | null = null
let contentGroup: THREE.Group | null = null
let frameId = 0
let resizeObserver: ResizeObserver | null = null
let boxMeshes: THREE.Mesh[] = []
const raycaster = new THREE.Raycaster()
const pointer = new THREE.Vector2()
let pointerInside = false
let hoveredBox: THREE.Mesh | null = null
const animatingBoxes = new Set<THREE.Mesh>()

// S8：按货物世界坐标投影锚定的暗色 HUD 标签（普通数据，可安全 reactive）
const hoverTip = reactive<{
  placement: Placement | null
  color: string
  x: number
  y: number
  visible: boolean
}>({ placement: null, color: '#6366f1', x: 0, y: 0, visible: false })
const summaryTip = reactive({ x: 0, y: 0, visible: false })
const summaryData = reactive({ code: 'CUSTOM', count: 0, pct: 0, level: '轻配' })
const TIP_W = 196
const TIP_H = 150
const SUM_W = 200
const SUM_H = 30
let selectedBox: THREE.Mesh | null = null
let cargoAnchor = new THREE.Vector3()
const anchorVec = new THREE.Vector3()

// 场景常量（与 viewer/ThreeScene.js 一致）
const GRID_SPACING = 10

// 舞台配色直接读主题 CSS 变量，浅/深两套由 tokens.css 定义，跟随 <html data-theme>
function readStageColors() {
  const css = getComputedStyle(document.documentElement)
  const read = (name: string, fallback: string) =>
    new THREE.Color(css.getPropertyValue(name).trim() || fallback)
  return {
    background: read('--canvas', '#f7f9fd'),
    grid: read('--grid-line', '#cbd5e1'),
    axis: read('--wire-line', '#94a3b8'),
  }
}

let stageGrid: THREE.GridHelper | null = null
let stageAxes: THREE.ArrowHelper[] = []
let stageGround: THREE.Mesh | null = null
let frameMaterial: THREE.MeshStandardMaterial | null = null
let cabinPaintMaterial: THREE.MeshStandardMaterial | null = null
let hemiLight: THREE.HemisphereLight | null = null
let mainLight: THREE.DirectionalLight | null = null
let themeObserver: MutationObserver | null = null
let currentSpec: ContainerSpec | null = null
let currentPlacements: Placement[] = []
let currentVehicle: VehicleSpec | null = null
let stageScope: 'vehicle' | 'container' = 'vehicle'
let currentBounds = new THREE.Box3()
let viewAnim = 0

// S12：车厢聚焦（双 RT + 全屏合成 Shader，克制档虚化 + 固定琥珀橙辉光）
const AMBER_GLOW = new THREE.Color(0xf59e0b)
const FOCUS_RT_SCALE = 0.85
let containerBox: THREE.Box3 | null = null
const focusHit = new THREE.Vector3()
let focusTarget = 0
let focusBlend = 0
let lastFrameTime = 0
let maskScene: THREE.Scene | null = null
let maskBox: THREE.Mesh | null = null
let compositeScene: THREE.Scene | null = null
let compositeCamera: THREE.OrthographicCamera | null = null
let compositeMaterial: THREE.ShaderMaterial | null = null
let sceneRT: THREE.WebGLRenderTarget | null = null
let maskRT: THREE.WebGLRenderTarget | null = null
let glowSleeveMaterial: THREE.MeshBasicMaterial | null = null
let glowSleeveBase = 0.14
let focusRtScale = FOCUS_RT_SCALE
let slowFocusFrames = 0
const stageClearColor = new THREE.Color('#f7f9fd')

const FOCUS_VERT = /* glsl */ `
varying vec2 vUv;
void main() {
  vUv = uv;
  gl_Position = vec4(position.xy, 0.0, 1.0);
}
`

const FOCUS_FRAG = /* glsl */ `
uniform sampler2D tScene;
uniform sampler2D tMask;
uniform vec2 uTexel;
uniform float uFocus;
uniform float uBlurRadius;
uniform float uHaloRadius;
uniform float uHaloStrength;
uniform float uGlowTint;
uniform float uBgDim;
uniform float uBgDesat;
uniform vec3 uGlowColor;
varying vec2 vUv;

vec3 blurScene(vec2 uv, vec2 step) {
  vec3 sum = texture2D(tScene, uv).rgb * 0.25;
  sum += texture2D(tScene, uv + vec2(step.x, 0.0)).rgb * 0.125;
  sum += texture2D(tScene, uv + vec2(-step.x, 0.0)).rgb * 0.125;
  sum += texture2D(tScene, uv + vec2(0.0, step.y)).rgb * 0.125;
  sum += texture2D(tScene, uv + vec2(0.0, -step.y)).rgb * 0.125;
  sum += texture2D(tScene, uv + vec2(step.x, step.y)).rgb * 0.0625;
  sum += texture2D(tScene, uv + vec2(-step.x, step.y)).rgb * 0.0625;
  sum += texture2D(tScene, uv + vec2(step.x, -step.y)).rgb * 0.0625;
  sum += texture2D(tScene, uv + vec2(-step.x, -step.y)).rgb * 0.0625;
  return sum;
}

float blurMask(vec2 uv, vec2 step) {
  float sum = texture2D(tMask, uv).r * 0.2;
  for (int i = 0; i < 8; i++) {
    float a = float(i) * 0.78539816339;
    vec2 o = vec2(cos(a), sin(a)) * step;
    sum += (texture2D(tMask, uv + o).r + texture2D(tMask, uv - o).r) * 0.05;
  }
  return sum;
}

void main() {
  float mask = texture2D(tMask, vUv).r;
  float softMask = blurMask(vUv, uTexel * 2.0);
  vec3 sharp = texture2D(tScene, vUv).rgb;
  vec3 blurred = blurScene(vUv, uTexel * uBlurRadius);

  // 背景克制虚化：轻模糊 + 轻微降饱和/压暗，车厢内保持锐利
  float bg = (1.0 - softMask) * uFocus;
  vec3 bgColor = mix(sharp, blurred, bg);
  float lum = dot(bgColor, vec3(0.2126, 0.7152, 0.0722));
  bgColor = mix(bgColor, vec3(lum), bg * uBgDesat);
  bgColor *= mix(1.0, uBgDim, bg);

  vec3 color = mix(bgColor, sharp, softMask * uFocus);
  // 掩膜外溢辉光：大半径模糊掩膜减去本体，只留车厢外缘琥珀光晕
  float halo = max(0.0, blurMask(vUv, uTexel * uHaloRadius) - mask);
  color += uGlowColor * halo * uHaloStrength * uFocus;
  color = mix(color, uGlowColor, halo * uGlowTint * uFocus);

  gl_FragColor = vec4(color, 1.0);
  #include <tonemapping_fragment>
  #include <colorspace_fragment>
}
`

/** 阴影相机与主光按舞台包围盒校准，避免 cm 级大场景丢阴影或锯齿 */
function updateShadowBounds(bounds: THREE.Box3): void {
  if (!mainLight || !scene) return
  const size = bounds.getSize(new THREE.Vector3())
  const center = bounds.getCenter(new THREE.Vector3())
  const maxDim = Math.max(size.x, size.y, size.z)
  const range = maxDim * 1.4
  const cam = mainLight.shadow.camera
  cam.left = -range
  cam.right = range
  cam.top = range
  cam.bottom = -range
  cam.near = 1
  cam.far = maxDim * 8
  cam.updateProjectionMatrix()
  mainLight.position.set(center.x - maxDim * 1.5, center.y + maxDim * 2.2, center.z - maxDim * 0.9)
  mainLight.target.position.copy(center)
  mainLight.target.updateMatrixWorld()
  scene.fog = new THREE.Fog(readStageColors().background, maxDim * 3, maxDim * 9)
}

// 货厢材质：工业黑金属框架 + 半透明玻璃侧壁 + 木纹底板 + 警示条
const GLASS_COLOR = 0xbcd4e6
const CONTAINER_LOAD_EDGE_COLOR = 0x42a5f5

/** S7：车漆 / 货厢框架 / 地面 / 光照的深浅主题配色（只改属性，不重建场景） */
const STAGE_PALETTE = {
  dark: { frame: 0x6b7280, paint: 0xcbd5e1, ground: 0x6d7888, hemi: 0.9, dir: 1.35 },
  light: { frame: 0x374151, paint: 0xf8fafc, ground: 0xffffff, hemi: 1.15, dir: 1.6 },
}

function makeWoodTexture(): THREE.CanvasTexture {
  const c = document.createElement('canvas')
  c.width = 512
  c.height = 256
  const ctx = c.getContext('2d')!
  ctx.fillStyle = '#a67c52'
  ctx.fillRect(0, 0, 512, 256)
  for (let y = 0; y < 256; y += 32) {
    ctx.fillStyle = y % 64 === 0 ? '#b0875c' : '#9d734b'
    ctx.fillRect(0, y, 512, 30)
    ctx.fillStyle = '#6b4d32'
    ctx.fillRect(0, y + 30, 512, 2)
  }
  const tex = new THREE.CanvasTexture(c)
  tex.colorSpace = THREE.SRGBColorSpace
  tex.wrapS = tex.wrapT = THREE.RepeatWrapping
  return tex
}

function makeHazardTexture(): THREE.CanvasTexture {
  const c = document.createElement('canvas')
  c.width = 256
  c.height = 64
  const ctx = c.getContext('2d')!
  ctx.fillStyle = '#e5e7eb'
  ctx.fillRect(0, 0, 256, 64)
  ctx.fillStyle = '#d9480f'
  for (let x = -64; x < 320; x += 48) {
    ctx.beginPath()
    ctx.moveTo(x, 64)
    ctx.lineTo(x + 24, 64)
    ctx.lineTo(x + 64, 0)
    ctx.lineTo(x + 40, 0)
    ctx.closePath()
    ctx.fill()
  }
  const tex = new THREE.CanvasTexture(c)
  tex.colorSpace = THREE.SRGBColorSpace
  return tex
}

interface ContainerSpec {
  dx: number
  dy: number
  dz: number
  loadDx: number
  loadDy: number
  loadDz: number
}

/** viewer 默认容器，仅作数据加载前的占位 */
const DEFAULT_CONTAINER: ContainerSpec = {
  dx: 1200, dy: 800, dz: 2000, loadDx: 1200, loadDy: 800, loadDz: 2000,
}

/** 工业色板：同一货物编码固定取同一色，与左栏图例、明细表色点同步 */
const CARGO_PALETTE = [0x8b7cf6, 0x6366f1, 0xc8a27a, 0x64748b, 0x7c3aed, 0xa78bfa]

function cargoColor(code: string): THREE.Color {
  let hash = 2166136261
  for (let i = 0; i < code.length; i++) {
    hash = Math.imul(hash ^ code.charCodeAt(i), 16777619)
  }
  return new THREE.Color(CARGO_PALETTE[(hash >>> 0) % CARGO_PALETTE.length])
}

function makeLabelTexture(code: string): THREE.CanvasTexture {
  const c = document.createElement('canvas')
  c.width = 256
  c.height = 128
  const ctx = c.getContext('2d')!
  ctx.fillStyle = '#f8fafc'
  ctx.fillRect(0, 0, 256, 128)
  ctx.fillStyle = '#0f172a'
  ctx.font = 'bold 28px monospace'
  ctx.fillText(code, 14, 38)
  let x = 14
  for (let i = 0; i < 40; i++) {
    const w = ((i * 7 + code.charCodeAt(i % code.length)) % 3 + 1) * 2
    if (i % 2 === 0) ctx.fillRect(x, 52, w, 56)
    x += w + 2
    if (x > 240) break
  }
  const tex = new THREE.CanvasTexture(c)
  tex.colorSpace = THREE.SRGBColorSpace
  return tex
}

/**
 * 按 viewer/src/api.ts 的 Container 分支创建箱体。
 * loadGroup 对应 viewer 的 containerLoad：后续货物 mesh 挂在它下面，
 * 三者坐标偏移与 viewer 相同（three.js x/y/z = 容器 y/z/x）。
 */
function createContainerGroup(spec: ContainerSpec): {
  group: THREE.Group
  loadGroup: THREE.Group
  offsets: THREE.Vector3
} {
  const group = new THREE.Group()

  const t = Math.max(3, Math.min(spec.dy, spec.dz) * 0.02)
  const hx = spec.dy / 2
  const hy = spec.dz / 2
  const hz = spec.dx / 2

  // 12 根实心棱条构成黑色金属框架
  frameMaterial = new THREE.MeshStandardMaterial({
    color: STAGE_PALETTE.dark.frame, metalness: 0.6, roughness: 0.4,
  })
  // S12：包住棱条的 additive 发光套管，提供随 3D 透视与遮挡的琥珀体积亮边
  glowSleeveMaterial = new THREE.MeshBasicMaterial({
    color: AMBER_GLOW, transparent: true, opacity: 0,
    blending: THREE.AdditiveBlending, depthWrite: false, toneMapped: false,
  })
  const addBar = (w: number, h: number, d: number, x: number, y: number, z: number) => {
    const bar = new THREE.Mesh(new THREE.BoxGeometry(w, h, d), frameMaterial!)
    bar.position.set(x, y, z)
    bar.castShadow = true
    group.add(bar)
    const sleeve = new THREE.Mesh(
      new THREE.BoxGeometry(w + t * 0.8, h + t * 0.8, d + t * 0.8),
      glowSleeveMaterial!,
    )
    sleeve.position.set(x, y, z)
    sleeve.renderOrder = 2
    group.add(sleeve)
  }
  for (const x of [-hx, hx]) for (const y of [-hy, hy]) addBar(t, t, spec.dx + t, x, y, 0)
  for (const y of [-hy, hy]) for (const z of [-hz, hz]) addBar(spec.dy + t, t, t, 0, y, z)
  for (const x of [-hx, hx]) for (const z of [-hz, hz]) addBar(t, spec.dz + t, t, x, 0, z)

  // 半透明玻璃侧壁
  const glass = new THREE.Mesh(
    new THREE.BoxGeometry(spec.dy - t, spec.dz - t, spec.dx - t),
    new THREE.MeshPhysicalMaterial({
      color: GLASS_COLOR, opacity: 0.1, transparent: true, depthWrite: false,
      roughness: 0.15, metalness: 0.05, side: THREE.DoubleSide,
    }),
  )
  glass.userData = { type: 'container' }
  group.add(glass)

  // 木纹底板
  const floor = new THREE.Mesh(
    new THREE.BoxGeometry(spec.dy - t * 2, 2, spec.dx - t * 2),
    new THREE.MeshStandardMaterial({ map: makeWoodTexture(), roughness: 0.85 }),
  )
  floor.position.y = -hy + 1
  floor.receiveShadow = true
  group.add(floor)

  // 尾端红白反光警示条
  const hazard = new THREE.Mesh(
    new THREE.PlaneGeometry(spec.dy - t * 2, 8),
    new THREE.MeshBasicMaterial({ map: makeHazardTexture(), side: THREE.DoubleSide }),
  )
  hazard.position.set(0, -hy + 6, hz - 0.5)
  group.add(hazard)

  // 内净装载边界线框，提示算法实际使用的装载区域
  const loadGeometry = new THREE.EdgesGeometry(
    new THREE.BoxGeometry(spec.loadDy, spec.loadDz, spec.loadDx),
  )
  const loadEdges = new THREE.LineSegments(
    loadGeometry,
    new THREE.LineBasicMaterial({ color: CONTAINER_LOAD_EDGE_COLOR, depthTest: false }),
  )
  loadEdges.renderOrder = 1

  const offsets = new THREE.Vector3(-spec.dy / 2, -spec.dz / 2, -spec.dx / 2)
  const loadGroup = new THREE.Group()
  loadGroup.userData = {
    type: 'containerLoad',
    offsetX: offsets.x,
    offsetY: offsets.y,
    offsetZ: offsets.z,
  }
  loadGroup.add(loadEdges)
  group.add(loadGroup)

  group.position.set(spec.dy / 2, spec.dz / 2, spec.dx / 2)
  group.userData = { type: 'container', source: spec }

  return { group, loadGroup, offsets }
}

/** S4：仓库地砖 + 车道线 + 黄色警戒斜纹，贴到下沉后的地面高度 */
function makeWarehouseFloor(spec: ContainerSpec, groundY: number): THREE.Mesh {
  const w = Math.max(spec.dy * 10, 2600)
  const d = Math.max(spec.dx * 3.2, 4200)
  const centerX = spec.dy / 2
  const centerZ = spec.dx / 2 - 100

  const c = document.createElement('canvas')
  c.width = 1024
  c.height = 1024
  const ctx = c.getContext('2d')!
  ctx.fillStyle = '#d8e0e8'
  ctx.fillRect(0, 0, 1024, 1024)
  ctx.strokeStyle = '#c4cfda'
  ctx.lineWidth = 1
  for (let i = 0; i <= 1024; i += 64) {
    ctx.beginPath(); ctx.moveTo(i, 0); ctx.lineTo(i, 1024); ctx.stroke()
    ctx.beginPath(); ctx.moveTo(0, i); ctx.lineTo(1024, i); ctx.stroke()
  }
  ctx.strokeStyle = '#aebccb'
  for (let i = 0; i <= 1024; i += 256) {
    ctx.beginPath(); ctx.moveTo(i, 0); ctx.lineTo(i, 1024); ctx.stroke()
    ctx.beginPath(); ctx.moveTo(0, i); ctx.lineTo(1024, i); ctx.stroke()
  }

  // 车道白线（沿车辆行驶方向）与外侧警戒斜纹带
  const cx = 512
  const laneHalf = ((spec.dy / 2 + 110) / w) * 1024
  ctx.strokeStyle = '#f8fafc'
  ctx.lineWidth = 4
  for (const s of [-1, 1]) {
    ctx.beginPath(); ctx.moveTo(cx + s * laneHalf, 0); ctx.lineTo(cx + s * laneHalf, 1024); ctx.stroke()
  }
  const bandW = 26
  for (const s of [-1, 1]) {
    const x0 = cx + s * (laneHalf + 10) - (s < 0 ? bandW : 0)
    ctx.save()
    ctx.beginPath(); ctx.rect(x0, 0, bandW, 1024); ctx.clip()
    ctx.fillStyle = '#eab308'; ctx.fillRect(x0, 0, bandW, 1024)
    ctx.fillStyle = '#1f2937'
    for (let y = -64; y < 1088; y += 48) {
      ctx.beginPath()
      ctx.moveTo(x0, y)
      ctx.lineTo(x0 + bandW, y + bandW)
      ctx.lineTo(x0 + bandW, y + bandW + 20)
      ctx.lineTo(x0, y + 20)
      ctx.closePath(); ctx.fill()
    }
    ctx.restore()
  }
  // 尾端装卸停止线
  const stopY = (0.5 + (spec.dx + 140 - centerZ) / d) * 1024
  ctx.fillStyle = '#f8fafc'
  ctx.fillRect(cx - laneHalf, stopY - 3, laneHalf * 2, 6)

  const tex = new THREE.CanvasTexture(c)
  tex.colorSpace = THREE.SRGBColorSpace
  const mesh = new THREE.Mesh(
    new THREE.PlaneGeometry(w, d),
    new THREE.MeshStandardMaterial({ map: tex, roughness: 0.95, metalness: 0 }),
  )
  mesh.rotation.x = -Math.PI / 2
  mesh.position.set(centerX, groundY - 0.5, centerZ)
  mesh.receiveShadow = true
  mesh.userData = { type: 'ground' }
  return mesh
}

/** S5：参数化厢式货车（车架/驾驶室/轮组/侧防护栏），底面下沉保持货物坐标不变 */
function createVehicleGroup(vehicle: VehicleSpec, spec: ContainerSpec): THREE.Group {
  const group = new THREE.Group()
  group.userData = { type: 'vehicle', vehicleId: vehicle.id }

  const cx = spec.dy / 2
  const chassis = vehicle.chassis
  const groundY = -(chassis.frameHeight + chassis.groundClearance)
  const cabFront = -(vehicle.cab.gap + vehicle.cab.length)
  const frontZ = cabFront - 15
  const rearZ = vehicle.outer.length + chassis.rearOverhang

  const metal = new THREE.MeshStandardMaterial({ color: 0x3b424c, metalness: 0.65, roughness: 0.4 })
  cabinPaintMaterial = new THREE.MeshStandardMaterial({
    color: STAGE_PALETTE.dark.paint, metalness: 0.3, roughness: 0.4,
  })
  const glass = new THREE.MeshPhysicalMaterial({
    color: 0x1e3a5f, opacity: 0.55, transparent: true, roughness: 0.1, metalness: 0.1, depthWrite: false,
  })
  const rubber = new THREE.MeshStandardMaterial({ color: 0x1c2026, roughness: 0.9 })
  const hub = new THREE.MeshStandardMaterial({ color: 0x9aa5b1, metalness: 0.7, roughness: 0.35 })
  const lamp = new THREE.MeshStandardMaterial({ color: 0xfff4d6, emissive: 0xffd88a, emissiveIntensity: 0.9 })

  const addBox = (w: number, h: number, d: number, x: number, y: number, z: number, mat: THREE.Material) => {
    const m = new THREE.Mesh(new THREE.BoxGeometry(w, h, d), mat)
    m.position.set(x, y, z)
    m.castShadow = true
    m.receiveShadow = true
    group.add(m)
  }

  // 车架纵梁与横梁：顶面紧贴货厢底面 y=0
  const railLen = rearZ - frontZ - 20
  const railZ = (frontZ + rearZ) / 2
  for (const s of [-1, 1]) {
    addBox(12, chassis.frameHeight, railLen, cx + s * 45, -chassis.frameHeight / 2, railZ, metal)
  }
  const crossCount = Math.max(3, Math.round(railLen / 220))
  for (let i = 0; i <= crossCount; i++) {
    addBox(100, chassis.frameHeight * 0.7, 10, cx, -chassis.frameHeight / 2,
      frontZ + 10 + (i * railLen) / crossCount, metal)
  }

  // 驾驶室主体、导流罩、挡风/侧窗、格栅、大灯、后视镜、保险杠
  const cab = vehicle.cab
  const cabBottom = groundY + 22
  const cabTop = cab.height + groundY
  const cabH = cabTop - cabBottom
  const cabZ = -(cab.gap + cab.length / 2)
  const fairingH = Math.max(20, vehicle.outer.height - cabTop)
  addBox(cab.width, cabH, cab.length, cx, (cabBottom + cabTop) / 2, cabZ, cabinPaintMaterial!)
  addBox(cab.width * 0.88, fairingH, cab.length * 0.55, cx, cabTop + fairingH / 2, cabZ - cab.length * 0.18, cabinPaintMaterial!)
  addBox(cab.width * 0.82, cabH * 0.32, 2, cx, cabTop - cabH * 0.26, cabFront - 1, glass)
  addBox(cab.width * 0.55, cabH * 0.18, 2, cx, cabBottom + cabH * 0.24, cabFront - 1, metal)
  for (const s of [-1, 1]) {
    addBox(2, cabH * 0.26, cab.length * 0.42, cx + s * (cab.width / 2 + 1), cabTop - cabH * 0.26, cabZ + cab.length * 0.06, glass)
    addBox(10, cabH * 0.16, 16, cx + s * (cab.width / 2 + 18), cabTop - cabH * 0.28, cabFront + 22, metal)
    addBox(24, 12, 3, cx + s * cab.width * 0.38, cabBottom + cabH * 0.2, cabFront - 1.5, lamp)
  }
  addBox(cab.width + 8, 22, 14, cx, groundY + 28, frontZ + 7, metal)

  // 轮组：轮心 y = groundY + radius，双胎向内侧排列
  for (const axle of vehicle.axles) {
    const z = frontZ + axle.z
    const wheelY = groundY + axle.radius
    const xOuter = vehicle.outer.width / 2 - axle.width / 2 - 2
    for (const s of [-1, 1]) {
      for (const off of axle.dual ? [-axle.width - 1, 0] : [0]) {
        const tire = new THREE.Mesh(new THREE.CylinderGeometry(axle.radius, axle.radius, axle.width, 20), rubber)
        tire.rotation.z = Math.PI / 2
        tire.position.set(cx + s * (xOuter + off), wheelY, z)
        tire.castShadow = true
        group.add(tire)
        const cap = new THREE.Mesh(new THREE.CylinderGeometry(axle.radius * 0.45, axle.radius * 0.45, axle.width + 1.5, 16), hub)
        cap.rotation.z = Math.PI / 2
        cap.position.copy(tire.position)
        group.add(cap)
      }
    }
  }

  // 侧防护栏（前后轴之间）
  const frontAxleZ = frontZ + vehicle.axles[0].z
  const rearAxleZ = frontZ + vehicle.axles[vehicle.axles.length - 1].z
  const skirtLen = Math.max(80, rearAxleZ - frontAxleZ - 120)
  for (const s of [-1, 1]) {
    addBox(3, 14, skirtLen, cx + s * (vehicle.outer.width / 2 - 4), groundY + 30, (frontAxleZ + rearAxleZ) / 2, metal)
  }

  return group
}

/** 按 viewer/src/api.ts 的 Box 分支创建货物 mesh */
function createBoxMesh(
  placement: Placement,
  offsets: THREE.Vector3,
  color: THREE.Color,
): THREE.Mesh {
  // viewer 的坐标映射：three.js 的 x/y/z = 货物的 dy/dz/dx
  const geometry = new THREE.BoxGeometry(placement.width, placement.height, placement.length)
  const material = new THREE.MeshStandardMaterial({
    color,
    metalness: 0.05,
    roughness: 0.75,
    polygonOffset: true,
    polygonOffsetFactor: 1,
    polygonOffsetUnits: 1,
  })
  const mesh = new THREE.Mesh(geometry, material)
  mesh.castShadow = true
  mesh.receiveShadow = true

  // 侧面白色条码标签，内容随货物编码变化
  const label = new THREE.Mesh(
    new THREE.PlaneGeometry(
      Math.min(placement.width * 0.7, 60),
      Math.min(placement.height * 0.45, 40),
    ),
    new THREE.MeshBasicMaterial({
      map: makeLabelTexture(placement.cargoCode),
      side: THREE.DoubleSide,
    }),
  )
  label.position.set(0, 0, placement.length / 2 + 0.5)
  mesh.add(label)

  // viewer: box.position = placement.y + dy/2 + offsetX（依此类推）
  mesh.position.set(
    placement.y + placement.width / 2 + offsets.x,
    placement.z + placement.height / 2 + offsets.y,
    placement.x + placement.length / 2 + offsets.z,
  )

  // 悬停描边：viewer 对 invalid placement 也是加一层 EdgesGeometry 红线
  const hoverEdges = new THREE.LineSegments(
    new THREE.EdgesGeometry(geometry),
    new THREE.LineBasicMaterial({ color: 0xff3333 }),
  )
  hoverEdges.visible = false
  mesh.add(hoverEdges)

  const baseY = mesh.position.y
  mesh.userData = {
    type: 'box',
    placement,
    cargoCode: placement.cargoCode,
    baseColor: color.clone(),
    hoverEdges,
    baseY,
    liftedY: baseY + Math.min(30, Math.max(10, placement.height * 0.15)),
    targetY: baseY,
  }
  return mesh
}

function disposeScene(root: THREE.Object3D): void {
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh
    mesh.geometry?.dispose()
    const material = mesh.material
    if (Array.isArray(material)) {
      material.forEach((m) => { (m as THREE.MeshBasicMaterial).map?.dispose(); m.dispose() })
    } else if (material) {
      (material as THREE.MeshBasicMaterial).map?.dispose()
      material.dispose()
    }
  })
}

function clearContent(): void {
  setHovered(null)
  selectedBox = null
  hoverTip.visible = false
  summaryTip.visible = false
  animatingBoxes.clear()
  stageGrid = null
  stageAxes = []
  stageGround = null
  frameMaterial = null
  cabinPaintMaterial = null
  glowSleeveMaterial = null
  containerBox = null
  focusTarget = 0
  if (!contentGroup || !scene) return
  scene.remove(contentGroup)
  disposeScene(contentGroup)
  contentGroup = null
  boxMeshes = []
}

/** S12：同步车厢聚焦射线体积与 GPU 掩膜盒 */
function syncFocusMask(spec: ContainerSpec): void {
  containerBox = new THREE.Box3(
    new THREE.Vector3(0, 0, 0),
    new THREE.Vector3(spec.dy, spec.dz, spec.dx),
  )
  if (maskBox) {
    maskBox.scale.set(spec.dy, spec.dz, spec.dx)
    maskBox.position.set(spec.dy / 2, spec.dz / 2, spec.dx / 2)
  }
}

/** 重建箱体 + 货物 + 地面/网格，并把相机对准当前包围盒 */
function buildContent(spec: ContainerSpec, placements: Placement[], keepView = false): CargoStat[] {
  if (!scene) return []
  clearContent()
  currentSpec = spec
  currentPlacements = placements
  syncFocusMask(spec)
  const vehicle = stageScope === 'vehicle' ? currentVehicle : null
  const groundY = vehicle ? -(vehicle.chassis.frameHeight + vehicle.chassis.groundClearance) : 0
  const cabFront = vehicle ? -(vehicle.cab.gap + vehicle.cab.length + 15) : 0
  const rearZ = vehicle ? vehicle.outer.length + vehicle.chassis.rearOverhang : spec.dx
  currentBounds = vehicle
    ? new THREE.Box3(
        new THREE.Vector3(spec.dy / 2 - vehicle.outer.width / 2 - 20, groundY, cabFront - 20),
        new THREE.Vector3(spec.dy / 2 + vehicle.outer.width / 2 + 20,
          Math.max(spec.dz, vehicle.cab.height + groundY, vehicle.outer.height), rearZ + 20),
      )
    : new THREE.Box3(new THREE.Vector3(0, 0, 0), new THREE.Vector3(spec.dy, spec.dz, spec.dx))
  updateShadowBounds(currentBounds)
  if (controls) {
    const bSize = currentBounds.getSize(new THREE.Vector3())
    const maxDim = Math.max(bSize.x, bSize.y, bSize.z)
    controls.maxPolarAngle = Math.PI * 0.495
    controls.minDistance = Math.max(20, maxDim * 0.12)
    controls.maxDistance = Math.max(200, maxDim * 6)
  }

  contentGroup = new THREE.Group()
  const { group, loadGroup, offsets } = createContainerGroup(spec)
  contentGroup.add(group)
  if (vehicle) {
    contentGroup.add(createVehicleGroup(vehicle, spec))
    stageGround = makeWarehouseFloor(spec, groundY)
    contentGroup.add(stageGround)
  } else {
    // CUSTOM / 仅货厢：恢复网格与坐标轴，车辆与仓库地面装饰退场
    const colors = readStageColors()
    const gridSize = Math.max(spec.dy, spec.dx) + GRID_SPACING * 3
    const grid = new THREE.GridHelper(
      gridSize,
      Math.round(gridSize / GRID_SPACING),
      colors.grid,
      colors.grid,
    )
    grid.position.set(gridSize / 2 - GRID_SPACING, 0, gridSize / 2 - GRID_SPACING)
    contentGroup.add(grid)
    stageGrid = grid

    const origin = new THREE.Vector3(-GRID_SPACING - 1, 0, -GRID_SPACING - 1)
    const yAxis = new THREE.ArrowHelper(
      new THREE.Vector3(1, 0, 0), origin, spec.dy + GRID_SPACING, colors.axis, 1, 1,
    )
    const xAxis = new THREE.ArrowHelper(
      new THREE.Vector3(0, 0, 1), origin, spec.dx + GRID_SPACING, colors.axis, 1, 1,
    )
    contentGroup.add(yAxis, xAxis)
    stageAxes = [yAxis, xAxis]
  }

  const colorMap = new Map<string, THREE.Color>()
  const statsMap = new Map<string, CargoStat>()

  for (const placement of placements) {
    let color = colorMap.get(placement.cargoCode)
    if (!color) {
      color = cargoColor(placement.cargoCode)
      colorMap.set(placement.cargoCode, color)
    }
    const mesh = createBoxMesh(placement, offsets, color.clone())
    loadGroup.add(mesh)
    boxMeshes.push(mesh)

    const stat = statsMap.get(placement.cargoCode) ?? {
      code: placement.cargoCode,
      count: 0,
      color: `#${color.getHexString(THREE.SRGBColorSpace)}`,
    }
    stat.count++
    statsMap.set(placement.cargoCode, stat)
  }

  scene.add(contentGroup)
  contentGroup.updateMatrixWorld(true)
  applyStagePalette()
  // S8：货堆顶面中心作为摘要标签的世界锚点
  if (boxMeshes.length) {
    const pile = new THREE.Box3()
    for (const mesh of boxMeshes) pile.expandByObject(mesh)
    const c = pile.getCenter(new THREE.Vector3())
    cargoAnchor.set(c.x, pile.max.y + 25, c.z)
  } else {
    cargoAnchor.set(spec.dy / 2, spec.dz + 25, spec.dx / 2)
  }
  if (!keepView) fitCameraToBox(currentBounds, 1.0)
  handleIntersection()

  return [...statsMap.values()]
}

/** 车辆/地面切换保留当前相机视角，仅重建内容 */
function setVehicle(vehicle: VehicleSpec | null): void {
  if (currentVehicle?.id === vehicle?.id) return
  currentVehicle = vehicle
  const spec = vehicle && currentSpec
    ? { dx: vehicle.inner.length, dy: vehicle.inner.width, dz: vehicle.inner.height,
        loadDx: vehicle.inner.length, loadDy: vehicle.inner.width, loadDz: vehicle.inner.height }
    : currentSpec
  if (!spec) return
  buildContent(spec, currentPlacements, true)
  // 保留当前观察方向，但按新车型重新取景，避免沿用占位容器的远距离机位
  fitCameraToBox(currentBounds, 0.95, true)
}

/** S9：整车 / 仅货厢切换，保留当前观察方向并按新包围盒重新取景 */
function setStageScope(scope: 'vehicle' | 'container'): void {
  if (stageScope === scope || !currentVehicle || !currentSpec) return
  stageScope = scope
  buildContent(currentSpec, currentPlacements, true)
  fitCameraToBox(currentBounds, 0.95, true)
}

/** S12：按绘制缓冲尺寸创建/重建离屏 RT */
function resizeFocusTargets(): void {
  if (!renderer) return
  const size = renderer.getDrawingBufferSize(new THREE.Vector2())
  const w = Math.max(1, Math.floor(size.x * focusRtScale))
  const h = Math.max(1, Math.floor(size.y * focusRtScale))
  if (sceneRT && sceneRT.width === w && sceneRT.height === h) return
  sceneRT?.dispose()
  maskRT?.dispose()
  const isWebGL2 = renderer.capabilities.isWebGL2
  sceneRT = new THREE.WebGLRenderTarget(w, h, {
    samples: isWebGL2 ? 4 : 0,
    type: isWebGL2 ? THREE.HalfFloatType : THREE.UnsignedByteType,
    depthBuffer: true,
  })
  maskRT = new THREE.WebGLRenderTarget(w, h, { depthBuffer: false, stencilBuffer: false })
  if (compositeMaterial) {
    compositeMaterial.uniforms.tScene.value = sceneRT.texture
    compositeMaterial.uniforms.tMask.value = maskRT.texture
    ;(compositeMaterial.uniforms.uTexel.value as THREE.Vector2).set(1 / w, 1 / h)
  }
}

/** S12：初始化车厢 GPU 掩膜通道与全屏合成通道 */
function initFocusPipeline(): void {
  if (!renderer) return
  maskScene = new THREE.Scene()
  maskBox = new THREE.Mesh(
    new THREE.BoxGeometry(1, 1, 1),
    new THREE.MeshBasicMaterial({
      color: 0xffffff, side: THREE.DoubleSide,
      depthTest: false, depthWrite: false, toneMapped: false,
    }),
  )
  maskScene.add(maskBox)

  compositeScene = new THREE.Scene()
  compositeCamera = new THREE.OrthographicCamera(-1, 1, 1, -1, 0, 1)
  compositeMaterial = new THREE.ShaderMaterial({
    uniforms: {
      tScene: { value: null },
      tMask: { value: null },
      uTexel: { value: new THREE.Vector2(1, 1) },
      uFocus: { value: 0 },
      uBlurRadius: { value: 2.2 },
      uHaloRadius: { value: 9.0 },
      uHaloStrength: { value: 0.38 },
      uGlowTint: { value: 0 },
      uBgDim: { value: 0.86 },
      uBgDesat: { value: 0.22 },
      uGlowColor: { value: AMBER_GLOW.clone() },
    },
    vertexShader: FOCUS_VERT,
    fragmentShader: FOCUS_FRAG,
    depthTest: false,
    depthWrite: false,
  })
  compositeScene.add(new THREE.Mesh(new THREE.PlaneGeometry(2, 2), compositeMaterial))
  resizeFocusTargets()
  if (currentSpec) syncFocusMask(currentSpec)
}

function addScene(): void {
  const el = mountEl.value
  if (!el) return

  const width = el.clientWidth || 1
  const height = el.clientHeight || 1

  const colors = readStageColors()
  scene = new THREE.Scene()
  scene.background = colors.background.clone()
  renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' })
  renderer.setClearColor(colors.background)
  renderer.setSize(width, height)
  renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = THREE.PCFSoftShadowMap
  renderer.toneMapping = THREE.ACESFilmicToneMapping
  renderer.toneMappingExposure = 1.1
  renderer.outputColorSpace = THREE.SRGBColorSpace
  el.appendChild(renderer.domElement)

  camera = new THREE.PerspectiveCamera(45, width / height, 0.1, 100000)
  camera.position.set(-50, 50, -50)

  controls = new OrbitControls(camera, renderer.domElement)
  controls.enableDamping = true
  controls.dampingFactor = 0.25
  controls.enableZoom = true
  controls.autoRotate = false
  controls.addEventListener('change', onControlsChange)
  controls.addEventListener('start', () => {
    if (viewAnim) { cancelAnimationFrame(viewAnim); viewAnim = 0 }
  })

  hemiLight = new THREE.HemisphereLight(0xdbeafe, 0x94a3b8, STAGE_PALETTE.dark.hemi)
  mainLight = new THREE.DirectionalLight(0xffffff, STAGE_PALETTE.dark.dir)
  mainLight.castShadow = true
  mainLight.shadow.mapSize.set(2048, 2048)
  mainLight.shadow.bias = -0.0005
  scene.add(hemiLight, mainLight, mainLight.target)
  renderer.domElement.addEventListener('click', onCanvasClick)
  renderer.domElement.addEventListener('mousemove', onCanvasMouseMove)
  renderer.domElement.addEventListener('mouseleave', onCanvasMouseLeave)
  initFocusPipeline()
}

interface ReloadResult {
  ok: boolean
  message: string
}

/** 调用 Rust command 读取 result.csv 并渲染；path 为空时走内部自动定位的 out 文件 */
async function loadResult(path?: string | null): Promise<ReloadResult> {
  try {
    const data = await invoke<PackingResult>('load_packing_result', { path: path ?? null })
    const spec: ContainerSpec = {
      dx: data.containerLength,
      dy: data.containerWidth,
      dz: data.containerHeight,
      loadDx: data.containerLength,
      loadDy: data.containerWidth,
      loadDz: data.containerHeight,
    }
    const stats = buildContent(spec, data.placements)
    emit('loaded', {
      containerCode: data.containerCode,
      utilizationPercent: data.utilizationPercent,
      total: data.placements.length,
      stats,
    })
    emit('selected', null)
    return { ok: true, message: `已读取 ${data.sourcePath}（${data.placements.length} 件）` }
  } catch (error) {
    console.warn('加载装箱结果失败:', error)
    return { ok: false, message: `读取失败：${error}` }
  }
}

function updatePointer(event: MouseEvent): void {
  const el = mountEl.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1
  pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1
  pointerInside = true
}

/** 世界坐标 -> 舞台像素，并做边缘夹紧，避免标签飞出视窗 */
function placeTip(tip: { x: number; y: number }, world: THREE.Vector3, w: number, h: number, tipW: number, tipH: number): void {
  if (!camera) return
  const p = world.clone().project(camera)
  if (p.z < -1 || p.z > 1) { tip.x = -9999; tip.y = -9999; return }
  const x = (p.x * 0.5 + 0.5) * w
  const y = (-p.y * 0.5 + 0.5) * h
  const left = Math.round(Math.max(tipW / 2 + 8, Math.min(w - tipW / 2 - 8, x)))
  const top = Math.round(Math.max(tipH + 18, Math.min(h - 8, y - 12)))
  if (Math.abs(tip.x - left) > 0.5) tip.x = left
  if (Math.abs(tip.y - top) > 0.5) tip.y = top
}

/** 参考图式装载概要：车型码 · 件数 · 利用率 · 配载等级 */
function cargoSummary(): { code: string; count: number; pct: number; level: string } | null {
  const spec = currentSpec
  if (!spec || !boxMeshes.length) return null
  let vol = 0
  for (const mesh of boxMeshes) {
    const p = mesh.userData.placement as Placement
    vol += p.length * p.width * p.height
  }
  const pct = Math.round((vol / (spec.dy * spec.dz * spec.dx)) * 100)
  return {
    code: currentVehicle?.code ?? 'CUSTOM',
    count: boxMeshes.length,
    pct,
    level: pct < 40 ? '轻配' : pct < 75 ? '适中' : '满载',
  }
}

/** 每帧按货物世界坐标投影更新锚定标签，相机缓动/阻尼/抬起动画时同步跟随 */
function updateAnchoredTips(): void {
  const el = mountEl.value
  if (!el || !camera) return
  const active = hoveredBox ?? selectedBox
  if (active) {
    const p = active.userData.placement as Placement
    anchorVec.set(0, p.height / 2 + 8, 0)
    active.localToWorld(anchorVec)
    placeTip(hoverTip, anchorVec, el.clientWidth, el.clientHeight, TIP_W, TIP_H)
    hoverTip.visible = true
    summaryTip.visible = false
  } else {
    hoverTip.visible = false
    const s = cargoSummary()
    summaryTip.visible = !!s
    if (s) {
      Object.assign(summaryData, s)
      placeTip(summaryTip, cargoAnchor, el.clientWidth, el.clientHeight, SUM_W, SUM_H)
    }
  }
}

/** 悬停优先、选中兜底：同步锚定标签显示的货物 */
function syncActiveTip(): void {
  const active = hoveredBox ?? selectedBox
  if (active) {
    hoverTip.placement = active.userData.placement as Placement
    hoverTip.color = `#${(active.userData.baseColor as THREE.Color).getHexString(THREE.SRGBColorSpace)}`
  } else {
    hoverTip.placement = null
  }
}

/** 同类联动：同类货物提亮，其余淡出；code 为 null 时恢复全部 */
function focusCargo(code: string | null): void {
  for (const mesh of boxMeshes) {
    const material = mesh.material as THREE.MeshStandardMaterial
    material.color.copy(mesh.userData.baseColor as THREE.Color)
    material.emissive.set(0x000000)
    material.emissiveIntensity = 1
    if (code === null) {
      material.opacity = 0.7
    } else if (mesh.userData.cargoCode === code) {
      material.opacity = 0.9
    } else {
      material.opacity = 0.12
      material.color.multiplyScalar(0.5)
    }
  }
}

/**
 * 与 viewer 的 handleIntersection 一致的高亮入口，另加描边、抬起、同类联动：
 * 命中货物 emissive 变红 + 红色描边 + 轻微上浮，同编码的一起提亮、其余淡出。
 */
function setHovered(mesh: THREE.Mesh | null): void {
  if (hoveredBox === mesh) return

  if (hoveredBox) {
    (hoveredBox.material as THREE.MeshStandardMaterial).emissive.set(0x000000)
    hoveredBox.userData.hoverEdges.visible = false
    hoveredBox.userData.targetY = hoveredBox.userData.baseY
    animatingBoxes.add(hoveredBox)
  }

  hoveredBox = mesh
  focusCargo(mesh ? (mesh.userData.cargoCode as string) : null)

  if (hoveredBox) {
    const material = hoveredBox.material as THREE.MeshStandardMaterial
    material.emissive.set(0xff0000)
    material.emissiveIntensity = 1
    hoveredBox.userData.hoverEdges.visible = true
    hoveredBox.userData.targetY = hoveredBox.userData.liftedY
    animatingBoxes.add(hoveredBox)
    syncActiveTip()
    emit('hovered', hoveredBox.userData.placement as Placement)
  } else {
    syncActiveTip()
    emit('hovered', null)
  }
}

function handleIntersection(): void {
  if (!camera || !pointerInside || !containerBox) {
    focusTarget = 0
    setHovered(null)
    return
  }
  raycaster.setFromCamera(pointer, camera)
  // S12：射线穿过车厢体积即进入聚焦（空车厢/货箱间隙同样触发）
  focusTarget = raycaster.ray.intersectBox(containerBox, focusHit) !== null ? 1 : 0
  if (boxMeshes.length === 0) {
    setHovered(null)
    return
  }
  // raycaster 按距离排序，第一个就是最靠近相机的货物
  const hits = raycaster.intersectObjects(boxMeshes, false)
  setHovered(hits.length ? (hits[0].object as THREE.Mesh) : null)
}

function onCanvasMouseMove(event: MouseEvent): void {
  updatePointer(event)
  handleIntersection()
}

/** 相机转动时重新命中，避免抬起动画期间每帧射线检测造成闪烁 */
function onControlsChange(): void {
  handleIntersection()
  renderScene()
}

function onCanvasMouseLeave(): void {
  pointerInside = false
  focusTarget = 0
  setHovered(null)
}

function onCanvasClick(event: MouseEvent): void {
  updatePointer(event)
  if (!camera) return
  raycaster.setFromCamera(pointer, camera)
  const hits = raycaster.intersectObjects(boxMeshes, false)
  selectedBox = hits.length ? (hits[0].object as THREE.Mesh) : null
  syncActiveTip()
  emit('selected', selectedBox ? (selectedBox.userData.placement as Placement) : null)
}

/** 把相机对准一个包围盒（viewer ThreeScene.fitCameraToBox 的等价实现） */
function fitCameraToBox(box: THREE.Box3, offset = 1.5, keepDirection = false): void {
  if (!camera || !controls) return
  const size = box.getSize(new THREE.Vector3())
  const center = box.getCenter(new THREE.Vector3())
  const maxDim = Math.max(size.x, size.y, size.z)
  const fov = (camera.fov * Math.PI) / 180
  const cameraZ = Math.abs(maxDim / 2 / Math.tan(fov / 2)) * offset
  const dir = keepDirection
    ? camera.position.clone().sub(controls.target)
    : new THREE.Vector3(-1, 0.6, 0.3)
  if (dir.lengthSq() < 1e-6) dir.set(-1, 0.6, 0.3)
  camera.position.copy(center).addScaledVector(dir.normalize(), cameraZ * 1.2)
  camera.lookAt(center)
  controls.target.copy(center)
  controls.update()
}

const VIEW_DIRS: Record<string, [number, number, number]> = {
  iso: [-1, 0.65, 0.85],
  top: [0, 1, 0.001],
  front: [0, 0.12, 1],
  side: [1, 0.12, 0],
  cabin: [0.85, 0.32, 1], // 尾门（开门端）低俯视
}

/** 视角预设：围绕整车/容器包围盒中心缓动切到标准机位 */
function setView(preset: 'iso' | 'top' | 'front' | 'side' | 'cabin' | 'reset'): void {
  if (!camera || !controls) return
  const size = currentBounds.getSize(new THREE.Vector3())
  const center = currentBounds.getCenter(new THREE.Vector3())
  const maxDim = Math.max(size.x, size.y, size.z)
  const fov = (camera.fov * Math.PI) / 180
  const dist = Math.abs(maxDim / 2 / Math.tan(fov / 2)) * 1.05
  const dir = VIEW_DIRS[preset === 'reset' ? 'iso' : preset]
  const targetPos = center.clone().add(new THREE.Vector3(...dir).normalize().multiplyScalar(dist))
  cancelAnimationFrame(viewAnim)
  const fromPos = camera.position.clone()
  const fromTarget = controls.target.clone()
  const start = performance.now()
  const step = (now: number) => {
    const t = Math.min(1, (now - start) / 360)
    const e = 1 - Math.pow(1 - t, 3)
    camera?.position.lerpVectors(fromPos, targetPos, e)
    controls?.target.lerpVectors(fromTarget, center, e)
    controls?.update()
    viewAnim = t < 1 ? requestAnimationFrame(step) : 0
  }
  viewAnim = requestAnimationFrame(step)
}

function renderScene(): void {
  if (!renderer || !scene || !camera) return
  if (focusBlend <= 0.001 || !sceneRT || !maskRT || !maskScene ||
      !compositeScene || !compositeCamera || !compositeMaterial) {
    renderer.setRenderTarget(null)
    renderer.render(scene, camera)
    return
  }
  // Pass 1：全场景 → sceneRT（线性 HDR）
  renderer.setRenderTarget(sceneRT)
  renderer.setClearColor(stageClearColor)
  renderer.render(scene, camera)
  // Pass 2：车厢代理盒 → maskRT（黑底白盒，与场景共用相机）
  renderer.setRenderTarget(maskRT)
  renderer.setClearColor(0x000000)
  renderer.render(maskScene, camera)
  // Pass 3：全屏合成（背景克制虚化 + 车厢外溢辉光 + toneMapping/sRGB）
  compositeMaterial.uniforms.uFocus.value = focusBlend
  renderer.setRenderTarget(null)
  renderer.render(compositeScene, compositeCamera)
}

/** 主题联动：只改背景/网格/坐标轴/地面/车漆/框架/光照属性，不重建场景、不重置相机 */
function applyStagePalette(): void {
  const colors = readStageColors()
  const dark = document.documentElement.dataset.theme === 'dark'
  const palette = dark ? STAGE_PALETTE.dark : STAGE_PALETTE.light
  stageClearColor.copy(colors.background)
  renderer?.setClearColor(stageClearColor)
  if (scene) scene.background = colors.background.clone()
  if (scene?.fog) scene.fog.color.copy(colors.background)
  if (stageGrid) {
    // GridHelper 用顶点色，material.color 无效，须改 color attribute
    const attr = stageGrid.geometry.getAttribute('color') as THREE.BufferAttribute
    const c = colors.grid
    for (let i = 0; i < attr.count; i++) attr.setXYZ(i, c.r, c.g, c.b)
    attr.needsUpdate = true
  }
  for (const axis of stageAxes) axis.setColor(colors.axis)
  if (stageGround) (stageGround.material as THREE.MeshStandardMaterial).color.setHex(palette.ground)
  if (frameMaterial) frameMaterial.color.setHex(palette.frame)
  if (cabinPaintMaterial) cabinPaintMaterial.color.setHex(palette.paint)
  if (hemiLight) hemiLight.intensity = palette.hemi
  if (mainLight) mainLight.intensity = palette.dir
  // S12：浅色高亮背景需更强的压暗/染色才能呈现同等聚焦层次，色相仍固定琥珀橙
  if (compositeMaterial) {
    compositeMaterial.uniforms.uBgDim.value = dark ? 0.86 : 0.72
    compositeMaterial.uniforms.uBgDesat.value = dark ? 0.22 : 0.34
    compositeMaterial.uniforms.uHaloStrength.value = dark ? 0.38 : 0.9
    compositeMaterial.uniforms.uGlowTint.value = dark ? 0 : 0.45
  }
  glowSleeveBase = dark ? 0.14 : 0.26
}

function applyStageTheme(): void {
  applyStagePalette()
  renderScene()
}

defineExpose({ fitCameraToBox, setView, reload: loadResult, setVehicle, setStageScope })

function animate(): void {
  frameId = window.requestAnimationFrame(animate)
  const now = performance.now()
  const dt = Math.min(0.05, Math.max(0, (now - lastFrameTime) / 1000))
  lastFrameTime = now
  controls?.update()

  // S12：聚焦淡入淡出（帧率无关），reduced-motion 下直接切换
  const reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (reduceMotion) {
    focusBlend = focusTarget
  } else {
    const tau = focusTarget > focusBlend ? 0.06 : 0.08
    focusBlend += (focusTarget - focusBlend) * (1 - Math.exp(-dt / tau))
    if (Math.abs(focusTarget - focusBlend) < 0.002) focusBlend = focusTarget
  }
  if (glowSleeveMaterial) {
    const pulse = reduceMotion ? 1 : 1 + 0.2 * Math.sin(now * 0.004)
    glowSleeveMaterial.opacity = focusBlend * glowSleeveBase * pulse
  }
  // 聚焦态连续低帧率时自动降低离屏 RT 分辨率
  if (focusBlend > 0.001 && dt > 0.04) {
    if (++slowFocusFrames >= 24 && focusRtScale > 0.6) {
      focusRtScale = 0.6
      slowFocusFrames = 0
      resizeFocusTargets()
    }
  } else {
    slowFocusFrames = 0
  }

  // 抬起 / 复位：对所有状态变化的货物做插值
  for (const mesh of animatingBoxes) {
    const target = mesh.userData.targetY as number
    const y = mesh.position.y
    if (Math.abs(target - y) < 0.05) {
      mesh.position.y = target
      animatingBoxes.delete(mesh)
    } else {
      mesh.position.y += (target - y) * 0.18
    }
  }

  // 呼吸脉冲：只作用于当前命中的货物（viewer 里预留的 delta 动画位置）
  if (hoveredBox) {
    (hoveredBox.material as THREE.MeshStandardMaterial).emissiveIntensity =
      1 + 0.6 * Math.sin(performance.now() * 0.005)
  }

  updateAnchoredTips()
  renderScene()
}

function handleResize(): void {
  const el = mountEl.value
  if (!el || !camera || !renderer) return
  const w = el.clientWidth || 1
  const h = el.clientHeight || 1
  camera.aspect = w / h
  camera.updateProjectionMatrix()
  renderer.setSize(w, h)
  resizeFocusTargets()
}

onMounted(() => {
  addScene()
  if (mountEl.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(handleResize)
    resizeObserver.observe(mountEl.value)
  }
  buildContent(DEFAULT_CONTAINER, [])
  renderScene()
  animate()
  void loadResult()

  // 主题切换由 html[data-theme] 驱动，监听属性变化刷新舞台配色
  themeObserver = new MutationObserver(() => applyStageTheme())
  themeObserver.observe(document.documentElement, {
    attributes: true,
    attributeFilter: ['data-theme'],
  })
})

onBeforeUnmount(() => {
  window.cancelAnimationFrame(frameId)
  window.cancelAnimationFrame(viewAnim)
  resizeObserver?.disconnect()
  themeObserver?.disconnect()
  controls?.removeEventListener('change', onControlsChange)
  controls?.dispose()
  renderer?.domElement.removeEventListener('click', onCanvasClick)
  renderer?.domElement.removeEventListener('mousemove', onCanvasMouseMove)
  renderer?.domElement.removeEventListener('mouseleave', onCanvasMouseLeave)
  clearContent()
  sceneRT?.dispose()
  maskRT?.dispose()
  sceneRT = null
  maskRT = null
  maskBox?.geometry.dispose()
  ;(maskBox?.material as THREE.Material | undefined)?.dispose()
  maskBox = null
  maskScene = null
  compositeScene?.traverse((obj) => (obj as THREE.Mesh).geometry?.dispose())
  compositeMaterial?.dispose()
  compositeMaterial = null
  compositeScene = null
  compositeCamera = null
  if (scene) disposeScene(scene)
  if (renderer) {
    renderer.dispose()
    renderer.domElement.remove()
  }
  scene = null
  camera = null
  renderer = null
  controls = null
})
</script>

<template>
  <div ref="mountEl" class="three-mount">
    <div
      v-if="hoverTip.placement && hoverTip.visible"
      class="object-tip"
      :style="{ left: `${hoverTip.x}px`, top: `${hoverTip.y}px` }"
    >
      <div class="tip-inner">
        <div class="tip-head">
          <span class="tip-swatch" :style="{ background: hoverTip.color }" />
          <span class="tip-code">{{ hoverTip.placement.cargoCode }}</span>
          <span class="tip-index">#{{ hoverTip.placement.no }}</span>
        </div>
        <div class="tip-section-label">当前位置 <span>cm</span></div>
        <div class="tip-coords">
          <div class="coord"><span class="axis">X</span><b>{{ Math.round(hoverTip.placement.x) }}</b></div>
          <div class="coord"><span class="axis">Y</span><b>{{ Math.round(hoverTip.placement.y) }}</b></div>
          <div class="coord"><span class="axis">Z</span><b>{{ Math.round(hoverTip.placement.z) }}</b></div>
        </div>
        <div class="tip-foot">
          <span>尺寸</span>
          <span class="mono">{{ Math.round(hoverTip.placement.length) }} × {{ Math.round(hoverTip.placement.width) }} × {{ Math.round(hoverTip.placement.height) }}</span>
        </div>
      </div>
    </div>
    <div
      v-if="summaryTip.visible"
      class="summary-tip"
      :style="{ left: `${summaryTip.x}px`, top: `${summaryTip.y}px` }"
    >
      <span class="sum-code">{{ summaryData.code }}</span>
      <span>{{ summaryData.count }} 件</span>
      <span class="sum-pct">{{ summaryData.pct }}%</span>
      <span class="sum-level">{{ summaryData.level }}</span>
    </div>
  </div>
</template>

<style scoped>
.three-mount {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: var(--canvas, #263238);
}
.three-mount :deep(canvas) {
  display: block;
}

/* S8：按货物世界坐标投影锚定的信息面板，底边指示线指向货物顶面中心 */
.object-tip {
  position: absolute;
  z-index: 10;
  width: 196px;
  pointer-events: none;
  transform: translate(-50%, -100%);
  will-change: left, top;
}
.object-tip::after {
  content: "";
  position: absolute;
  left: 50%;
  top: 100%;
  width: 1px;
  height: 12px;
  background: linear-gradient(var(--tooltip-accent), transparent);
}
.object-tip::before {
  content: "";
  position: absolute;
  left: 50%;
  bottom: -15px;
  width: 5px;
  height: 5px;
  transform: translateX(-50%) rotate(45deg);
  border: 1px solid var(--tooltip-accent);
  background: var(--tooltip-bg);
}
.summary-tip {
  position: absolute;
  z-index: 9;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 4px 9px;
  white-space: nowrap;
  transform: translate(-50%, -100%);
  background: rgba(11, 15, 22, .88);
  color: #e2e8f0;
  border: 1px solid rgba(148, 163, 184, .3);
  box-shadow: 0 6px 18px rgba(0, 0, 0, .35);
  font: 10px var(--mono);
  pointer-events: none;
}
.summary-tip::after {
  content: "";
  position: absolute;
  left: 50%;
  top: 100%;
  width: 1px;
  height: 12px;
  background: linear-gradient(#fbbf24, transparent);
}
.sum-code, .sum-pct { color: #fbbf24; font-weight: 700; }
.sum-level {
  padding: 1px 5px;
  background: rgba(245, 158, 11, .16);
  border: 1px solid rgba(245, 158, 11, .4);
  color: #fbbf24;
  font-size: 9px;
}
.tip-inner {
  background: var(--tooltip-bg);
  color: var(--tooltip-fg);
  border: 1px solid rgba(148, 163, 184, .28);
  border-radius: var(--r);
  padding: 9px 11px 10px;
  box-shadow: 0 10px 28px rgba(0, 0, 0, .38), 0 2px 6px rgba(0, 0, 0, .3);
  animation: tip-in .18s cubic-bezier(.16, 1, .3, 1) both;
  position: relative;
  overflow: hidden;
}
/* 顶部细色条：延续工作台的品牌强调色，货物类别色由 swatch 单独编码，避免重复 */
.tip-inner::before {
  content: "";
  position: absolute;
  inset: 0 auto 0 0;
  width: 3px;
  background: var(--tooltip-accent);
}
@keyframes tip-in {
  from { opacity: 0; transform: translateY(5px) scale(.97); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}

.tip-head {
  display: flex;
  align-items: baseline;
  gap: 7px;
  padding: 1px 0 8px;
  margin-bottom: 8px;
  border-bottom: 1px solid rgba(148, 163, 184, .2);
}
.tip-swatch {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex: none;
  align-self: center;
  box-shadow: 0 0 0 2px rgba(255, 255, 255, .14);
}
.tip-code {
  font-size: 13px;
  font-weight: 650;
  letter-spacing: .01em;
}
.tip-index {
  margin-left: auto;
  font: 500 10px var(--mono);
  color: var(--tooltip-accent);
  opacity: .85;
}
.tip-section-label {
  display: flex;
  justify-content: space-between;
  font-size: 10px;
  letter-spacing: .04em;
  color: var(--tooltip-fg);
  opacity: .55;
  margin-bottom: 6px;
}
.tip-section-label span {
  font-family: var(--mono);
  opacity: .8;
}
.tip-coords {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 5px;
  margin-bottom: 9px;
}
.coord {
  display: flex;
  flex-direction: column;
  gap: 3px;
  background: rgba(148, 163, 184, .1);
  border-radius: var(--r-sm);
  padding: 5px 6px;
}
.coord .axis {
  font: 600 9px var(--mono);
  color: var(--tooltip-accent);
  letter-spacing: .06em;
}
.coord b {
  font: 600 14px var(--mono);
  font-variant-numeric: tabular-nums;
  line-height: 1;
}
.tip-foot {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  padding-top: 8px;
  border-top: 1px solid rgba(148, 163, 184, .2);
  font-size: 10px;
  opacity: .72;
}
.tip-foot .mono {
  font-size: 11px;
  opacity: 1;
}
</style>
