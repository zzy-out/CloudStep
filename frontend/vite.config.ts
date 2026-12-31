import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'LMS_')
  const target = 'http://127.0.0.1:' + (env.LMS_PORT || '8080')
  const proxy = { '/api': { target }, '/ws': { target, ws: true } }
  return { plugins: [vue()], server: { proxy }, preview: { proxy } }
})
