import { fileURLToPath } from 'node:url'
import { mergeConfig, defineConfig, configDefaults } from 'vitest/config'
import viteConfig from './vite.config.ts'

export default mergeConfig(
  viteConfig,
  defineConfig({
    test: {
      environment: 'jsdom',
      exclude: [...configDefaults.exclude, 'e2e/**'],
      root: fileURLToPath(new URL('./', import.meta.url)),
      // Node 26 exposes a global localStorage that is inert without
      // --localstorage-file and shadows jsdom's implementation. Disable it in
      // workers so tests get jsdom's localStorage/sessionStorage.
      execArgv: ['--no-experimental-webstorage'],
      server: {
        deps: {
          // The on-demand plugins add `element-plus/es/components/*/style/css`
          // imports to SFCs and script blocks. Native Node cannot import those
          // stylesheets, so Element Plus has to go through Vite in tests too.
          inline: ['element-plus'],
        },
      },
    },
  }),
)
