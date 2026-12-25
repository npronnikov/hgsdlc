/// <reference types="vitest" />
import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';
import { gzipSync } from 'node:zlib';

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

function entryBudget(): Plugin {
  return {
    name: 'entry-budget',
    apply: 'build',
    generateBundle(_options, bundle) {
      const visited = new Set<string>();
      let rawBytes = 0;
      let gzipBytes = 0;
      const visit = (name: string): void => {
        if (visited.has(name)) return;
        const chunk = bundle[name];
        if (!chunk || chunk.type !== 'chunk') return;
        visited.add(name);
        rawBytes += Buffer.byteLength(chunk.code);
        gzipBytes += gzipSync(chunk.code).length;
        if (Object.keys(chunk.modules).some((id) => id.includes('/node_modules/@dbml/core/'))) {
          this.error(`DBML parser is present in the initial JS graph: ${name}`);
        }
        chunk.imports.forEach(visit);
      };
      for (const chunk of Object.values(bundle)) {
        if (chunk.type === 'chunk' && chunk.isEntry) visit(chunk.fileName);
      }
      // The lazy DBML/assistant/setup build measured ~1.70 MB raw and ~0.52 MB gzip.
      this.info(`Initial JS: ${rawBytes} bytes, gzip: ${gzipBytes} bytes (${visited.size} chunks)`);
      if (rawBytes > 2_100_000 || gzipBytes > 650_000) {
        this.error('Initial JS exceeds the 2.1 MB raw / 0.65 MB gzip budget');
      }
    },
  };
}

export default defineConfig({
  base,
  plugins: [react(), entryBudget()],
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
    // Бюджет теста не может быть меньше бюджета его же waitFor/findBy (asyncUtilTimeout = 20с
    // в test-setup.ts). Дефолтных 5с не хватает тяжёлым antd-страницам (2–3с на тихой машине),
    // когда параллельно идёт сборка: ложное падение теста рвёт и соседние тесты файла.
    testTimeout: 20_000,
  },
});
