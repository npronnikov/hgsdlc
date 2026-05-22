import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import FilePreview, { previewKindForPath } from './FilePreview';
import type { DataSourceAdapter } from '../model/types';

vi.mock('@shared/index', () => ({
  MarkdownPreview: ({ markdown }: { markdown: string }) => (
    <div data-testid="markdown-preview">{markdown}</div>
  ),
  MermaidBlock: ({ chart }: { chart: string }) => (
    <div data-testid="mermaid-block">{chart}</div>
  ),
}));

vi.mock('../model/dbmlToMermaid', () => ({
  dbmlToMermaid: vi.fn(() => ({
    chart: 'erDiagram\n  users {\n    int id\n  }',
    warnings: [],
  })),
}));

describe('previewKindForPath', () => {
  it('распознаёт поддерживаемые расширения', () => {
    expect(previewKindForPath('README.md')).toBe('markdown');
    expect(previewKindForPath('notes.markdown')).toBe('markdown');
    expect(previewKindForPath('flow.mmd')).toBe('mermaid');
    expect(previewKindForPath('flow.mermaid')).toBe('mermaid');
    expect(previewKindForPath('schema.dbml')).toBe('dbml');
    expect(previewKindForPath('logo.png')).toBe('image');
    expect(previewKindForPath('photo.JPG')).toBe('image');
    expect(previewKindForPath('anim.gif')).toBe('image');
    expect(previewKindForPath('pic.webp')).toBe('image');
    expect(previewKindForPath('icon.svg')).toBe('image');
  });

  it('возвращает null для неподдерживаемых расширений', () => {
    expect(previewKindForPath('App.java')).toBeNull();
    expect(previewKindForPath('data.json')).toBeNull();
    expect(previewKindForPath(null)).toBeNull();
  });
});

function makeDataSource(overrides: Partial<DataSourceAdapter> = {}): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: () => Promise.resolve({}),
    loadDiff: () => Promise.resolve({}),
    loadFile: vi.fn().mockResolvedValue({ content: '# Hello', language: 'markdown', hash: 'H1' }),
    loadRaw: vi.fn().mockResolvedValue(new Blob(['bytes'], { type: 'image/png' })),
    ...overrides,
  } as DataSourceAdapter;
}

describe('FilePreview', () => {
  it.each(['md', 'mmd'])('updates supplied %s content without fetching again', (extension) => {
    const ds = makeDataSource();
    const { rerender } = render(<FilePreview path={`file.${extension}`} dataSource={ds} content="before" />);
    expect(screen.getByText('before')).toBeInTheDocument();
    rerender(<FilePreview path={`file.${extension}`} dataSource={ds} content="after" />);
    expect(screen.getByText('after')).toBeInTheDocument();
    expect(ds.loadFile).not.toHaveBeenCalled();
  });
  beforeEach(() => {
    globalThis.URL.createObjectURL = vi.fn(() => 'blob:mock-url');
    globalThis.URL.revokeObjectURL = vi.fn();
  });

  it('рендерит MarkdownPreview для .md через loadFile', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="README.md" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('markdown-preview')).toBeInTheDocument());
    expect(ds.loadFile).toHaveBeenCalledWith('README.md');
    expect(screen.getByTestId('markdown-preview')).toHaveTextContent('# Hello');
  });

  it('рендерит MermaidBlock для .mmd через loadFile (standalone)', async () => {
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'graph TD; A-->B;' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="flow.mmd" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('graph TD; A-->B;');
  });

  it('рендерит MermaidBlock из dbmlToMermaid для .dbml', async () => {
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'Table users { id int }' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="schema.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('erDiagram');
  });

  it('рендерит img с blob src для изображений через loadRaw', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="assets/logo.png" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('assets/logo.png');
    expect(screen.getByRole('img')).toHaveAttribute('src', 'blob:mock-url');
  });

  it('svg тоже рендерится через img+blob (скрипты внутри не исполняются)', async () => {
    const ds = makeDataSource({
      loadRaw: vi
        .fn()
        .mockResolvedValue(new Blob(['<svg></svg>'], { type: 'image/svg+xml' })) as DataSourceAdapter['loadRaw'],
    });
    render(<FilePreview path="diagram.svg" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('diagram.svg');
  });

  it('невалидный DBML показывает локальную ошибку, не падает', async () => {
    const { dbmlToMermaid } = await import('../model/dbmlToMermaid');
    vi.mocked(dbmlToMermaid).mockImplementationOnce(() => {
      throw new Error('DBML parse error: unexpected token');
    });
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'garbage' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="broken.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByText(/DBML parse error/i)).toBeInTheDocument());
  });

  it('без dataSource показывает предупреждение и не вызывает loadFile/loadRaw', () => {
    // @ts-expect-error intentionally undefined dataSource — воспроизводит старый контракт v1.
    render(<FilePreview path="README.md" dataSource={undefined} />);
    expect(screen.getByText('Preview unavailable')).toBeInTheDocument();
    expect(screen.getByText('No data source available')).toBeInTheDocument();
  });

  it('не падает и показывает локальную ошибку, когда dataSource без loadRaw (регресс краша гейта)', async () => {
    const ds = { loadFile: vi.fn() } as unknown as DataSourceAdapter;
    expect(() => render(<FilePreview path="logo.svg" dataSource={ds} />)).not.toThrow();
    await waitFor(() => expect(screen.getByText('Preview error')).toBeInTheDocument());
    expect(ds.loadFile).not.toHaveBeenCalled();
  });
});
