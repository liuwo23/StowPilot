# 装柜桌面应用（Tauri 2 + Vue 3 + TypeScript）

基于 Tauri 2 的桌面应用骨架，前端用 Vue 3 + TypeScript + Vite。
与 Java 装箱程序物理隔离，后续可通过 Tauri command 调用本地 Java jar。

## 技术栈

| 层 | 技术 |
|---|---|
| 桌面壳 | Tauri 2（Rust） |
| 前端 | Vue 3 `<script setup lang="ts">` |
| 3D 展示 | Three.js 0.180（移植自 `3dbinpacking-origin/visualizer/viewer/src/ThreeScene.js`） |
| 构建 | Vite 7 + TypeScript 5 |
| 包管理 | npm |

## 环境要求

- Node.js 20+（当前 22.22.2）
- Rust 1.77+（当前 1.99.1）
- Windows 上还需 [WebView2](https://developer.microsoft.com/microsoft-edge/webview2/)（Win11 自带）、
  Microsoft C++ Build Tools（安装 Rust 时已提示）

## 命令

```powershell
# 安装依赖（首次）
npm install

# 开发：启动桌面窗口，含热更新（首次会编译 Rust，约几分钟）
npm run tauri dev

# 仅调试网页前端（不开桌面窗口，端口 1420）
npm run dev

# 类型检查 + 前端构建
npm run build

# 打包安装包（.msi / .exe）
npm run tauri build
```

### 一键启动脚本（推荐）

```powershell
.\dev.ps1              # 自动清理残留进程 + 启动 tauri dev
.\dev.ps1 -WebOnly     # 只启动 Vite 网页调试（秒级，不开桌面窗口）
.\dev.ps1 -NoClean     # 跳过清理，直接启动
```

脚本会按**精确路径**识别本项目的 `zhuanggui-tauri.exe`（不误伤同名程序），
先尝试优雅关闭、超时才强制结束；随后释放 1420 端口，确认资源真的释放后才启动。
这能避免 `os error 32`（DLL 被锁定）和端口占用导致的重复全量编译。

若 PowerShell 提示脚本执行被禁止，用 `powershell -ExecutionPolicy Bypass -File .\dev.ps1` 运行。

> PowerShell 中若 `npm` 报"无法识别"，用 `.\` 前缀或先确认 Node 已加入 PATH；
> 与 `run.bat` 的情况相同。

### 关于启动速度（重要）

`npm run tauri dev` 首启动慢是正常现象，耗时构成：

| 阶段 | 首次 | 之后 |
|---|---|---|
| Vite 冷启动 | ~7 秒 | ~1-2 秒 |
| Cargo 编译 | **12 分钟**（数百个 crate） | 增量编译约 30-60 秒 |
| WebView 启动 | ~1 秒 | ~1 秒 |

提速建议：

1. **不要每次用 VS Code 的 F5 调试按钮**——它会重启整条链（Vite + Cargo），
   日志里每个 "Debugger attached" 就是一次附加。改前端代码时直接用终端跑一次
   `npm run tauri dev`，Vite 热更新会让改动即时生效，无需重启。
2. **重启前确认旧进程已关闭**。如果 `zhuanggui-tauri.exe` 还在运行，它会锁住
   `zhuanggui_tauri_lib.dll`，导致 cargo 增量编译报 `os error 32` 并从头重来。
   关窗口后可用 `tasklist | findstr zhuanggui` 确认没有残留进程。
3. **`target/` 目录（约 3.5GB）是编译缓存，不要删除**——删了就要再花 12 分钟全量编译。
4. 只改前端（Vue/Three.js）时，可以只跑 `npm run dev` 在浏览器里调试，秒级启动，
   完全绕过 Rust 编译。

## 目录结构

```
tauri-app/
├── src/                    # Vue 前端
│   ├── App.vue             # 首页（3D 展示框 + 操作提示）
│   ├── main.ts             # 入口
│   ├── styles.css          # 全局样式
│   └── components/
│       └── ThreeViewer.vue # Three.js 场景 + 容器/货物渲染 + 点击拾取
├── src-tauri/              # Rust 后端
│   ├── src/
│   │   ├── lib.rs          # load_packing_result（读 CSV）+ Builder
│   │   └── main.rs         # 桌面端入口，仅调用 lib::run()
│   ├── icons/              # 全平台图标（由 app-icon.svg 生成）
│   ├── tauri.conf.json     # Tauri 配置（窗口、打包、devUrl）
│   └── Cargo.toml
├── index.html
├── vite.config.ts          # Vite + 1420 端口 + 忽略 src-tauri 监听
├── tsconfig.json
└── package.json
```

## 前后端通信

前端通过 `invoke` 调用 Rust command，类型安全：

```ts
import { invoke } from '@tauri-apps/api/core'
const msg = await invoke<string>('greet', { name: 'Vue' })
```

Rust 侧在 `src-tauri/src/lib.rs` 定义并注册：

```rust
#[tauri::command]
fn greet(name: &str) -> String { format!("你好，{name}！") }

tauri::Builder::default()
    .invoke_handler(tauri::generate_handler![greet])
```

## 装箱结果渲染

首页 `App.vue` 的 480px 展示框内嵌 `ThreeViewer.vue`。启动时前端 `invoke('load_packing_result')`，
Rust 侧读取 `3dbinpacking/3dbinpacking/out/result.csv`，解析成容器尺寸 + 每件货物的
`X/Y/Z/Length/Width/Height`，返回给 Vue 渲染：

- 容器按 viewer 参数绘制：半透明 `0x888888/0.15` 体积 + `0x444444` 深色边线 + 装载区线框；
- 每件货物按 viewer 的 Box 分支绘制：`MeshStandardMaterial`（`opacity 0.7 / metalness 0.2 /
  roughness 1`）与 `BoxGeometry(dy, dz, dx)`；同一 `CargoCode` 用同一种颜色（对应 viewer 的
  `MemoryColorScheme`）；
- 坐标映射与 viewer 一致：three.js 的 x/y/z = 货物/容器的 dy/dz/dx；
- 鼠标悬停货物时按 viewer 的 `handleIntersection()` 逻辑高亮，叠加四种反馈：
  红色描边（`EdgesGeometry`，同 viewer 的 invalid placement）、`emissive` 变红并做呼吸脉冲、
  货物轻微上浮（lerp 动画）、同 `CargoCode` 的货物一起提亮而其余淡出；
  左上角显示该件货物信息卡。点击货物则固定在右上角显示编码、序号、位置和实际摆放尺寸。
  下方显示容器、利用率和货物图例。

CSV 路径默认从当前目录逐级向上找 `3dbinpacking/3dbinpacking/out/result.csv`，
也可通过 command 参数 `path` 或环境变量 `ZHUANGGUI_RESULT_CSV` 指定。
只在浏览器里跑 `npm run dev` 时没有 Tauri IPC，页面会停在空箱体预览。

`ThreeViewer.vue` 通过 `defineExpose` 暴露了 `fitCameraToBox(box)` 和 `reload()`。

## 后续接入 Java 装箱程序

推荐在 Rust 侧新增 command，用 `std::process::Command` 调用工作区里的
`3dbinpacking/3dbinpacking/run.bat`（或 jar），把 CSV 路径传进去，
读取结果 CSV 后以结构化 JSON 返回给 Vue。这样前端不直接碰文件系统，
符合"前端只做展示、后端编排外部进程"的分层原则。

注意 Windows 下调用 jar 同样需要带三个 UTF-8 编码参数，
并在调用时设置控制台代码页，否则中文输出乱码。
