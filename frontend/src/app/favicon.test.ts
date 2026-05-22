import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

import { describe, expect, it } from 'vitest';

describe('application favicon', () => {
  it('links the restored SVG favicon from the application HTML', () => {
    const frontendRoot = resolve(import.meta.dirname, '../..');
    const html = readFileSync(resolve(frontendRoot, 'index.html'), 'utf8');
    const favicon = readFileSync(resolve(frontendRoot, 'public/favicon.svg'), 'utf8');

    expect(html).toContain(
      '<link rel="icon" type="image/svg+xml" href="/favicon.svg" />',
    );
    expect(favicon).toContain('<svg');
    expect(favicon).toContain('fill="#F7F9FC"');
  });
});
