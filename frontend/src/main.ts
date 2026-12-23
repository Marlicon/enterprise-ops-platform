import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import App from './App.vue'
import { router } from './router'
import { useSessionStore } from './stores/session'
import './styles/main.css'

const app = createApp(App)
app.use(ElementPlus)
app.use(router)
app.mount('#app')

window.addEventListener('auth:expired', () => {
  const session = useSessionStore()
  session.signOut()
  void router.push({ name: 'login', query: { reason: 'expired' } })
})
