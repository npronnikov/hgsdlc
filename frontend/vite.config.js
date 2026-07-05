import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Позволяет поднимать несколько независимых стендов на кастомных портах
// (parallel e2e). По умолчанию поведение не меняется: preview :4173 → backend :8080.
const apiTarget = process.env.VITE_API_TARGET || 'http://localhost:8080';
const previewPort = Number(process.env.VITE_PREVIEW_PORT) || 4173;

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      '/api': apiTarget,
    },
  },
  preview: {
    port: previewPort,
    proxy: {
      '/api': apiTarget,
    },
  },
});
