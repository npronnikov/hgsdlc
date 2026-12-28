import { defaultTreeAdapter as tree, html, parse, serialize, serializeOuter, type DefaultTreeAdapterTypes as T } from 'parse5';
import postcss, { type Container, type Root } from 'postcss';
import valueParser from 'postcss-value-parser';
import { designReviewBridge } from './designReviewBridge';

const HTML_TAGS = new Set(('html head body title style a abbr address article aside b bdi bdo blockquote br button caption cite code col colgroup data dd del details dfn dialog div dl dt em fieldset figcaption figure footer form h1 h2 h3 h4 h5 h6 header hgroup hr i img input ins kbd label legend li main mark menu meter nav ol optgroup option output p picture pre progress q rp rt ruby s samp section select small span strong sub summary sup table tbody td textarea tfoot th thead time tr u ul var wbr').split(' '));
const SVG_TAGS = new Set(['svg', 'g', 'path', 'circle', 'ellipse', 'line', 'polygon', 'polyline', 'rect', 'title', 'desc', 'defs', 'linearGradient', 'radialGradient', 'stop', 'clipPath', 'mask', 'text', 'tspan', 'symbol', 'use']);
const HTML_ATTRS = new Set(('id class title lang dir role tabindex width height alt for disabled checked selected multiple value name type min max step minlength maxlength rows cols colspan rowspan scope placeholder required readonly open datetime label hidden start reversed autocomplete').split(' '));
const SVG_ATTRS = new Set(('id class role aria-label width height viewBox x y x1 y1 x2 y2 cx cy r rx ry d points fill stroke stroke-width stroke-linecap stroke-linejoin opacity fill-opacity stroke-opacity transform preserveAspectRatio gradientUnits gradientTransform spreadMethod fx fy offset stop-color stop-opacity clip-path mask font-size font-weight text-anchor data-design-id').split(' '));
const CSS_AT_RULES = new Set(['media', 'supports', 'container', 'layer', 'font-face', 'keyframes', '-webkit-keyframes', 'page', 'starting-style']);
const UNSAFE_CSS_FUNCTIONS = new Set(['image-set', '-webkit-image-set', 'image', 'cross-fade', '-webkit-cross-fade', 'paint', 'element', 'expression']);
const ASSET_TYPES = new Set(['image/png', 'image/jpeg', 'image/gif', 'image/webp', 'image/avif', 'image/svg+xml', 'font/woff', 'font/woff2', 'font/ttf', 'font/otf']);
const MAX_EMBEDDED_CHARS = 24 * 1024 * 1024;
const textDecoder = new TextDecoder('utf-8', { fatal: true });

interface PreviewResource {
  path: string;
  mediaType: string;
  bytes: Uint8Array;
  navigationId?: string;
}

function hasControlCharacter(value: string): boolean {
  return Array.from(value).some((character) => character.charCodeAt(0) < 32 || character.charCodeAt(0) === 127);
}

/** Resolve a link within the selected producer; never use the application's URL or base element. */
export function resolveReviewPath(source: string, href: string): string | null {
  const value = href.trim();
  if (!value || value.startsWith('#') || value.startsWith('/') || value.includes('\\') || hasControlCharacter(value)) return null;
  if (/^[A-Za-z][A-Za-z0-9+.-]*:/.test(value)) return null;
  try {
    // Resolve manually so traversal beyond the producer root cannot silently clamp to it.
    const path = value.split(/[?#]/, 1)[0] ?? '';
    const decoded = decodeURIComponent(path);
    if (!decoded || decoded.includes('\\') || decoded.startsWith('/') || (hasControlCharacter(decoded) || decoded.includes(':'))) return null;
    const segments = source.split('/').slice(0, -1);
    for (const segment of decoded.split('/')) {
      if (!segment || segment === '.') continue;
      if (segment === '..') {
        if (!segments.length) return null;
        segments.pop();
      } else {
        if (segment.startsWith('.')) return null;
        segments.push(segment);
      }
    }
    return segments.length ? segments.join('/') : null;
  } catch {
    return null;
  }
}

function base64(bytes: Uint8Array): string {
  let binary = '';
  for (let offset = 0; offset < bytes.length; offset += 16384) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 16384));
  }
  return btoa(binary);
}

