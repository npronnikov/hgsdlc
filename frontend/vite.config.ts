/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { fileURLToPath, URL } from 'node:url';

// Dev/preview стенды на кастомных портах (можно переопределить через env).
const apiTarget = process.env.VITE_API_TARGET || 'http://localhost:8080';
const devPort = Number(process.env.VITE_DEV_PORT) || 5173;
const previewPort = Number(process.env.VITE_PREVIEW_PORT) || 4173;

const src = (p: string) => fileURLToPath(new URL(`./src/${p}`, import.meta.url));

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@shared': src('shared'),
      '@domains': src('domains'),
      '@app': src('app'),
    },
  },
  server: {
    port: devPort,
    proxy: { '/api': apiTarget },
  },
  preview: {
    port: previewPort,
    proxy: { '/api': apiTarget },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
    globals: false,
  },
});
