import {defineConfig, loadEnv} from 'vite';

// 백엔드 API는 /auth, /orders, /stocks, /users, 소켓은 /ws에 있다. 개발 서버는 같은 출처로 보이도록 프록시한다.
// 소켓 핸드셰이크는 Origin을 검사하므로(vstock.websocket.allowed-origins) http://localhost:5173으로 접속한다.
export default defineConfig(({mode}) => {
  const env = loadEnv(mode, process.cwd(), '');
  const target = env.VITE_API_TARGET || 'http://localhost:8080';
  const http = {target, changeOrigin: false};
  return {
    build: {outDir: 'dist', emptyOutDir: true},
    server: {
      host: 'localhost',
      port: 5173,
      strictPort: true,
      proxy: {
        '/auth': http,
        '/orders': http,
        '/stocks': http,
        '/users': http,
        '/ws': {...http, ws: true},
      },
    },
  };
});
