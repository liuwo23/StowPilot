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
import { onBeforeUnmount, onMounted, shallowRef } from 'vue'
import { invoke } from '@tauri-apps/api/core'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'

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

// 场景常量（与 viewer/ThreeScene.js 一致）
const BACKGROUND = '#263238'
const GRID_SPACING = 10

// 容器样式常量（与 viewer/src/api.ts 一致）
const CONTAINER_BOX_COLOR = 0x888888
const CONTAINER_BOX_OPACITY = 0.15
const CONTAINER_EDGE_COLOR = 0x444444
const CONTAINER_LOAD_EDGE_COLOR = 0x42a5f5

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

/** 与 viewer 的 MemoryColorScheme 类似：同一货物编码固定用同一种颜色 */
function cargoColor(code: string): THREE.Color {
  // FNV-1a + avalanche，避免 CO1/CO2/... 这类连续编码落到相邻色相
  let hash = 2166136261
  for (let i = 0; i < code.length; i++) {
    hash = Math.imul(hash ^ code.charCodeAt(i), 16777619)
  }
  hash ^= hash >>> 16
  hash = Math.imul(hash, 0x7feb352d)
  hash ^= hash >>> 15
  hash = Math.imul(hash, 0x846ca68b)
  hash ^= hash >>> 16
  const hue = (hash >>> 0) / 4294967296
  return new THREE.Color().setHSL(hue, 0.65, 0.55, THREE.SRGBColorSpace)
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

  const boxGeometry = new THREE.BoxGeometry(spec.dy, spec.dz, spec.dx)
  const boxMaterial = new THREE.MeshPhongMaterial({
    color: CONTAINER_BOX_COLOR,
    opacity: CONTAINER_BOX_OPACITY,
    transparent: true,
    depthWrite: false,
  })
  const box = new THREE.Mesh(boxGeometry, boxMaterial)
  box.userData = { type: 'container' }

  const edges = new THREE.LineSegments(
    new THREE.EdgesGeometry(boxGeometry),
    new THREE.LineBasicMaterial({ color: CONTAINER_EDGE_COLOR }),
  )
  edges.userData = { type: 'container' }
  group.add(box, edges)

  // viewer 的 containerLoad 线框；用固定色代替随机色，避免刷新时颜色跳动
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
    opacity: 0.7,
    metalness: 0.2,
    roughness: 1,
    transparent: true,
    polygonOffset: true,
    polygonOffsetFactor: 1,
    polygonOffsetUnits: 1,
  })
  const mesh = new THREE.Mesh(geometry, material)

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
      material.forEach((m) => m.dispose())
    } else if (material) {
      material.dispose()
    }
  })
}

function clearContent(): void {
  setHovered(null)
  animatingBoxes.clear()
  if (!contentGroup || !scene) return
  scene.remove(contentGroup)
  disposeScene(contentGroup)
  contentGroup = null
  boxMeshes = []
}

/** 重建箱体 + 货物 + 网格坐标轴，并把相机对准当前容器 */
function buildContent(spec: ContainerSpec, placements: Placement[]): CargoStat[] {
  if (!scene) return []
  clearContent()

  contentGroup = new THREE.Group()
  const { group, loadGroup, offsets } = createContainerGroup(spec)
  contentGroup.add(group)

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

  // viewer: 网格尺寸 = max(容器 y, 容器 x) + 3 格间距，0x42a5f5
  const gridSize = Math.max(spec.dy, spec.dx) + GRID_SPACING * 3
  const grid = new THREE.GridHelper(
    gridSize,
    Math.round(gridSize / GRID_SPACING),
    0x42a5f5,
    0x42a5f5,
  )
  grid.position.set(gridSize / 2 - GRID_SPACING, 0, gridSize / 2 - GRID_SPACING)
  contentGroup.add(grid)

  // viewer 用白色 ArrowHelper 画容器 Y / X 轴
  const origin = new THREE.Vector3(-GRID_SPACING - 1, 0, -GRID_SPACING - 1)
  const yAxis = new THREE.ArrowHelper(
    new THREE.Vector3(1, 0, 0), origin, spec.dy + GRID_SPACING, 0xffffff, 1, 1,
  )
  const xAxis = new THREE.ArrowHelper(
    new THREE.Vector3(0, 0, 1), origin, spec.dx + GRID_SPACING, 0xffffff, 1, 1,
  )
  contentGroup.add(yAxis, xAxis)

  scene.add(contentGroup)
  fitCameraToBox(
    new THREE.Box3(new THREE.Vector3(0, 0, 0), new THREE.Vector3(spec.dy, spec.dz, spec.dx)),
    1.0,
  )
  handleIntersection()

  return [...statsMap.values()]
}

