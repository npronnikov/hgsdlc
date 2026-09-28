import { readFileSync, readdirSync, statSync, writeFileSync, existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import Markdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import YAML from 'yaml';
import { JSDOM } from 'jsdom';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const productDir = path.resolve(scriptDir, '..');
const docsDir = path.resolve(productDir, '..');
const output = path.join(docsDir, 'index.html');
const repositoryDir = path.resolve(docsDir, '..');
const repositoryContent = 'https://gitverse.ru/kakvsbere/hgsdlc/content/master/';
const posix = value => value.split(path.sep).join('/');
const locales = {
  ru: {
    directory: 'product-ru', updated: 'обновлено', source: 'Источник в GitVerse',
    statuses: { active: 'Руководство', implemented: 'Реализовано', experimental: 'Экспериментально', partial: 'Частично', planned: 'Запланировано', deprecated: 'Устаревает' },
  },
  en: {
    directory: 'product-en', updated: 'updated', source: 'Source on GitVerse',
    statuses: { active: 'Guide', implemented: 'Implemented', experimental: 'Experimental', partial: 'Partial', planned: 'Planned', deprecated: 'Deprecated' },
  },
};
const documentId = (locale, key) => `${locale}:${key}`;
const headingId = (locale, key, anchor) => `${locale === 'ru' ? '' : 'en/'}${key}--${anchor}`;
const documentLink = (locale, key, anchor) => `#${locale === 'ru' ? '' : 'en/'}doc/${key}${anchor ? `~${anchor}` : ''}`;
function markdownFiles(directory) {
  return readdirSync(directory).sort().flatMap(name => {
    const file = path.join(directory, name);
    return statSync(file).isDirectory() ? markdownFiles(file) : file.endsWith('.md') ? [file] : [];
  });
}
const documents = Object.entries(locales).flatMap(([locale, config]) => {
  const items = markdownFiles(path.join(productDir, config.directory)).map(file => {
    const match = readFileSync(file, 'utf8').match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n([\s\S]*)$/);
    if (!match) throw new Error(`Missing front matter: ${file}`);
    const metadata = YAML.parse(match[1]);
    for (const field of ['key', 'title', 'group', 'status', 'last_updated']) {
      if (typeof metadata[field] !== 'string' || !metadata[field].trim()) throw new Error(`Missing ${field}: ${file}`);
    }
    if (!Number.isFinite(metadata.order) || !/^\d{4}-\d{2}-\d{2}$/.test(metadata.last_updated)) throw new Error(`Invalid order or date: ${file}`);
    if (!(metadata.status in config.statuses)) throw new Error(`Invalid status: ${file}`);
    return { ...metadata, locale, file, markdown: match[2] };
  }).sort((a, b) => a.order - b.order || a.key.localeCompare(b.key, 'en'));
  if (new Set(items.map(doc => doc.key)).size !== items.length || !items.some(doc => doc.key === 'overview')) {
    throw new Error(`Document keys must be unique and include overview: ${locale}`);
  }
  const capabilities = items.filter(doc => doc.id);
  if (new Set(capabilities.map(doc => doc.id)).size !== capabilities.length) throw new Error(`Capability IDs must be unique: ${locale}`);
  return items;
});
const byFile = new Map(documents.map(doc => [doc.file, doc]));
const byKey = new Map(documents.map(doc => [documentId(doc.locale, doc.key), doc]));
const originals = documents.filter(doc => doc.locale === 'ru');
const translations = documents.filter(doc => doc.locale === 'en');
if (originals.length !== translations.length) throw new Error('Russian and English document sets must match');
for (const original of originals) {
  const translated = byKey.get(documentId('en', original.key));
  if (!translated) throw new Error(`Missing English translation: ${original.key}`);
  for (const field of ['id', 'domain', 'order', 'status', 'last_updated']) {
    if (original[field] !== translated[field]) throw new Error(`Translation metadata differs (${field}): ${original.key}`);
  }
}
const capabilities = originals.filter(doc => doc.id);
function repositoryLink(file) {
  const relative = path.relative(repositoryDir, file);
  if (relative.startsWith('..') || path.isAbsolute(relative)) throw new Error(`Link outside repository: ${file}`);
  return repositoryContent + posix(relative).split('/').map(encodeURIComponent).join('/');
}
function resolveLink(href, source) {
  if (/^https?:\/\//.test(href) || href.startsWith('mailto:')) return href;
  if (/^#(?:en\/)?doc\//.test(href)) return href;
  if (href.startsWith('#')) return documentLink(source.locale, source.key, href.slice(1));
  const [pathname, fragment] = href.split('#');
  const target = path.resolve(path.dirname(source.file), decodeURIComponent(pathname));
  if (!existsSync(target)) throw new Error(`Broken link in ${source.file}: ${href}`);
  const doc = byFile.get(target);
  if (doc) return documentLink(doc.locale, doc.key, fragment);
  return repositoryLink(target) + (fragment ? `#${fragment}` : '');
}
const values = {
  CAPABILITY_COUNT: capabilities.length,
  DOMAIN_COUNT: new Set(capabilities.map(doc => doc.domain)).size,
  UPDATED: documents.map(doc => doc.last_updated).sort().at(-1),
  NAVIGATION: '', ARTICLES: '',
};
const template = readFileSync(path.join(scriptDir, 'product-docs.template.html'), 'utf8').replace(/\{\{(\w+)\}\}/g, (_, key) => {
  if (!(key in values)) throw new Error(`Unknown template placeholder: ${key}`);
  return String(values[key]);
});
const dom = new JSDOM(template);
const page = dom.window.document;
const navigation = page.getElementById('navigation');
const content = page.getElementById('content');
const groups = new Map();
const headingsByDocument = new Map();
function element(tag, className, text) {
  const node = page.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}
for (const source of documents) {
  const config = locales[source.locale];
  const article = element('article', 'doc-section');
  article.dataset.document = source.key;
  article.lang = source.locale;
  article.hidden = source.locale !== 'ru' || source.key !== 'overview';
  const meta = element('div', 'document-meta');
  const details = element('div', 'document-meta-main');
  if (source.id) details.append(element('span', 'meta-id', source.id));
  details.append(element('span', '', `${config.updated} ${source.last_updated}`));
  meta.append(details, element('span', `status status-${source.status}`, config.statuses[source.status]));
  const body = element('div', 'markdown-body');
  body.innerHTML = renderToStaticMarkup(React.createElement(Markdown, {
    remarkPlugins: [remarkGfm], urlTransform: href => resolveLink(href, source), children: source.markdown,
  }));
  const headingIds = new Map();
  const headings = [...body.querySelectorAll('h1,h2,h3,h4,h5,h6')];
  headingsByDocument.set(documentId(source.locale, source.key), headings);
  headings.forEach((heading, index) => {
    const base = heading.textContent.toLowerCase().replace(/[^\p{L}\p{N}\s_-]/gu, '').trim().replace(/\s+/g, '-');
    const count = headingIds.get(base) || 0;
    headingIds.set(base, count + 1);
    const anchor = `${base}${count ? `-${count}` : ''}`;
    heading.id = headingId(source.locale, source.key, anchor);
    heading.dataset.anchor = anchor;
    heading.dataset.headingIndex = index;
  });
  const footer = element('footer', 'document-footer');
  const sourceLink = element('a', '', `docs/${posix(path.relative(docsDir, source.file))}`);
  sourceLink.href = repositoryLink(source.file);
  footer.append(element('span', '', config.source), sourceLink);
  article.append(meta, body, footer);
  content.append(article);
  const groupKey = `${source.locale}:${source.group}`;
  if (!groups.has(groupKey)) {
    const group = element('section', 'nav-group');
    group.dataset.navGroup = '';
    group.lang = source.locale;
    group.hidden = source.locale !== 'ru';
    const links = element('div', 'nav-group-links');
    group.append(element('h2', '', source.group), links);
    navigation.append(group);
    groups.set(groupKey, links);
  }
  const link = element('a', 'nav-link');
  link.href = documentLink(source.locale, source.key);
  link.lang = source.locale;
  link.dataset.navKey = source.key;
  link.dataset.search = `${source.id || ''} ${source.title} ${body.textContent}`.toLocaleLowerCase(source.locale).replace(/\s+/g, ' ');
  if (source.id) link.append(element('span', 'nav-id', source.id));
  link.append(element('span', '', source.title));
  groups.get(groupKey).append(link);
}
// The same heading position identifies a translated subsection when switching languages.
for (const original of originals) {
  const ru = headingsByDocument.get(documentId('ru', original.key));
  const en = headingsByDocument.get(documentId('en', original.key));
  if (ru.length !== en.length || ru.some((heading, index) => heading.tagName !== en[index].tagName)) {
    throw new Error(`Translation heading structure differs: ${original.key}`);
  }
}
const empty = element('p', 'nav-empty', 'Ничего не найдено');
empty.id = 'nav-empty';
empty.dataset.i18n = 'empty';
navigation.append(empty);
for (const link of page.querySelectorAll('a[href^="#doc/"], a[href^="#en/doc/"]')) {
  const match = link.getAttribute('href').match(/^#(en\/)?doc\/([^~]+)(?:~(.*))?$/);
  if (!match) throw new Error(`Invalid document link: ${link.href}`);
  const [, prefix, key, anchor] = match;
  const locale = prefix ? 'en' : 'ru';
  if (!byKey.has(documentId(locale, key))) throw new Error(`Unknown document link: ${locale}:${key}`);
  if (anchor && !page.getElementById(headingId(locale, key, decodeURIComponent(anchor)))) throw new Error(`Unknown anchor: ${locale}:${key}~${anchor}`);
}
// Format structural elements without changing inline text or preformatted examples.
const containers = new Set(['NAV', 'DIV', 'SECTION', 'ARTICLE', 'FOOTER', 'TABLE', 'THEAD', 'TBODY', 'TFOOT', 'TR', 'UL', 'OL']);
function formatBlocks(node, depth) {
  if (['PRE', 'CODE', 'SCRIPT', 'STYLE', 'TEXTAREA'].includes(node.tagName)) return;
  for (const child of node.children) formatBlocks(child, depth + 1);
  if (!containers.has(node.tagName) || !node.children.length) return;
  if ([...node.childNodes].some(child => child.nodeType === 3 && child.textContent.trim())) return;
  for (const child of [...node.childNodes]) {
    if (child.nodeType === 3 && !child.textContent.trim()) child.remove();
  }
  for (const child of [...node.childNodes]) node.insertBefore(page.createTextNode('\n' + '  '.repeat(depth + 1)), child);
  node.append(page.createTextNode('\n' + '  '.repeat(depth)));
}
formatBlocks(navigation, 3);
formatBlocks(content, 3);
writeFileSync(output, dom.serialize() + '\n');
console.log(`Built docs/index.html: ${originals.length} documents × ${Object.keys(locales).length} languages, ${capabilities.length} capabilities`);