function cssUnescape(value: string): string {
  return value.replace(/\\(?:([0-9a-f]{1,6})[\t\n\r\f ]?|([^\n\r\f])|\r?\n|\r|\f)/gi, (_match, hex?: string, character?: string) => {
    if (hex) {
      const codePoint = Number.parseInt(hex, 16);
      return codePoint === 0 || codePoint > 0x10ffff ? '\uFFFD' : String.fromCodePoint(codePoint);
    }
    return character ?? '';
  });
}

function escapeStyleText(value: string): string {
  return value.replace(/</g, '\\3c ');
}

class PackageContent {
  private readonly dataUris = new Map<string, string>();
  private embeddedCharacters = 0;

  private reserve(length: number): void {
    if (length > MAX_EMBEDDED_CHARS - this.embeddedCharacters) throw new Error('Visual preview exceeds the render budget');
    this.embeddedCharacters += length;
  }

  constructor(private readonly assets: ReadonlyMap<string, PreviewResource>,
    private readonly onMissing?: (path: string) => void) {}

  target(source: string, href: string): PreviewResource | undefined {
    const path = resolveReviewPath(source, href);
    if (!path) return undefined;
    const resource = this.assets.get(path);
    if (!resource) this.onMissing?.(path);
    return resource;
  }

  assetUrl(source: string, href: string): string | undefined {
    const file = this.target(source, href);
    if (!file || !ASSET_TYPES.has(file.mediaType)) return undefined;
    const path = file.path;
    let uri = this.dataUris.get(path);
    if (!uri) {
      const bytes = file.mediaType === 'image/svg+xml' ? safeSvgBytes(file.bytes) : file.bytes;
      uri = `data:${file.mediaType};base64,${base64(bytes)}`;
      this.dataUris.set(path, uri);
    }
    this.reserve(uri.length);
    return uri;
  }

  stylesheet(source: string, href: string, visited: Set<string>): string | undefined {
    const file = this.target(source, href);
    if (file?.mediaType !== 'text/css' || visited.has(file.path) || visited.size >= 16) return undefined;
    const css = this.css(file.path, textDecoder.decode(file.bytes), new Set([...visited, file.path]));
    this.reserve(css.length);
    return css;
  }

  private sanitizeValue(source: string, value: string): string | null {
    // Escaped CSS tokens can change the lexical meaning of a function name in a browser.
    // The static preview subset accepts literal functions and paths only.
    if (value.includes('\\')) return null;
    const parsed = valueParser(value);
    let allowed = true;
    parsed.walk((node) => {
      if (node.type !== 'function') return;
      const name = cssUnescape(node.value).toLowerCase();
      if (UNSAFE_CSS_FUNCTIONS.has(name)) {
        allowed = false;
        return false;
      }
      if (name !== 'url') return;
      const items = node.nodes.filter((item) => item.type !== 'space' && item.type !== 'comment');
      const item = items[0];
      const argument = items.length === 1 && item && (item.type === 'word' || item.type === 'string') ? item.value : '';
      const uri = this.assetUrl(source, cssUnescape(argument));
      if (!uri) {
        allowed = false;
        return false;
      }
      node.value = 'url';
      node.nodes = [{ type: 'string', quote: '"', value: uri, sourceIndex: 0, sourceEndIndex: uri.length }];
      return false;
    });
    return allowed ? parsed.toString() : null;
  }

