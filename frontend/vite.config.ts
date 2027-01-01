import { readFileSync } from 'node:fs'
import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import ElementPlus from 'unplugin-element-plus/vite'

/*
 * The application version has one home: `package.json`. Reading it here keeps
 * the About page from drifting away from the package metadata; the value is
 * replaced at build time as `__APP_VERSION__` (declared in `env.d.ts`).
 */
const packageJson = JSON.parse(
  readFileSync(fileURLToPath(new URL('./package.json', import.meta.url)), 'utf8'),
) as { version: string }

// https://vite.dev/config/
export default defineConfig({
  define: {
    __APP_VERSION__: JSON.stringify(packageJson.version),
  },
  plugins: [
    vue(),
    vueDevTools(),
    // Resolve `<el-*>` in templates (and `v-loading`) to `element-plus/es` plus
    // that component's stylesheet, so the bundle only carries what is used.
    Components({ resolvers: [ElementPlusResolver()] }),
    // Same for `import { ElMessage } from 'element-plus'` in script blocks.
    // The plugin's types declare the options argument as required; defaults apply.
    ElementPlus({}),
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
})
