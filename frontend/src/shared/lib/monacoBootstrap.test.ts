import { describe, expect, it, vi } from 'vitest';

import { ensureMonaco } from './monacoBootstrap';

vi.mock('@monaco-editor/react', () => ({ loader: { config: vi.fn() } }));

describe('Monaco language registration', () => {
  // Cold-loading the real editor and its contributions can exceed Vitest's
  // default 5s timeout on CI while other test files run in parallel.
  it('registers languages used by the code file viewer', async () => {
    document.queryCommandSupported = () => false;
    const monaco = await ensureMonaco();
    const languages = monaco.languages.getLanguages().map(({ id }) => id);

    expect(languages).toEqual(expect.arrayContaining([
      'javascript', 'typescript', 'java', 'python', 'xml', 'html',
      'css', 'scss', 'sql', 'go', 'rust',
      'json', 'yaml', 'markdown', 'shell',
    ]));
  }, 30_000);
});