function addScene(): void {
  const el = mountEl.value
  if (!el) return

  const width = el.clientWidth || 1
  const height = el.clientHeight || 1

  scene = new THREE.Scene()
  renderer = new THREE.WebGLRenderer({ antialias: true, powerPreference: 'high-performance' })
  renderer.setClearColor(BACKGROUND)
  renderer.setSize(width, height)
  renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2))
  el.appendChild(renderer.domElement)

  camera = new THREE.PerspectiveCamera(80, width / height, 0.1, 100000)
  camera.position.set(-50, 50, -50)

  controls = new OrbitControls(camera, renderer.domElement)
  controls.enableDamping = true
  controls.dampingFactor = 0.25
  controls.enableZoom = true
  controls.autoRotate = false
  controls.addEventListener('change', onControlsChange)

  scene.add(new THREE.AmbientLight(0xffffff, 0.6))
  renderer.domElement.addEventListener('click', onCanvasClick)
  renderer.domElement.addEventListener('mousemove', onCanvasMouseMove)
  renderer.domElement.addEventListener('mouseleave', onCanvasMouseLeave)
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
    emit('hovered', hoveredBox.userData.placement as Placement)
  } else {
    emit('hovered', null)
  }
}

function handleIntersection(): void {
  if (!camera || !pointerInside || boxMeshes.length === 0) {
    setHovered(null)
    return
  }
  raycaster.setFromCamera(pointer, camera)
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
  setHovered(null)
}

function onCanvasClick(event: MouseEvent): void {
  updatePointer(event)
  if (!camera) return
  raycaster.setFromCamera(pointer, camera)
  const hits = raycaster.intersectObjects(boxMeshes, false)
  emit('selected', hits.length ? (hits[0].object.userData.placement as Placement) : null)
}

/** 把相机对准一个包围盒（viewer ThreeScene.fitCameraToBox 的等价实现） */
function fitCameraToBox(box: THREE.Box3, offset = 1.5): void {
  if (!camera || !controls) return
  const size = box.getSize(new THREE.Vector3())
  const center = box.getCenter(new THREE.Vector3())
  const maxDim = Math.max(size.x, size.y, size.z)
  const fov = (camera.fov * Math.PI) / 180
  const cameraZ = Math.abs(maxDim / 2 / Math.tan(fov / 2)) * offset
  // 沿用 viewer 的距离公式；长条容器把 z 方向偏移改小、改为正侧，避免沿长轴俯视
  camera.position.set(center.x - cameraZ, center.y + cameraZ * 0.6, center.z + cameraZ * 0.3)
  camera.lookAt(center)
  controls.target.copy(center)
  controls.update()
}

function renderScene(): void {
  if (renderer && scene && camera) renderer.render(scene, camera)
}

defineExpose({ fitCameraToBox, reload: loadResult })

function animate(): void {
  frameId = window.requestAnimationFrame(animate)
  controls?.update()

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
})

onBeforeUnmount(() => {
  window.cancelAnimationFrame(frameId)
  resizeObserver?.disconnect()
  controls?.removeEventListener('change', onControlsChange)
  controls?.dispose()
  renderer?.domElement.removeEventListener('click', onCanvasClick)
  renderer?.domElement.removeEventListener('mousemove', onCanvasMouseMove)
  renderer?.domElement.removeEventListener('mouseleave', onCanvasMouseLeave)
  clearContent()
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
  <div ref="mountEl" class="three-mount" />
</template>

<style scoped>
.three-mount {
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: #263238;
}
.three-mount :deep(canvas) {
  display: block;
}
</style>
