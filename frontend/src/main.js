import { createApp } from 'vue'
import App from './App.vue'
import { createApi } from './personal.js'
import './style.css'

let storage
try { storage = window.localStorage } catch { /* 此页面内仍可训练 */ }
createApi(storage).then(api => createApp(App, { api, storage }).mount('#app'))
