import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { JSDOM, VirtualConsole } from 'jsdom';

const html = readFileSync(new URL('../../index.html', import.meta.url), 'utf8');
function openPage(t, { hash = '', savedLanguage, browserLanguage = 'ru-RU', blockStorage = false, file = false } = {}) {
  const errors = [];
  const virtualConsole = new VirtualConsole();
  virtualConsole.on('jsdomError', error => errors.push(error));
  const dom = new JSDOM(html, {
    url: `${file ? 'file:///docs/index.html' : 'https://docs.example.test/index.html'}${hash}`,
    runScripts: 'dangerously', virtualConsole,
    beforeParse(window) {
      window.scrollTo = () => {};
      window.HTMLElement.prototype.scrollIntoView = () => {};
      Object.defineProperty(window.navigator, 'language', { value: browserLanguage });
      if (blockStorage) Object.defineProperty(window, 'localStorage', { get() { throw new window.DOMException('Blocked', 'SecurityError'); } });
      else if (savedLanguage) window.localStorage.setItem('hg-product-docs-language', savedLanguage);
    },
  });
  t.after(() => {
    dom.window.close();
    assert.deepEqual(errors.map(error => error.message), [], 'No browser script errors');
  });
  return dom.window;
}
const visibleArticle = window => window.document.querySelector('[data-document]:not([hidden])');
function assertPage(window, language, key) {
  const document = window.document;
  const visible = [...document.querySelectorAll('[data-document]')].filter(item => !item.hidden);
  assert.equal(visible.length, 1);
  assert.equal(visible[0].lang, language);
  assert.equal(visible[0].dataset.document, key);
  assert.equal(document.documentElement.lang, language);
  assert.equal(document.querySelector('[aria-current="page"]').lang, language);
  assert.equal(document.querySelector('[data-language][aria-pressed="true"]').dataset.language, language);
  for (const link of document.querySelectorAll('[data-nav-key]')) {
    if (!link.hidden) assert.equal(link.lang, language);
  }
}
async function changeHash(window, action) {
  await new Promise(resolve => {
    window.addEventListener('hashchange', resolve, { once: true });
    action();
  });
}

