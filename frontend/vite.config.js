import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 三大模块统一入口：学生端 / 管理后台 / 数据大屏
// 代理规则与 docs/API契约.md §0.1 对齐：/api → api-gateway:8080；/ws → notification-service:8087（ADR-18 唯一 WS 持有者）
// 数据模式可由命令行注入：`VITE_DATA_MODE=mock pnpm run dev`。
// 这样做的原因：项目刻意不提交 .env 文件（避免把环境配置带进版本库），
// 而没有 .env 时 import.meta.env.VITE_DATA_MODE 读不到值，只能走 real。
// 用 define 把它显式钉进去，既不引入 env 文件，也能无后端演示。
const DATA_MODE = process.env.VITE_DATA_MODE || ''

export default defineConfig({
  define: DATA_MODE ? { 'import.meta.env.VITE_DATA_MODE': JSON.stringify(DATA_MODE) } : {},
  plugins: [vue()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  server: {
    port: 5173,
    // 默认只绑回环地址：不改环境变量时，局域网里其它设备连不进来。
    // 多设备访问必须显式设 VITE_DEV_HOST（例如 0.0.0.0），属于有意的部署选择——
    // 绑 0.0.0.0 等于同网段任意设备都能打开这个开发服务器，包括没有登录的设备。
    host: process.env.VITE_DEV_HOST || '127.0.0.1',
    // HMR 的 websocket 地址不写死：让客户端按「浏览器当前地址」回连。
    // 写死 localhost 时，别的设备打开 http://<局域网IP>:5173 会去连它自己的 localhost，
    // 页面能开、热更新一直连不上，现象是「改了代码不刷新」而不报错，排查成本很高。
    // 端口与页面同源，故不单独指定 clientPort；只有反向代理换了外部端口才需要传 VITE_DEV_HMR_PORT。
    hmr: process.env.VITE_DEV_HMR_PORT
      ? { clientPort: Number(process.env.VITE_DEV_HMR_PORT) }
      : true,
    proxy: {
      '/api': { target: process.env.VITE_GATEWAY || 'http://localhost:8080', changeOrigin: true },
      '/ws': { target: process.env.VITE_WS_TARGET || 'ws://localhost:8087', ws: true, changeOrigin: true }
    }
  },
  build: {
    chunkSizeWarningLimit: 1600,
    rollupOptions: {
      output: {
        // 3D 星图用自研 Three.js 场景替代了 G6 2D 画布，分包随之从 g6 改为 three
        manualChunks: { echarts: ['echarts'], three: ['three'], element: ['element-plus'] }
      }
    }
  }
})
