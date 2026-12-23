// Общее предпочтение для макетов формы и консоли. Черновики страниц остаются локальными.
const hgSimpleMode = (() => {
  const key = 'hg-sdlc.concepts.simple-mode';
  const listeners = new Set();
  const menus = new Set();
  const systemDark = window.matchMedia('(prefers-color-scheme: dark)');
  let theme = '';
  let language = 'ru';

  function readMenu() {
    try {
      theme = localStorage.getItem('hg-sdlc.concepts.theme') || '';
      language = localStorage.getItem('hg-sdlc.concepts.language') === 'en' ? 'en' : 'ru';
    } catch { /* Макет работает и без доступа к хранилищу. */ }
  }
  readMenu();
  function refreshMenu() {
    for (const refresh of menus) refresh();
  }
  function changeMenu(nextTheme, nextLanguage, persist = true) {
    theme = nextTheme;
    language = nextLanguage;
    if (persist) {
      try {
        localStorage.setItem('hg-sdlc.concepts.theme', theme);
        localStorage.setItem('hg-sdlc.concepts.language', language);
      } catch { /* Выбор остаётся в памяти. */ }
    }
    refreshMenu();
  }
  systemDark.addEventListener('change', refreshMenu);
  function read() {
    try { return localStorage.getItem(key) !== 'classic'; }
    catch { return true; }
  }
  let enabled = read();

  function modeName(simple) {
    if (language === 'en') return simple ? 'Simple Mode' : 'Classic Mode';
    return simple ? 'Простой режим' : 'Классический режим';
  }

  function set(next, persist = true) {
    enabled = next;
    if (persist) {
      try { localStorage.setItem(key, enabled ? 'simple' : 'classic'); }
      catch { /* В изолированном предпросмотре выбор живёт в памяти. */ }
    }
    refreshMenu();
    for (const listener of listeners) listener(enabled);
  }

  // При открытии отдельных HTML через file:// хранилища страниц могут различаться.
  // Передаём вид вместе со ссылкой, сохраняя исходный адрес сценария в консоли.
  const incoming = location.hash.match(/\?view=(simple|classic)$/);
  if (incoming && location.protocol === 'file:') {
    set(incoming[1] === 'simple');
    history.replaceState(null, '', location.hash.slice(0, incoming.index) || '#');
  }
  function sync() {
    const saved = read();
    if (saved !== enabled) set(saved, false);
    readMenu();
    refreshMenu();
  }
  window.addEventListener('storage', event => { if (event.key?.startsWith('hg-sdlc.concepts.')) sync(); });
  window.addEventListener('pageshow', event => { if (event.persisted) sync(); });

  const icons = {
    moon: 'M20.5 14A9 9 0 0 1 10 3.5 9 9 0 1 0 20.5 14Z',
    sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0 M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
    globe: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M2 12h20M12 2c-6 5-6 15 0 20 6-5 6-15 0-20Z',
    right: 'M9 5l7 7-7 7',
    classic: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM3 9h18M8 9v11',
    simple: 'M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM8 10h8M8 14h5',
    logout: 'M10 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h5m5-13 5 5-5 5M9 12h11',
    info: 'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M12 11v5m0-9v.5'
  };
  const icon = name => `<svg aria-hidden="true" viewBox="0 0 24 24"><path d="${icons[name]}"/></svg>`;
  const dark = () => theme ? theme === 'dark' : systemDark.matches;

  function mountProfile(root) {
    const profile = root.querySelector('.hg-profile');
    const id = root.id + '-profile';
    profile.innerHTML = `
      <button class="hg-profile-trigger" aria-expanded="false" aria-controls="${id}">
        <b aria-hidden="true">PE</b><span>petrova</span>
      </button>
      <div class="hg-profile-menu" id="${id}" hidden>
        <button class="hg-theme">${icon('moon')}<span></span></button>
        <div class="hg-language-row">
          <button class="hg-language" aria-controls="${id}-languages" aria-expanded="false">
            ${icon('globe')}<span></span>${icon('right')}
          </button>
          <div class="hg-languages" id="${id}-languages" hidden>
            <button data-lang="ru" lang="ru">Русский</button>
            <button data-lang="en" lang="en">English</button>
          </div>
        </div>
        <button class="hg-mode">${icon('classic')}<span></span></button>
        <button class="hg-logout" disabled>${icon('logout')}<span></span></button>
        <hr>
        <button class="hg-version" disabled>${icon('info')}<span></span></button>
      </div>`;
    const get = selector => profile.querySelector(selector);
    const trigger = get('.hg-profile-trigger');
    const menu = get('.hg-profile-menu');
    const scheme = get('.hg-theme');
    const locale = get('.hg-language');
    const languages = get('.hg-languages');
    const control = get('.hg-mode');
    const choices = [...languages.querySelectorAll('button')];
    function refresh() {
      const en = language === 'en';
      root.style.colorScheme = dark() ? 'dark' : 'light';
      profile.lang = language;
      trigger.setAttribute('aria-label', en ? 'User menu · petrova' : 'Меню профиля · petrova');
      control.setAttribute('aria-description', en ? 'Launch form and run console' : 'Общий вид формы запуска и консоли');
      get('.hg-mode path').setAttribute('d', enabled ? icons.classic : icons.simple);
      get('.hg-mode span').textContent = modeName(!enabled);
      get('.hg-theme path').setAttribute('d', dark() ? icons.sun : icons.moon);
      get('.hg-theme span').textContent = dark()
        ? (en ? 'Light theme' : 'Светлая тема') : (en ? 'Dark theme' : 'Тёмная тема');
      get('.hg-language span').textContent = en ? 'Language' : 'Язык';
      get('.hg-logout span').textContent = en ? 'Logout' : 'Выйти';
      get('.hg-version span').textContent = en ? 'Version' : 'Версия';
      choices.forEach(button => button.setAttribute('aria-pressed', String(button.dataset.lang === language)));
    }
    menus.add(refresh);
    refresh();

    let timer;
    let pinned = false;
    function showLanguages(open) {
      locale.setAttribute('aria-expanded', String(open));
      languages.hidden = !open;
    }
    function show(open, pin = false) {
      clearTimeout(timer);
      pinned = pin;
      trigger.setAttribute('aria-expanded', String(open));
      menu.hidden = !open;
      if (!open) showLanguages(false);
    }
    function dismiss() {
      show(false);
      trigger.focus({ preventScroll: true });
    }
    trigger.onclick = () => show(!pinned, !pinned);
    profile.onpointerenter = event => {
      clearTimeout(timer);
      if (event.pointerType === 'mouse' && menu.hidden) timer = setTimeout(() => show(true), 180);
    };
    profile.onpointerleave = event => {
      clearTimeout(timer);
      if (event.pointerType === 'mouse' && !pinned) timer = setTimeout(() => show(false), 200);
    };
    for (const type of ['pointerdown', 'focusin']) {
      document.addEventListener(type, event => {
        if (!profile.contains(event.target)) show(false);
      });
    }
    profile.onkeydown = event => {
      if (event.key === 'Escape') {
        if (languages.hidden) dismiss();
        else { showLanguages(false); locale.focus(); }
      } else if (event.key === 'ArrowDown' && event.target === trigger) {
        event.preventDefault();
        show(true, true);
        scheme.focus();
      }
    };
    scheme.onclick = () => {
      changeMenu(dark() ? 'light' : 'dark', language);
      dismiss();
    };
    locale.onclick = () => showLanguages(languages.hidden);
    for (const choice of choices) {
      choice.onclick = () => {
        changeMenu(theme, choice.dataset.lang);
        dismiss();
      };
    }
    control.onclick = () => {
      set(!enabled);
      dismiss();
    };
  }

  function bind(root, render) {
    mountProfile(root);
    const links = root.querySelectorAll('[data-view-link]');
    const update = simple => {
      if (location.protocol === 'file:') {
        for (const link of links) {
          link.hash = link.hash.split('?')[0] + '?view=' + (simple ? 'simple' : 'classic');
        }
      }
      render(simple);
    };
    listeners.add(update);
    update(enabled);
  }
  return {
    bind, set, changeMenu,
    get enabled() { return enabled; },
    get currentName() { return modeName(enabled); },
    get theme() { return theme; },
    get language() { return language; }
  };
})();