test('both languages contain complete documents with unique IDs and working internal links', t => {
  const window = openPage(t);
  const document = window.document;
  const ru = [...document.querySelectorAll('[data-document][lang="ru"]')];
  const en = [...document.querySelectorAll('[data-document][lang="en"]')];
  assert.equal(ru.length, 39);
  assert.deepEqual(en.map(item => item.dataset.document), ru.map(item => item.dataset.document));
  const ids = [...document.querySelectorAll('[id]')].map(item => item.id);
  assert.equal(new Set(ids).size, ids.length);
  for (const article of en) assert.doesNotMatch(article.textContent, /[А-Яа-яЁё]/u, article.dataset.document);
  for (const link of document.querySelectorAll('a[href^="#doc/"], a[href^="#en/doc/"]')) {
    const [, prefix, key, anchor] = link.getAttribute('href').match(/^#(en\/)?doc\/([^~]+)(?:~(.*))?$/);
    const language = prefix ? 'en' : 'ru';
    const target = [...document.querySelectorAll('[data-document]')].find(item => item.lang === language && item.dataset.document === key);
    assert.ok(target, link.href);
    if (anchor) assert.ok([...target.querySelectorAll('[data-anchor]')].some(item => item.dataset.anchor === decodeURIComponent(anchor)), link.href);
    const source = link.closest('[data-document]');
    if (source) assert.equal(language, source.lang, 'Internal links retain the language');
  }
});

test('legacy Russian links override a stored English preference', t => {
  const window = openPage(t, { hash: '#doc/roles', savedLanguage: 'en' });
  assertPage(window, 'ru', 'roles');
  assert.equal(window.document.querySelector('#search').placeholder, 'Поиск по документации');
});

test('English deep links override a stored Russian preference', t => {
  const window = openPage(t, { hash: '#en/doc/capabilities/human-gates/gate-processing~gate-modes', savedLanguage: 'ru' });
  assertPage(window, 'en', 'capabilities/human-gates/gate-processing');
  assert.equal(window.document.querySelector('#search').placeholder, 'Search documentation');
  assert.equal(window.document.querySelector('.brand-subtitle').textContent, 'Product documentation');
});

test('language switch preserves the article and translated subsection', async t => {
  const window = openPage(t, { hash: '#doc/capabilities/human-gates/gate-processing~' + encodeURIComponent('режимы-согласований') });
  await changeHash(window, () => window.document.querySelector('[data-language="en"]').click());
  assertPage(window, 'en', 'capabilities/human-gates/gate-processing');
  assert.match(window.location.hash, /~gate-modes$/);
  assert.equal(window.localStorage.getItem('hg-product-docs-language'), 'en');
  await changeHash(window, () => window.document.querySelector('[data-language="ru"]').click());
  assertPage(window, 'ru', 'capabilities/human-gates/gate-processing');
  assert.ok(decodeURIComponent(window.location.hash).endsWith('~режимы-согласований'));
});

test('all navigation entries open the corresponding localized article', async t => {
  const window = openPage(t);
  for (const link of window.document.querySelectorAll('[data-nav-key]')) {
    const hash = link.getAttribute('href');
    if (window.location.hash !== hash) await changeHash(window, () => { window.location.hash = hash; });
    assertPage(window, link.lang, link.dataset.navKey);
    assert.equal(window.document.querySelector('#current-title').textContent, visibleArticle(window).querySelector('h1').textContent);
  }
});

test('search uses the active language and clears the old query on switching', async t => {
  const window = openPage(t, { hash: '#en/doc/overview' });
  const search = window.document.querySelector('#search');
  search.value = 'takeover';
  search.dispatchEvent(new window.Event('input'));
  assert.ok([...window.document.querySelectorAll('[data-nav-key]:not([hidden])')].some(link => link.dataset.navKey === 'capabilities/human-gates/human-takeover'));
  search.value = 'no-match-493895';
  search.dispatchEvent(new window.Event('input'));
  assert.equal(window.document.querySelector('#nav-empty').style.display, 'block');
  assert.equal(window.document.querySelector('#nav-empty').textContent, 'No results found');
  await changeHash(window, () => window.document.querySelector('[data-language="ru"]').click());
  assert.equal(search.value, '');
  assert.equal(window.document.querySelectorAll('[data-nav-key]:not([hidden])').length, 39);
  assert.equal(window.document.querySelector('#nav-empty').style.display, 'none');
});

test('new visits restore the saved language, then use the browser language as a fallback', t => {
  const saved = openPage(t, { savedLanguage: 'en', browserLanguage: 'ru-RU' });
  assertPage(saved, 'en', 'overview');
  const browser = openPage(t, { browserLanguage: 'en-US' });
  assertPage(browser, 'en', 'overview');
  const fallback = openPage(t, { savedLanguage: 'invalid', browserLanguage: 'fr-FR' });
  assertPage(fallback, 'ru', 'overview');
});

test('local file mode works when localStorage is blocked', async t => {
  const window = openPage(t, { file: true, blockStorage: true });
  assertPage(window, 'ru', 'overview');
  await changeHash(window, () => window.document.querySelector('[data-language="en"]').click());
  assertPage(window, 'en', 'overview');
  window.document.querySelector('#theme-toggle').click();
  assert.equal(window.document.documentElement.dataset.theme, 'dark');
});

test('malformed and missing document fragments do not break the page', async t => {
  const window = openPage(t, { hash: '#en/doc/%E0%A4%A' });
  assertPage(window, 'ru', 'overview');
  await changeHash(window, () => { window.location.hash = '#en/doc/not-a-document'; });
  if (visibleArticle(window).lang !== 'en') await new Promise(resolve => window.addEventListener('hashchange', resolve, { once: true }));
  assertPage(window, 'en', 'overview');
});

test('switching language after Skip to content keeps the current document', async t => {
  const window = openPage(t, { hash: '#doc/roles' });
  window.document.querySelector('.skip-link').click();
  assert.equal(window.location.hash, '#doc/roles');
  assert.equal(window.document.activeElement.id, 'content');
  assertPage(window, 'ru', 'roles');
  await changeHash(window, () => window.document.querySelector('[data-language="en"]').click());
  assertPage(window, 'en', 'roles');
});
