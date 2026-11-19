import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  // ⚠️ 必须是相对路径：Electron 生产环境用 file:// 加载 dist/index.html，
  // 绝对路径 /assets/... 会 404 白屏
  base: './',
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    // 监听所有网卡，局域网内其他机器（测试同事）可通过 http://<本机IP>:5173 访问。
    // 只监听 127.0.0.1 时外部访问会被拒绝。
    host: '0.0.0.0',
    port: 5173,
    // 端口被占用时直接报错，避免悄悄改用 5174 导致分享出去的地址失效
    strictPort: true,
    open: false,
    // 开发期直连本地服务端（local profile 默认 8099），避免浏览器 CORS 预检。
    // 注意：这里转发的是 dev server 所在机器，外部访问者无需能连到 8099。
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8099',
        changeOrigin: true,
      },
    },
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
})
