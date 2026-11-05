/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';

// Dev/preview стенды на кастомных портах (можно переопределить через env).
const apiTarget = process.env.VITE_API_TARGET || 'http://127.0.0.1:8080';
const devPort = Number(process.env.VITE_DEV_PORT) || 5173;
const previewPort = Number(process.env.VITE_PREVIEW_PORT) || 4173;

const src = (p: string) => fileURLToPath(new URL(`./src/${p}`, import.meta.url));

// База './' (относительная): дистрибутив не привязан к корню домена — один и тот
// же билд работает и в корне, и под любым префиксом reverse-proxy (например
// url.ru/ui/path/). Ассеты получают относительные URL, а API-префикс './api'
// (см. src/shared/api/request.ts) браузер резолвит от адреса страницы.
const base = './';

export default defineConfig({
  base,
  plugins: [react()],
  optimizeDeps: {
    include: [
      // yaml-воркер monaco-yaml тянет CJS-транзитивы (path-browserify): без
      // пре-bandle vite-dev отдаёт их как есть и воркер падает на загрузке
      'monaco-yaml/yaml.worker.js',
    ],
  },
  resolve: {
    alias: {
      '@shared': src('shared'),
      '@domains': src('domains'),
      '@app': src('app'),
      // monaco-worker-manager@2 (через monaco-yaml) импортирует старый ESM-путь.
      // Monaco 0.56 экспортирует тот же worker только через новый subpath.
      'monaco-editor/esm/vs/editor/editor.worker.js': 'monaco-editor/editor/editor.worker.js',
    },
  },
  server: {
    host: '127.0.0.1',
    port: devPort,
    proxy: { '/api': apiTarget },
  },
  preview: {
    host: '127.0.0.1',
    port: previewPort,
    proxy: { '/api': apiTarget },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
    globals: false,
    // AntD form/modal tests do many userEvent + waitFor rounds; under the
    // parallel load of the full suite the 5s default intermittently expires.
    testTimeout: 15000,
  },
});
