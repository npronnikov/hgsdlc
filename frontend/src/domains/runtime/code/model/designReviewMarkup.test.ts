import { describe, expect, it } from 'vitest';
import { isolatedWorkspaceDocument, resolveReviewPath } from './designReviewMarkup';

const channel = 'f7be6d38-d522-4cef-a119-35edc2e074b2';
function packageFile(path: string, mediaType: string, text: string) {
  return { path, mediaType, text };
}

async function render(screen: ReturnType<typeof packageFile>, files: ReturnType<typeof packageFile>[]) {
  return isolatedWorkspaceDocument(screen.path, screen.text, screen.path.includes('/') ? screen.path.split('/')[0] : undefined,
    files.filter(file => file.mediaType === 'text/html').map(file => file.path),
    async path => {
      const file = files.find(item => item.path === path);
      return file ? new TextEncoder().encode(file.text) : undefined;
    }, channel, 'http://localhost:5173', new AbortController().signal);
}

const documentOf = (rendered: string) => new DOMParser().parseFromString(rendered, 'text/html');

describe('visual preview markup', () => {
  it('resolves registered package-relative HTML, CSS and assets and installs a single trusted bridge', async () => {
    const screen = packageFile('review/screens/list.html', 'text/html', `<!doctype html><html><head><title>Review</title>
      <link rel="stylesheet" href="../assets/tokens.css"></head><body><h1 data-design-id="title" style="color:var(--ink)">Title</h1>
      <img src="../assets/logo.svg"><a href="detail.htm">Next</a><a href="#title">Local</a><a href="#">Placeholder</a></body></html>`);
    const detail = packageFile('review/screens/detail.htm', 'text/html', '<p>Detail</p>');
    const css = packageFile('review/assets/tokens.css', 'text/css', '@import "theme.css" screen and (min-width: 500px);h1{color:var(--ink)}p{background:url(logo.svg)}');
    const theme = packageFile('review/assets/theme.css', 'text/css', ':root{--ink:#345}');
    const logo = packageFile('review/assets/logo.svg', 'image/svg+xml', '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 20 20"><circle cx="10" cy="10" r="8"/></svg>');
    const result = await render(screen, [screen, detail, css, theme, logo]);
    const doc = documentOf(result);
    expect(doc.querySelector('h1')?.getAttribute('data-design-id')).toBe('title');
    expect(doc.querySelector('h1')?.getAttribute('style')).toBe('color:var(--ink)');
    expect(doc.querySelector('h1')?.getAttribute('data-hgsdlc-anchor')).toBe('id:title');
    expect(doc.querySelector('h1')?.getAttribute('data-hgsdlc-quote')).toBe('Title');
    expect(doc.querySelector('style')?.textContent).toContain('@media screen and (min-width: 500px)');
    expect(doc.querySelector('style')?.textContent).toContain('--ink:#345');
    expect(doc.querySelector('style')?.textContent).toContain('url("data:image/svg+xml;base64,');
    expect(doc.querySelector('img')?.getAttribute('src')).toMatch(/^data:image\/svg\+xml;base64,/);
    expect(doc.querySelector('a')?.dataset.hgsdlcNav).toBe('review/screens/detail.htm');
    expect(doc.querySelector('a')?.getAttribute('href')).toBe('about:srcdoc#');
    expect(doc.querySelectorAll('a')[1]?.getAttribute('href')).toBe('about:srcdoc#title');
    expect(doc.querySelectorAll('a')[2]?.getAttribute('href')).toBe('about:srcdoc#');
    expect(doc.querySelectorAll('a')[2]?.dataset.hgsdlcNav).toBeUndefined();
    expect(doc.head.firstElementChild?.getAttribute('content')).toContain(`script-src 'nonce-${channel}'`);
    expect(doc.querySelectorAll('script')).toHaveLength(1);
    expect(doc.querySelector('script')?.getAttribute('nonce')).toBe(channel);
  });

  it('strips executable and network-capable markup before serialization, including CSS and SVG', async () => {
    const screen = packageFile('index.html', 'text/html', `<base href="https://evil.test"><meta http-equiv="refresh" content="0;url=https://evil.test">
      <link rel="stylesheet" href="https://evil.test/a.css"><style>@import "https://evil.test/x";h1{background:url(https://evil.test/x);color:red}
      h2{background:u\\72 l(https://evil.test/y)}p{background:image-set("https://evil.test/z" 1x)}</style>
      <script>fetch('https://evil.test')</script><iframe src="https://evil.test"></iframe><object data="https://evil.test"></object>
      <form action="https://evil.test"><input type="image" src="https://evil.test"><button formaction="https://evil.test">Submit</button></form>
      <img srcset="https://evil.test 1x" src="https://evil.test" onerror="fetch('https://evil.test')">
      <h1 data-design-id="nested" style="background:url(https://evil.test/unsafe)"><strong>Title</strong></h1>
      <img src="logo.svg"><a href="javascript:alert(1)" ping="https://evil.test" data-hgsdlc-nav="forged">Unsafe</a>
      <a href="other.html">Other producer</a><svg><foreignObject><iframe src="https://evil.test"></iframe></foreignObject><use href="https://evil.test"/></svg>`);
    const logo = packageFile('logo.svg', 'image/svg+xml', '<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script><image href="https://evil.test"/><path d="M0 0L10 10"/></svg>');
    const result = await render(screen, [screen, logo]);
    const doc = documentOf(result);
    expect(result).not.toContain('evil.test');
    expect(result).not.toContain('javascript:');
    expect(doc.querySelectorAll('script')).toHaveLength(1);
    expect(doc.querySelector('base,link,iframe,object,form,foreignObject')).toBeNull();
    expect(doc.querySelector('[onerror],[srcset],[ping],[formaction],[data-hgsdlc-nav]')).toBeNull();
    expect(doc.querySelector('[data-design-id="nested"]')?.getAttribute('data-hgsdlc-anchor')).toBe('id:nested');
    const styles = [...doc.querySelectorAll('style')].map((style) => style.textContent).join('');
    expect(styles).toContain('color:red');
    expect(styles).not.toContain('image-set');
    const svgUri = doc.querySelectorAll('img')[1]?.getAttribute('src') ?? '';
    const svgText = atob(svgUri.split(',')[1] ?? '');
    expect(svgText).toContain('<path');
    expect(svgText).not.toMatch(/<script|<image|evil.test/);
    expect(doc.head.firstElementChild?.getAttribute('content')).toContain("default-src 'none'");
    expect(doc.head.firstElementChild?.getAttribute('content')).toContain("connect-src 'none'");
  });

  it('keeps element paths based on the original tree and marks duplicate IDs ambiguous', async () => {
    const source = packageFile('index.html', 'text/html', '<body><script>1</script><section><p>Text</p><p data-design-id="duplicate">First</p><p data-design-id="duplicate">Second</p></section>');
    const doc = documentOf(await render(source, []));
    expect(doc.querySelector('section')?.getAttribute('data-hgsdlc-anchor')).toBe('path:1');
    expect(doc.querySelector('p')?.getAttribute('data-hgsdlc-anchor')).toBe('path:1.0');
    expect(doc.querySelectorAll('p')[1]?.getAttribute('data-hgsdlc-anchor')).toBe('ambiguous');
  });

  it('does not request resources across repository or run attempt boundaries', async () => {
    const loader = async () => { throw new Error('unexpected resource request'); };
    for (const [path, alias, escape] of [['one/screens/index.html', 'one', '../../other/'], ['.hgsdlc/nodes/producer/attempt-1/index.html', '', '../attempt-2/']] as const) {
      const result = await isolatedWorkspaceDocument(path, `<link rel="stylesheet" href="${escape}file.css"><img src="${escape}logo.png"><a href="${escape}index.html">Other</a>`,
        alias, [], loader, channel, 'http://localhost:5173', new AbortController().signal);
      expect(documentOf(result).querySelector('img')?.getAttribute('src')).toBeNull();
      expect(documentOf(result).querySelector('a')?.dataset.hgsdlcNav).toBeUndefined();
    }
  });

  it('loads shared design system styles and assets directly from the same repository', async () => {
    const screen = packageFile('main/docs/product/requests/index.html', 'text/html',
      '<link rel="stylesheet" href="../../../design-system/tokens.css"><h1>Requests</h1>');
    const tokens = packageFile('main/design-system/tokens.css', 'text/css',
      '@import "theme.css";h1{color:var(--ink);background:url(assets/logo.svg)}');
    const theme = packageFile('main/design-system/theme.css', 'text/css', ':root{--ink:#345}');
    const logo = packageFile('main/design-system/assets/logo.svg', 'image/svg+xml', '<svg><circle r="8"/></svg>');
    const doc = documentOf(await render(screen, [tokens, theme, logo]));
    expect(doc.querySelector('style')?.textContent).toContain('--ink:#345');
    expect(doc.querySelector('style')?.textContent).toContain('url("data:image/svg+xml;base64,');
  });

  it('confines paths and rejects hidden, remote and malformed links', () => {
    expect(resolveReviewPath('review/screens/list.html', '../assets/style.css')).toBe('review/assets/style.css');
    expect(resolveReviewPath('review/screens/list.html', './detail.htm#top')).toBe('review/screens/detail.htm');
    for (const reference of ['../../../secret', '/etc/passwd', '//external.test/x', 'https://external.test', '%2Fetc/passwd', '../../.runtime/state', '%00bad', 'bad\\name', 'javascript:alert(1)']) {
      expect(resolveReviewPath('review/screens/list.html', reference), reference).toBeNull();
    }
  });
});
