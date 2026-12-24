import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@shared/index';
import { sha256 } from 'js-sha256';
import { ConfigProvider } from 'antd';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';

vi.mock('./DiffViewer', () => ({
  default: ({ content }: { content?: string }) => <div data-testid="source-content">{content}</div>,
}));

describe('Repository HTML preview', () => {
  beforeEach(async () => { await i18n.changeLanguage('en'); });

  it('opens repository HTML on selection in an ordinary approval with its local styles and links', async () => {
    const first = 'main/docs/product/new-feature/review/screens/index.html';
    const next = 'main/docs/product/new-feature/review/screens/detail.htm';
    const css = 'main/docs/product/new-feature/review/design-system/tokens.css';
    const logo = 'main/docs/product/new-feature/review/assets/logo.svg';
    const contents: Record<string, string> = {
      [first]: '<link rel="stylesheet" href="../design-system/tokens.css"><h1>Project mockup</h1>'
        + '<img src="../assets/logo.svg"><a href="detail.htm">Details</a><script>alert(1)</script>',
      [next]: '<h1>Detail mockup</h1>',
      [css]: 'h1{color:#345}',
    };
    const ds: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [first, next].map(path => ({ path, status: 'added' })) }),
      loadDiff: vi.fn(async path => ({ modified_content: contents[path], repository_alias: 'main' })),
      loadFile: vi.fn(async path => ({ content: contents[path], repository_alias: 'main' })),
      loadRaw: vi.fn(async () => new Blob(['<svg xmlns="http://www.w3.org/2000/svg"><circle r="5"/></svg>'])),
    };
    // jsdom's Blob does not implement arrayBuffer in all supported versions.
    const svg = new TextEncoder().encode('<svg xmlns="http://www.w3.org/2000/svg"><circle r="5"/></svg>');
    vi.mocked(ds.loadRaw!).mockImplementation(async path => {
      const bytes = path === css ? new TextEncoder().encode(contents[css]) : svg;
      return { size: bytes.length, arrayBuffer: async () => bytes.buffer } as Blob;
    });

    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} showFullTree={false} />);
    fireEvent.click(await screen.findByRole('button', { name: /index\.html/ }));
    const frame = await screen.findByTestId<HTMLIFrameElement>('design-review-frame');
    expect(screen.getByTestId('design-review-workbench')).not.toHaveTextContent(first);
    expect(screen.getByTestId('design-review-toolbar')).toContainElement(screen.getByTestId('design-review-viewport'));
    expect(screen.getByTestId('design-review-toolbar')).toContainElement(screen.getByTestId('design-review-zoom'));
    expect(frame).toHaveAttribute('sandbox', 'allow-scripts');
    expect(frame.srcdoc).toContain('Project mockup');
    expect(frame.srcdoc).toContain('color:#345');
    expect(frame.srcdoc).toContain('data:image/svg+xml;base64,');
    expect(frame.srcdoc).not.toContain('alert(1)');
    expect(ds.loadRaw).toHaveBeenCalledWith(css);
    expect(ds.loadRaw).toHaveBeenCalledWith(logo);
    rerender(<CodeChangesWorkbench dataSource={ds} showFullTree={false} inlineThreads={[]} />);
    expect(screen.getByTestId('design-review-frame')).toBe(frame);
    const channel = frame.srcdoc.match(/script-src 'nonce-([0-9a-f-]+)'/)?.[1];
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null',
      data: { channel, type: 'navigate', artifactVersionId: next } }));
    await waitFor(() => expect(screen.getByTestId<HTMLIFrameElement>('design-review-frame').srcdoc).toContain('Detail mockup'));
    fireEvent.click(screen.getByText('Source'));
    expect(await screen.findByTestId('source-content')).toHaveTextContent('Detail mockup');
  });

  it('passes a confirmed source identity and a one-point selection to the normal comment controller', async () => {
    const path = 'main/design/index.html';
    const html = '<h1 data-design-id="title">Title</h1><p>Paragraph</p>';
    const revision = { repository_alias: 'main', file_path: 'design/index.html', base_sha: 'a'.repeat(40),
      head_sha: 'b'.repeat(40), is_working_tree: true };
    const ds: DataSourceAdapter = {
      sourceKey: 'gate:g1', fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [{ path, status: 'added' }] }),
      loadDiff: vi.fn().mockResolvedValue({ ...revision, modified_content: html }),
      loadFile: vi.fn().mockResolvedValue({ ...revision, content: html }),
      loadRaw: vi.fn(async () => {
        const bytes = new TextEncoder().encode(html);
        return { size: bytes.length, arrayBuffer: async () => bytes.buffer } as Blob;
      }),
    };
    const onComment = vi.fn();
    const interaction = { canComment: true, previewChanges: true, markers: [], onComment };
    const { rerender } = render(<ConfigProvider theme={{ token: { colorPrimary: '#10b981' } }}>
      <CodeChangesWorkbench dataSource={ds} designReview={interaction} />
    </ConfigProvider>);
    fireEvent.click(await screen.findByRole('button', { name: /index\.html/ }));
    const frame = await screen.findByTestId<HTMLIFrameElement>('design-review-frame');
    const send = vi.spyOn(frame.contentWindow!, 'postMessage');
    const channel = frame.srcdoc.match(/script-src 'nonce-([0-9a-f-]+)'/)?.[1];
    const canvas = screen.getByTestId('design-review-canvas');
    Object.defineProperties(canvas, {
      clientWidth: { value: 800 }, clientHeight: { value: 560 },
      scrollWidth: { value: 1640 }, scrollHeight: { value: 1020 },
    });
    fireEvent.click(screen.getByTestId('design-review-zoom'));
    fireEvent.click(await screen.findByRole('button', { name: 'Zoom in' }));
    expect(canvas.scrollLeft).toBe(420);
    expect(canvas.scrollTop).toBe(230);
    canvas.scrollLeft = 0;
    canvas.scrollTop = 0;
    fireEvent.click(screen.getByRole('button', { name: 'Zoom out' }));
    expect(canvas.scrollLeft).toBe(420);
    expect(canvas.scrollTop).toBe(230);
    fireEvent.click(screen.getByTestId('design-review-zoom'));
    const edit = screen.getByRole('button', { name: 'Edit' });
    fireEvent.click(edit);
    expect(edit).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByTestId('design-review-properties')).toHaveTextContent('Select an element');
    expect(send).toHaveBeenCalledWith(expect.objectContaining({ type: 'mode', mode: 'edit' }), '*');
    fireEvent.click(screen.getByRole('button', { name: 'Preview' }));
    expect(screen.queryByTestId('design-review-properties')).not.toBeInTheDocument();
    const commentMode = screen.getByRole('button', { name: 'Comment' });
    fireEvent.click(commentMode);
    expect(commentMode).toHaveAttribute('aria-pressed', 'true');
    expect(send).toHaveBeenCalledWith(expect.objectContaining({ type: 'mode', primary: '#10b981' }), '*');
    rerender(<ConfigProvider theme={{ token: { colorPrimary: '#d946ef' } }}>
      <CodeChangesWorkbench dataSource={ds} designReview={interaction} />
    </ConfigProvider>);
    expect(screen.getByTestId('design-review-frame')).toBe(frame);
    expect(send).toHaveBeenCalledWith(expect.objectContaining({ type: 'mode', primary: '#d946ef' }), '*');
    const data = { channel, type: 'selected', selector: 'path:1', quote: 'Paragraph', elementTag: 'p', point: { x: .25, y: .75 },
      viewport: { width: 1440, height: 900 } };
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'https://other.invalid', data }));
    fireEvent(window, new MessageEvent('message', { source: window, origin: 'null', data }));
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null', data: { ...data, channel: 'bad' } }));
    expect(onComment).not.toHaveBeenCalled();
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null', data }));
    expect(onComment).toHaveBeenCalledWith({ contextType: 'VISUAL', sourceKey: 'gate:g1', elementTag: 'p',
      revision: { repositoryAlias: 'main', filePath: 'design/index.html', baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40), sourceKey: 'gate:g1' },
      visualContext: { element_path: '1', file_sha256: sha256(html), quote: 'Paragraph', point: data.point, viewport: data.viewport } });
    const body = 'Paragraph feedback '.repeat(12) + 'Full comment text';
    const target = onComment.mock.calls[0]![0];
    rerender(<ConfigProvider theme={{ token: { colorPrimary: '#d946ef' } }}>
      <CodeChangesWorkbench dataSource={ds} designReview={{ ...interaction, markers: [{
        id: 'paragraph-comment', target, label: body, author: 'Reviewer',
      }] }} />
    </ConfigProvider>);
    const hover = { channel, type: 'markerHover', id: 'paragraph-comment', point: data.point };
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'https://other.invalid', data: hover }));
    expect(screen.queryByTestId('design-review-marker-card')).not.toBeInTheDocument();
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null', data: hover }));
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent(body);
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent('Reviewer');
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null',
      data: { channel, type: 'markerLeave', id: 'paragraph-comment' } }));
    const card = screen.getByTestId('design-review-marker-card');
    fireEvent.mouseEnter(card);
    expect(card).toBeInTheDocument();
    fireEvent.mouseLeave(card);
    await waitFor(() => expect(screen.queryByTestId('design-review-marker-card')).not.toBeInTheDocument());

    fireEvent.click(screen.getByTestId('design-review-edit'));
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null', data }));
    expect(onComment).toHaveBeenLastCalledWith(expect.objectContaining({ edit: true, elementTag: 'p' }));
    const cancel = vi.fn();
    const editor = { target, controls: <span>Properties of paragraph</span>, locked: false, cancel };
    rerender(<ConfigProvider theme={{ token: { colorPrimary: '#d946ef' } }}>
      <CodeChangesWorkbench dataSource={ds} designReview={{ ...interaction, editor }} />
    </ConfigProvider>);
    const inspector = screen.getByTestId('design-review-properties');
    expect(inspector).toHaveTextContent('Properties of paragraph');
    Object.defineProperties(inspector, { offsetWidth: { value: 320 }, offsetHeight: { value: 240 } });
    vi.spyOn(canvas, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 800, 600));
    vi.spyOn(frame, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 720, 450));
    const bounds = { type: 'editBounds', channel, selector: 'path:1', left: 100, right: 300, top: 200, bottom: 300 };
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null', data: bounds }));
    expect(inspector.style.left).toBe('162px');
    expect(inspector.style.top).toBe('100px');
    fireEvent(window, new MessageEvent('message', { source: frame.contentWindow, origin: 'null',
      data: { ...bounds, left: 1200, right: 1430 } }));
    expect(inspector.style.left).toBe('268px');
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(cancel).toHaveBeenCalledOnce();
  });

  it('creates a centered whole-image anchor for standalone SVG and previews its saved comment on hover', async () => {
    const path = 'main/design/logo.svg';
    const content = '<svg xmlns="http://www.w3.org/2000/svg"><circle id="shape" r="8"/></svg>';
    const bytes = new TextEncoder().encode(content);
    const revision = { repository_alias: 'main', file_path: 'design/logo.svg', base_sha: 'a'.repeat(40),
      head_sha: 'b'.repeat(40), is_working_tree: true };
    const ds: DataSourceAdapter = {
      sourceKey: 'gate:g1', fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [{ path, status: 'added' }] }),
      loadDiff: vi.fn().mockResolvedValue({ ...revision, modified_content: content }),
      loadFile: vi.fn().mockResolvedValue({ ...revision, content }),
      loadRaw: vi.fn(async () => ({ type: 'image/svg+xml', size: bytes.length, arrayBuffer: async () => bytes.buffer } as Blob)),
    };
    URL.createObjectURL = vi.fn(() => 'blob:svg');
    URL.revokeObjectURL = vi.fn();
    const onComment = vi.fn();
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} designReview={{ canComment: true, markers: [], onComment }} />);
    fireEvent.click(await screen.findByRole('button', { name: /logo\.svg/ }));
    expect(await screen.findByRole('img', { name: path })).toHaveAttribute('src', 'blob:svg');
    fireEvent.click(screen.getByRole('button', { name: 'Comment' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add comment' }));
    const target = { contextType: 'VISUAL' as const, sourceKey: 'gate:g1', revision: {
      repositoryAlias: 'main', filePath: 'design/logo.svg', baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40), sourceKey: 'gate:g1',
    }, visualContext: { file_sha256: sha256(bytes), quote: '', point: { x: .5, y: .5 }, viewport: { width: 1440, height: 900 } } };
    expect(onComment).toHaveBeenCalledWith(target);
    rerender(<CodeChangesWorkbench dataSource={ds} designReview={{ canComment: true,
      markers: [{ id: 'image-comment', target, label: 'Logo feedback', author: 'Reviewer' }], onComment }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Comment' }));
    const marker = screen.getByRole('img', { name: 'Logo feedback' });
    expect(marker).not.toHaveAttribute('title');
    fireEvent.click(marker);
    expect(screen.queryByTestId('design-review-marker-card')).not.toBeInTheDocument();
    fireEvent.mouseEnter(marker);
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent('Logo feedback');
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent('Reviewer');
    fireEvent.mouseLeave(marker);
    const card = screen.getByTestId('design-review-marker-card');
    fireEvent.mouseEnter(card);
    expect(card).toBeInTheDocument();
    fireEvent.mouseLeave(card);
    await waitFor(() => expect(screen.queryByTestId('design-review-marker-card')).not.toBeInTheDocument());
    rerender(<CodeChangesWorkbench dataSource={ds} designReview={{ canComment: true, onComment, markers: [
      { id: 'image-comment', target, label: 'Logo feedback', author: 'Reviewer' },
      { id: 'another-comment', target, label: 'Another comment', author: 'Author' },
    ] }} />);
    fireEvent.mouseEnter(screen.getByRole('img', { name: 'Image comments' }));
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent('Logo feedback');
    expect(screen.getByTestId('design-review-marker-card')).toHaveTextContent('Another comment');
  });

  it('uses the displayed Git snapshot instead of current raw bytes', async () => {
    const path = 'main/index.htm';
    const revision = { repository_alias: 'main', file_path: 'index.htm', base_sha: 'a'.repeat(40),
      head_sha: 'b'.repeat(40), is_working_tree: false };
    const ds: DataSourceAdapter = {
      sourceKey: 'gate:g1', fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [{ path, status: 'modified' }] }),
      loadDiff: vi.fn().mockResolvedValue({ ...revision, modified_content: '<h1>Historical</h1>' }),
      loadFile: vi.fn().mockResolvedValue({ ...revision, content: '<h1>Historical</h1>' }),
      loadRaw: vi.fn().mockRejectedValue(new Error('current checkout unavailable')),
    };
    render(<CodeChangesWorkbench dataSource={ds} />);
    fireEvent.click(await screen.findByRole('button', { name: /index\.htm/ }));
    const frame = await screen.findByTestId<HTMLIFrameElement>('design-review-frame');
    expect(frame.srcdoc).toContain('Historical');
    expect(ds.loadRaw).not.toHaveBeenCalled();
  });

});
