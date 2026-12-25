import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [vue()],
  // vue-i18n must not use eval: the Content-Security-Policy forbids it.
  define: { __INTLIFY_JIT_COMPILATION__: true, __VUE_I18N_LEGACY_API__: false, __VUE_I18N_FULL_INSTALL__: true, __INTLIFY_PROD_DEVTOOLS__: false },
  build: { assetsInlineLimit: 0 },
  server: { proxy: { '/api': 'http://localhost:8090' } },
})
