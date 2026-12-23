import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

// Статика раздаётся из корня (base '/'); /api проксируется в shop-api
// (docs/architecture.md, §10 и §2: web → shop-api по /api/*).
export default defineConfig({
  base: '/',
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
  build: {
    outDir: 'dist',
  },
  test: {
    environment: 'jsdom',
    setupFiles: './src/test/setup.ts',
    css: false,
  },
});
