## [17:12] 动作: 产出装柜工作台开发方案文档
- 文件: docs/开发方案.md（313 行）
- 决策: 定义 PackingEngine 接口隔离本地 JS 算法与 Java jar；字段统一 Length/Width/Height；保留 Three.js 为主视图，SVG 降级；CSV 前端宽容解析 + P4 补 Rust 侧
- 依据: docs/ui 原型功能点 + src/App.vue / src-tauri/src/lib.rs / ThreeViewer.vue 实码核对
- 验证: 文档 12 节齐全、验收 A1-A6 覆盖、代码围栏配对、来源引用路径存在
