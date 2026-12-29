import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// 이 프로젝트는 "편집기에서 열기" 기능을 쓰지 않습니다.
// 다른 사이트가 localhost로 호출해 PC의 프로그램을 실행시키는 통로가 될 수 있어 막습니다.
const blockOpenInEditor = {
  name: 'block-open-in-editor',
  configureServer(server) {
    server.middlewares.use('/__open-in-editor', (_req, res) => {
      res.statusCode = 403
      res.end()
    })
  },
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [blockOpenInEditor, react()],
})