  private sanitizeContainer(source: string, root: Container, visited: Set<string>): void {
    root.each((node) => {
      if (node.type === 'comment') {
        node.remove();
      } else if (node.type === 'decl') {
        const property = cssUnescape(node.prop).toLowerCase();
        if (property === 'behavior' || property === '-moz-binding') {
          node.remove();
          return;
        }
        const value = this.sanitizeValue(source, node.value);
        if (value === null) node.remove();
        else node.value = value;
      } else if (node.type === 'atrule') {
        const name = cssUnescape(node.name).toLowerCase();
        if (name === 'import') {
          const parsed = valueParser(node.params).nodes;
          const firstIndex = parsed.findIndex((item) => item.type !== 'space' && item.type !== 'comment');
          const first = parsed[firstIndex];
          const remainder = firstIndex < 0 ? [] : parsed.slice(firstIndex + 1);
          let reference: string | undefined;
          if (first?.type === 'string') reference = first.value;
          if (first?.type === 'function' && cssUnescape(first.value).toLowerCase() === 'url') {
            const children = first.nodes.filter((item) => item.type !== 'space' && item.type !== 'comment');
            const child = children[0];
            if (children.length === 1 && child && (child.type === 'word' || child.type === 'string')) reference = child.value;
          }
          // Imports with qualifiers are retained only if they are plain media queries.
          const css = reference ? this.stylesheet(source, cssUnescape(reference), visited) : undefined;
          if (css === undefined) { node.remove(); return; }
          if (remainder.every((item) => item.type === 'space' || item.type === 'comment')) {
            node.replaceWith(...postcss.parse(css).nodes);
          } else {
            const params = valueParser.stringify(remainder).trim();
            if (!params || /[\\;{}@]/.test(params) || /\b(?:url|layer|supports)\s*\(/i.test(params)) { node.remove(); return; }
            const media = postcss.atRule({ name: 'media', params });
            media.append(postcss.parse(css).nodes);
            node.replaceWith(media);
          }
        } else if (!CSS_AT_RULES.has(name)) {
          node.remove();
        } else if (node.nodes) {
          this.sanitizeContainer(source, node, visited);
        }
      } else if (node.type === 'rule') {
        this.sanitizeContainer(source, node, visited);
      }
    });
  }

  css(source: string, stylesheet: string, visited = new Set<string>()): string {
    try {
      const root: Root = postcss.parse(stylesheet);
      this.sanitizeContainer(source, root, visited);
      return escapeStyleText(root.toString());
    } catch {
      return '';
    }
  }

  inlineStyle(source: string, declarationList: string): string {
    try {
      const root = postcss.parse(`x{${declarationList}}`);
      if (root.nodes.length !== 1 || root.first?.type !== 'rule' || root.first.selector !== 'x') return '';
      const rule = root.first;
      if (rule.nodes.some((node) => node.type !== 'decl' && node.type !== 'comment')) return '';
      this.sanitizeContainer(source, rule, new Set());
      return rule.nodes.map((node) => node.toString()).join(';');
    } catch {
      return '';
    }
  }
}

function textOf(element: T.Element): string {
  return element.childNodes.filter(tree.isTextNode).map((child) => child.value).join('');
}

function attr(element: T.Element, name: string): string | undefined {
  return element.attrs.find((attribute) => attribute.name === name && !attribute.namespace)?.value;
}

function appendText(element: T.Element, text: string) {
  element.childNodes = [];
  tree.insertText(element, text);
}

function safeHtmlElement(element: T.Element, source: string, content: PackageContent): void {
  const stylesheet = element.tagName === 'link' && attr(element, 'rel')?.toLowerCase().split(/\s+/).includes('stylesheet');
  if (stylesheet) {
    const css = content.stylesheet(source, attr(element, 'href') ?? '', new Set());
    element.nodeName = element.tagName = 'style';
    element.attrs = [];
    appendText(element, css ?? '');
    return;
  }
  if (element.tagName === 'style') {
    appendText(element, content.css(source, textOf(element)));
    element.attrs = [];
    return;
  }
  const attributes = element.attrs;
  element.attrs = attributes.filter(({ name, namespace }) => !namespace && (HTML_ATTRS.has(name) || name.startsWith('aria-') || name === 'data-design-id'));
  const style = attributes.find(({ name }) => name === 'style')?.value;
  if (style) {
    const sanitizedStyle = content.inlineStyle(source, style);
    element.attrs.push({ name: 'style', value: sanitizedStyle });
  }
  if (element.tagName === 'img') {
    const src = attributes.find(({ name }) => name === 'src')?.value;
    const asset = src && content.target(source, src);
    if (asset && asset.mediaType.startsWith('image/')) {
      const uri = content.assetUrl(source, src);
      if (uri) element.attrs.push({ name: 'src', value: uri });
    }
  }
  if (element.tagName === 'a') {
    const href = attributes.find(({ name }) => name === 'href')?.value?.trim();
    if (href?.startsWith('#')) {
      // srcdoc inherits the embedding document's base URL. A bare fragment can load the host into the iframe.
      element.attrs.push({ name: 'href', value: `about:srcdoc${href}` });
    } else if (href) {
      const target = content.target(source, href);
      if (target?.mediaType === 'text/html' && target.navigationId) {
        element.attrs.push({ name: 'href', value: 'about:srcdoc#' }, { name: 'data-hgsdlc-nav', value: target.navigationId });
      }
    }
  }
  if (element.tagName === 'input' || element.tagName === 'button') {
    const type = element.attrs.find((attribute) => attribute.name === 'type');
    if (type?.value.toLowerCase() === 'submit' || type?.value.toLowerCase() === 'image' || element.tagName === 'button' && !type) {
      element.attrs = element.attrs.filter((attribute) => attribute.name !== 'type');
      element.attrs.push({ name: 'type', value: 'button' });
    }
  }
  if (element.tagName === 'form') {
    element.nodeName = element.tagName = 'div';
  }
}

interface AnchorMetadata { selector: string; quote: string }
function anchorMetadata(body: T.Element): Map<T.Element, AnchorMetadata> {
  const result = new Map<T.Element, AnchorMetadata>();
  const counts = new Map<string, number>();
  const entries: { node: T.Element; path: string }[] = [];
  function visit(parent: T.ParentNode, parentPath: string, depth: number) {
    if (depth > 32) return;
    let index = 0;
    for (const child of parent.childNodes) {
      if (!tree.isElementNode(child)) continue;
      const path = parentPath ? parentPath + '.' + index++ : String(index++);
      const id = attr(child, 'data-design-id');
      if (id) counts.set(id, (counts.get(id) ?? 0) + 1);
      entries.push({ node: child, path });
      visit(child, path, depth + 1);
    }
  }
  visit(body, '', 1);
  function allText(parent: T.ParentNode): string {
    return parent.childNodes.map(child => tree.isTextNode(child) ? child.value : tree.isElementNode(child) ? allText(child) : '').join('');
  }
  for (const { node, path } of entries) {
    const id = attr(node, 'data-design-id');
    const selector = !id ? 'path:' + path : /^[A-Za-z0-9_.:-]{1,128}$/.test(id) && counts.get(id) === 1 ? 'id:' + id : 'ambiguous';
    result.set(node, { selector, quote: allText(node).replace(/\p{White_Space}+/gu, ' ').trim().slice(0,512).trimEnd() });
  }
  return result;
}
function sanitizeChildren(parent: T.ParentNode, source: string, content: PackageContent, anchors: Map<T.Element, AnchorMetadata>): void {
  parent.childNodes = parent.childNodes.filter((child) => {
    if (tree.isTextNode(child) || tree.isDocumentTypeNode(child)) return true;
    if (!tree.isElementNode(child)) return false;
    if (child.namespaceURI === html.NS.SVG && SVG_TAGS.has(child.tagName)) {
      sanitizeSvgElement(child);
      return true;
    }
    if (child.namespaceURI !== html.NS.HTML || !HTML_TAGS.has(child.tagName) && !(child.tagName === 'link' && attr(child, 'rel')?.toLowerCase().split(/\s+/).includes('stylesheet'))) return false;
    safeHtmlElement(child, source, content);
    const anchor = anchors.get(child);
    if (anchor && child.tagName !== 'style') {
      child.attrs.push({ name: 'data-hgsdlc-anchor', value: anchor.selector }, { name: 'data-hgsdlc-quote', value: anchor.quote });
    }
    if (child.tagName !== 'style') sanitizeChildren(child, source, content, anchors);
    return true;
  });
}

function sanitizeSvgElement(node: T.Element): void {
  const localReference = node.tagName === 'use' ? node.attrs.find(({ name }) => name === 'href')?.value : undefined;
  node.attrs = node.attrs.filter(({ name, value, namespace }) => {
    if (namespace || !SVG_ATTRS.has(name) || value.includes('\\')) return false;
    if (['fill', 'stroke', 'clip-path', 'mask'].includes(name) && /^url\(#[A-Za-z0-9_.:-]+\)$/.test(value)) return true;
    // Transform attributes contain parentheses but do not cause any resource load.
    return name === 'transform' || name === 'gradientTransform' || !/[()]/.test(value);
  });
  if (localReference && /^#[A-Za-z0-9_.:-]+$/.test(localReference)) node.attrs.push({ name: 'href', value: localReference });
  node.childNodes = node.childNodes.filter((child) => {
    if (tree.isTextNode(child)) return true;
    if (!tree.isElementNode(child) || child.namespaceURI !== html.NS.SVG || !SVG_TAGS.has(child.tagName)) return false;
    sanitizeSvgElement(child);
    return true;
  });
}

function safeSvgBytes(bytes: Uint8Array): Uint8Array {
  const doc = parse(textDecoder.decode(bytes));
  const root = doc.childNodes.find(tree.isElementNode);
  const body = root?.childNodes.find((child): child is T.Element => tree.isElementNode(child) && child.tagName === 'body');
  const svg = body?.childNodes.find((child): child is T.Element => tree.isElementNode(child) && child.tagName === 'svg' && child.namespaceURI === html.NS.SVG);
  if (!svg) throw new Error('Invalid visual SVG');
  sanitizeSvgElement(svg);
  svg.attrs.push({ name: 'xmlns', value: html.NS.SVG });
  return new TextEncoder().encode(serializeOuter(svg));
}

function element(tag: string, attrs: { name: string; value: string }[], text?: string): T.Element {
  const node = tree.createElement(tag, html.NS.HTML, attrs);
  if (text !== undefined) tree.insertText(node, text);
  return node;
}

/** Source HTML is parsed in a pure JS tree, with no browser DOM or URL resolution. */
function isolatedDocument(path: string, bytes: Uint8Array, content: PackageContent, channel: string, hostOrigin: string): string {
  if (!/^[0-9a-f-]{36}$/.test(channel)) throw new Error('Invalid review channel');
  if (!/^https?:\/\/[^<>'"\s]+$/.test(hostOrigin)) throw new Error('Invalid review host origin');
  const doc = parse(textDecoder.decode(bytes));
  const root = doc.childNodes.find(tree.isElementNode)!;
  const head = root.childNodes.find((node): node is T.Element => tree.isElementNode(node) && node.tagName === 'head')!;
  const body = root.childNodes.find((node): node is T.Element => tree.isElementNode(node) && node.tagName === 'body')!;
  sanitizeChildren(doc, path, content, anchorMetadata(body));
  const csp = `default-src 'none'; script-src 'nonce-${channel}'; style-src 'unsafe-inline'; img-src data:; font-src data:; connect-src 'none'; object-src 'none'; frame-src 'none'; base-uri 'none'; form-action 'none'`;
  const policy = element('meta', [{ name: 'http-equiv', value: 'Content-Security-Policy' }, { name: 'content', value: csp }]);
  const first = head.childNodes[0];
  if (first) tree.insertBefore(head, policy, first);
  else tree.appendChild(head, policy);
  tree.appendChild(body, element('script', [{ name: 'nonce', value: channel }], designReviewBridge(channel, hostOrigin)));
  const result = serialize(doc);
  if (result.length > MAX_EMBEDDED_CHARS) throw new Error('Visual preview exceeds the render budget');
  return result;
}

const WORKSPACE_MEDIA_TYPES: Record<string, string> = {
  css: 'text/css', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg',
  gif: 'image/gif', webp: 'image/webp', avif: 'image/avif', svg: 'image/svg+xml',
  woff: 'font/woff', woff2: 'font/woff2', ttf: 'font/ttf', otf: 'font/otf',
};

/** Render regular repository HTML with the same isolation as registered visual reviews.
 * Only relative, supported dependencies are loaded through the existing file API. */
export async function isolatedWorkspaceDocument(
  path: string, content: string, repositoryAlias: string | null | undefined, navigationPaths: readonly string[],
  loadResource: (path: string, mediaType: string) => Promise<Uint8Array | undefined>,
  channel: string, hostOrigin: string, signal: AbortSignal,
): Promise<string> {
  const bytes = new TextEncoder().encode(content);
  if (bytes.length > 512_000) throw new Error('Visual preview exceeds the render budget');
  const artifactPrefix = path.match(/^\.hgsdlc\/nodes\/[^/]+\/attempt-[0-9]+\//)?.[0];
  const repositoryPrefix = path.startsWith('.hgsdlc/') ? artifactPrefix ?? path.split('/').slice(0,-1).join('/') + '/'
    : repositoryAlias && path.startsWith(repositoryAlias + '/') ? repositoryAlias + '/' : '';
  const fallbackDirectory = !repositoryAlias && !repositoryPrefix && path.includes('/') ? path.split('/').slice(0,-1).join('/') + '/' : '';
  const inRepository = (target: string) => repositoryPrefix ? target.startsWith(repositoryPrefix) : !target.startsWith('.hgsdlc/') && (!fallbackDirectory || target.startsWith(fallbackDirectory));
  const resources = new Map<string, PreviewResource>();
  for (const target of navigationPaths) {
    if (/\.html?$/i.test(target) && inRepository(target)) {
      resources.set(target, { path: target, mediaType: 'text/html', bytes: new Uint8Array(), navigationId: target });
    }
  }
  const attempted = new Set<string>();
  let total = bytes.length;
  // Each pass discovers additional CSS imports and resource URLs using the sanitizer itself.
  for (;;) {
    signal.throwIfAborted();
    const missing = new Map<string, string>();
    const document = isolatedDocument(path, bytes, new PackageContent(resources, (target) => {
      const extension = target.split('.').pop()?.toLowerCase() ?? '';
      const mediaType = Object.hasOwn(WORKSPACE_MEDIA_TYPES, extension) ? WORKSPACE_MEDIA_TYPES[extension] : undefined;
      if (mediaType && !attempted.has(target) && inRepository(target)) missing.set(target, mediaType);
    }), channel, hostOrigin);
    if (!missing.size) return document;
    if (attempted.size + missing.size > 128) throw new Error('Visual preview exceeds the render budget');
    for (const [target, mediaType] of missing) {
      signal.throwIfAborted();
      attempted.add(target);
      const resource = await loadResource(target, mediaType);
      if (!resource) continue;
      total += resource.length;
      if (resource.length > (mediaType === 'text/css' ? 512_000 : 1_000_000) || total > 12_000_000) {
        throw new Error('Visual preview exceeds the render budget');
      }
      resources.set(target, { path: target, mediaType, bytes: resource });
    }
  }
}
