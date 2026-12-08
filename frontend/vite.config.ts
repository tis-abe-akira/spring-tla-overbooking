import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { tanstackRouter } from '@tanstack/router-plugin/vite';

const naiveTarget = process.env.VITE_NAIVE_API_TARGET ?? 'http://localhost:8081';
const guardedTarget = process.env.VITE_GUARDED_API_TARGET ?? 'http://localhost:8082';
const frontendPort = process.env.FRONTEND_PORT ? Number(process.env.FRONTEND_PORT) : 5173;

export default defineConfig({
  plugins: [
    tanstackRouter({
      target: 'react',
      autoCodeSplitting: true,
      routeFileIgnorePattern: '\\.test\\.tsx?$',
    }),
    react(),
  ],
  server: {
    port: frontendPort,
    proxy: {
      '/api/naive': {
        target: naiveTarget,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/naive/, '/api'),
      },
      '/api/guarded': {
        target: guardedTarget,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api\/guarded/, '/api'),
      },
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
  },
});
