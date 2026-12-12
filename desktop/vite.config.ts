import { fileURLToPath } from 'node:url';
import web from '../frontend/vite.config';

const path = (relative: string) => fileURLToPath(new URL(relative, import.meta.url));

// Reuse the web entry and plugins. The more specific alias must come before @shared.
export default {
  ...web,
  cacheDir: path('./build/.vite'),
  resolve: {
    ...web.resolve,
    alias: {
      '@shared/platform/host': path('./src/host.ts'),
      ...web.resolve?.alias,
    },
  },
  server: {
    ...web.server,
    fs: { allow: [path('../frontend'), path('./src')] },
  },
  build: { outDir: path('./build/ui'), emptyOutDir: true },
  test: { dir: path('./src'), globals: true, environment: 'node' },
};
