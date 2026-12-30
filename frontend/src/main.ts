import { createApp } from 'vue'
import { createPinia } from 'pinia'
// Element Plus base stylesheet (the library's `:root` defaults). It must stay
// imported before `tokens.css`, otherwise the token mapping loses to the
// defaults that every component stylesheet pulls in.
import 'element-plus/theme-chalk/base.css'
import '@/styles/tokens.css'
import '@/styles/app.css'

import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from '@/api/http'
import { installAutoHideScrollbars } from '@/utils/autoHideScrollbars'
import { useAuthStore } from '@/stores/auth'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

const auth = useAuthStore(pinia)
setUnauthorizedHandler(() => {
  auth.logout()
  if (router.currentRoute.value.name !== 'login') {
    router.push({ name: 'login' })
  }
})

// Scrollbars are painted transparent by `styles/app.css`; this reveals them
// only while a container is scrolling.
installAutoHideScrollbars()

app.mount('#app')
