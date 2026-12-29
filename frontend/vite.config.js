import {defineConfig, loadEnv} from 'vite';

// 백엔드 API는 /auth, /competitions, /market-hours, /orders, /stocks, /users, 실시간 스트림(SSE)은 /stream에 있다. 개발 서버는 같은 출처로 보이도록 프록시한다.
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
        '/competitions': http,
        '/market-hours': http,
        '/orders': http,
        '/stocks': http,
        '/users': http,
        '/stream': http,
      },
    },
  };
});
