import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Tauri 约定：Vite 开发服务器固定 1420 端口，HMR 也走同一端口，
// 这样 WebView 只需加载一个 origin，避免混合内容/CDN 问题。
const host = process.env.TAURI_DEV_HOST

export default defineConfig({
  plugins: [vue()],

  clearScreen: false,
  server: {
    port: 1420,
    strictPort: true,
    host: host || false,
    hmr: host
      ? {
          protocol: 'ws',
          host,
          port: 1421,
        }
      : undefined,
    watch: {
      // 忽略 Rust 源码变更，避免 cargo build 时 Vite 无意义地全量刷新
      ignored: ['**/src-tauri/**'],
    },
  },
})
