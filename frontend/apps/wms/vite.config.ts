import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'
import { vendorChunks } from '@fleex/ui-shell/vendor-chunks'

// A22 分包：Element Plus / Vue 生态拆 vendor chunk（口径见 ui-shell vendor-chunks）
export default defineConfig({
  plugins: [vue()],
  server: { port: 5175 },
  build: {
    rollupOptions: {
      output: { manualChunks: vendorChunks },
    },
  },
})
