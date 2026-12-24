// Локальные данные макетов. Ни одно действие не обращается к платформе.
function hgIcon(name) {
  const paths = {
    desktop: 'M4 3h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V5q0-2 2-2Zm8 14v4m-4 0h8M15 3v14',
    panel: 'M5 3h14q2 0 2 2v14q0 2-2 2H5q-2 0-2-2V5q0-2 2-2Zm4 0v18',
    phone: 'M7 2h10q2 0 2 2v16q0 2-2 2H7q-2 0-2-2V4q0-2 2-2Zm4 17h2',
    layers: 'm2 7 10-5 10 5-10 5ZM2 12l10 5 10-5M2 17l10 5 10-5',
    moon: 'M20.7 14.3A9 9 0 0 1 9.7 3.3a9 9 0 1 0 11 11Z',
    sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0ZM12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
    chat: 'M21 11.6a9 9 0 0 1-9 9 10 10 0 0 1-4.1-1L3 21l1.4-4.9A9 9 0 1 1 21 11.6Z',
    history: 'M3 5v5h5m-4.5-.5A9 9 0 1 1 4 16m8-9v5l3 2',
    create: 'M12 4H6a3 3 0 0 0-3 3v11a3 3 0 0 0 3 3h11a3 3 0 0 0 3-3v-6m-10 2 1-4 8-8 3 3-8 8Z',
    close: 'M6 6l12 12M6 18 18 6',
    down: 'm6 9 6 6 6-6',
    right: 'm9 6 6 6-6 6',
    arrow: 'M12 20V4m-7 7 7-7 7 7',
    jump: 'M12 4v16m7-7-7 7-7-7',
    plus: 'M12 4v16m-8-8h16',
    copy: 'M11 8h8q2 0 2 2v9q0 2-2 2h-8q-2 0-2-2v-9q0-2 2-2ZM15 5V4q0-2-2-2H5Q3 2 3 4v10q0 2 2 2h1',
    check: 'm4 12 5 5L20 6',
    refresh: 'M3 10a9 9 0 0 1 15-5l3 3m0-5v5h-5m5 6a9 9 0 0 1-15 5l-3-3m0 5v-5h5',
    gate: 'M12 2 3.5 5.5V12q0 6 8.5 10 8.5-4 8.5-10V5.5ZM8.5 12l2.5 2.5 5-5',
    file: 'M14 2H6Q4 2 4 4v16q0 2 2 2h12q2 0 2-2V8Zm0 0v6h6M8 13h8m-8 4h5',
    code: 'm7 7-5 5 5 5m10-10 5 5-5 5m-3-13-4 16',
    terminal: 'm4 6 6 6-6 6m9 0h7',
    folder: 'M3 6q0-2 2-2h5l2 3h7q2 0 2 2v9q0 2-2 2H5q-2 0-2-2Z',
    search: 'M18 10.5A7.5 7.5 0 1 1 3 10.5a7.5 7.5 0 1 1 15 0Zm-2 5.5 5 5',
    flow: 'M3 3h7v7H3zm11 11h7v7h-7zM6.5 10v4q0 3.5 3.5 3.5h4',
    enter: 'M20 5v8q0 2-2 2H4m5 5-5-5 5-5',
    lock: 'M7 10V7a5 5 0 0 1 10 0v3M6 10h12q2 0 2 2v7q0 2-2 2H6q-2 0-2-2v-7q0-2 2-2Z',
    trash: 'M3 6h18M9 6V3h6v3m-10 0 1 14q0 1 2 1h8q2 0 2-1l1-14m-9 4v7m4-7v7',
  }
  return `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="${paths[name]}"/></svg>`
}

function mountHgChat(root, initial, changed, close) {
  const icon = hgIcon
  const get = selector => root.querySelector(selector)
  const escape = value => String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;')
  const button = (action, symbol, label) => `<button type="button" class="icon" data-act="${action}" aria-label="${label}" data-tooltip="${label}">${icon(symbol)}</button>`
  const item = (action, symbol, label, active = false) => `<button type="button" data-act="${action}">${icon(symbol)}<span>${escape(label)}</span>${active ? icon('check') : ''}</button>`
  const runQuestion = 'Почему в CSV все 12 заказов, если фильтр оставил только два?'
  const prompts = {
    run: [['search', 'Почему упал тест экспорта?'], ['code', 'Как исправить выгрузку?'], ['terminal', 'Как проверить исправление?']],
    flow: [['flow', 'Добавь тесты перед согласованием'], ['search', 'Как работает этот сценарий?']],
    gate: [['file', 'Какие файлы изменились?'], ['gate', 'Что проверить перед согласованием?']],
  }
  const models = ['GPT-5.4', 'GPT-5.4 mini', 'GPT-5.3-Codex']
  const sessions = ['Диалог по согласованию', 'Реализация экспорта']
  const examples = {
    run: { title: 'Ошибка экспорта CSV', page: 'run', question: runQuestion },
    empty: { title: 'Новый чат', page: 'run' },
    working: { title: 'Проверка экспорта', page: 'run', question: runQuestion },
    flow: { title: 'Тесты перед согласованием', page: 'flow', question: 'Добавь запуск тестов перед согласованием кода.' },
    gate: { title: 'Согласование кода', page: 'gate', question: 'Что проверить перед согласованием?' },
    closed: { title: 'Уточнение требований', page: 'gate', question: 'Какие заказы нужны в файле?' },
  }
  const threads = new Map()
  const create = id => ({ ...examples[id], id, draft: '', turns: [], model: 0, session: 0 })
  let current, menu, opener, showAll = false, decision = '', sequence = 0

  const steps = (state = 'Изучил') => `<div class="steps">
    <div>${icon('terminal')}<span>Прочитал журнал шага «Проверка экспорта»</span></div>
    <div>${icon('file')}<span>Проверил <code>exportOrders.test.ts:18</code></span></div>
    <div>${icon('search')}<span>${state} <code>exportOrders.ts:39</code></span></div>
  </div>`
  const trace = `<details class="trace">
    <summary>Анализ занял 8 с ${icon('right')}</summary>${steps()}
  </details>`
  function diff(file, removed, added, open) {
    return `<div class="patch">
      <details ${open ? 'open' : ''}>
        <summary>${icon('right')}<b>${file}</b>
          <span class="plus">+${added.length}</span>${removed ? '<span class="minus">−1</span>' : ''}
        </summary>
        <div class="lines">
          ${removed ? `<div class="minus"><span>−</span><code>${removed}</code></div>` : ''}
          ${added.map(line => `<div class="plus"><span>+</span><code>${line}</code></div>`).join('')}
        </div>
      </details>
      ${button('copy-code', 'copy', 'Копировать код')}
    </div>`
  }
  const visible = 'const visible = applyFilters(orders, filters);'
  const original = 'return toCsv(orders);'
  const fix = diff('exportOrders.ts', original, [visible, 'return toCsv(visible);'], true)
  const explanation = `<p>Выгрузка игнорирует фильтр. В таблице видны <strong>2 заказа</strong>, а в <code>toCsv</code> попадают все <strong>12</strong>.</p>
    <p>Примените тот же фильтр перед экспортом.</p>${fix}
    <p>Для проверки запустите <code>npm test -- exportOrders.test.ts</code>.</p>`
  const review = `<p>Фильтр теперь применяется до выгрузки. Все четыре теста прошли.</p>
    <div class="files">
      ${diff('exportOrders.ts', original, [visible, 'const bom = String.fromCharCode(0xFEFF);', 'return bom + toCsv(visible);'], false)}
      ${diff('exportOrders.test.ts', '', ['const csv = exportOrders(orders, filters);', 'const rows = parseCsv(csv);', 'expect(rows).toHaveLength(2);', 'expect(rows[0].status).toBe("paid");', 'expect(csv.charCodeAt(0)).toBe(0xFEFF);'], false)}
    </div>
    <p>Осталось проверить <strong>пустую выборку</strong>. Если фильтр скрыл все заказы, в CSV должны остаться только заголовки столбцов.</p>`
  function proposal() {
    return `<p>Между шагами «Написать код» и «Согласовать» добавлю запуск тестов. Если тесты упадут, код не уйдёт на согласование.</p>
      <div class="proposal">
        <b>${icon('flow')}Изменение сценария</b>
        <div class="route">
          <div>${icon('code')}Написать код</div>
          <div class="added">${icon('terminal')}<span>Запустить тесты<code>npm test</code></span>${icon('plus')}</div>
          <div>${icon('gate')}Согласовать</div>
        </div>
        ${decision ? `<div class="resolved">${icon(decision === 'accept' ? 'check' : 'close')}
          ${decision === 'accept' ? 'Добавлено в черновик' : 'Предложение отклонено'}</div>` :
          `<div class="choose"><button data-act="decline">Отклонить</button><button class="solid" data-act="accept">Принять</button></div>`}
      </div>`
  }
  const bubble = text => `<div class="question">${escape(text)}</div>`
  const reply = (text, retry = false) => `<div class="reply"><div class="answer">${text}</div>
    <div class="actions">${button('copy', 'copy', 'Копировать ответ')}${retry ? button('again', 'refresh', 'Повторить ответ') : ''}</div></div>`
  const pending = () => current.busy || (current.id === 'working' && !current.stopped)
  const readOnly = () => current.id === 'closed'
  const suggestions = () => prompts[current.page].map(([symbol, text], index) =>
    `<button data-act="prompt:${index}">${icon(symbol)}<span>${text}</span>${icon('enter')}</button>`).join('')
  const welcome = () => `<div class="welcome">
    <svg viewBox="0 0 58 48" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2.25" stroke-linejoin="round" stroke-linecap="round">
      <path d="M37 9H16C9 9 5 13 5 20v8c0 6 4 10 10 10h2v6l10-6h10c7 0 11-4 11-11v-6"/>
      <path d="m16 18 5 5-5 5m10 0h8M46 2q0 8-8 9 8 0 8 9 0-9 8-9-8-1-8-9Z"/>
    </svg>
    <h2>Чем помочь?</h2>
    <p>${current.page === 'flow' ? 'Сценарий «Экспорт заказов»' : 'Запуск «Экспорт заказов в CSV»'}</p>
    <div class="prompts">${suggestions()}</div>
  </div>`
  function firstTurn() {
    if (!current.question) return current.turns.length ? '' : welcome()
    const question = bubble(current.question)
    switch (current.id) {
      case 'working':
        return question + `<p>Сверю ожидания теста с кодом выгрузки и проверю, куда передаётся фильтр.</p>
          ${steps(current.stopped ? 'Проверка остановлена на' : 'Изучаю')}`
      case 'flow': return question + proposal()
      case 'gate': return question + reply(review, true)
      case 'closed': return question + reply('Только заказы, которые видны в таблице после применения фильтра.')
      default: return question + trace + reply(explanation, true)
    }
  }
  function followUp(question) {
    if (current.page === 'gate') return review
    if (current.page === 'flow') return decision === 'accept'
      ? 'В черновике уже есть шаг «Запустить тесты». Команда <code>npm test</code> выполнится после генерации кода.'
      : 'Сначала агент пишет код, затем человек проверяет изменения. Между этими шагами можно добавить команду <code>npm test</code>.'
    if (/провери|запусти|команд/i.test(question)) return `<p>В каталоге проекта выполните <code>npm test -- exportOrders.test.ts</code>.</p>
      <p>Убедитесь, что в файле два оплаченных заказа. Затем снимите фильтр и проверьте, что вернулись все 12.</p>`
    if (/исправ|правк|код/i.test(question)) return `Передайте в <code>toCsv</code> результат фильтрации.${fix}`
    return 'В <code>exportOrders.ts:39</code> передаётся исходный список. После применения фильтра по оплате из 12 заказов должны остаться два.'
  }
  root.innerHTML = `<header>
    <button class="heading" data-act="options"><b></b>${icon('down')}</button>
    ${button('history', 'history', 'История чатов')}
    ${button('new', 'create', 'Новый чат')}
    ${button('close', 'close', 'Закрыть ассистента')}
  </header>
  <div class="context"></div>
  <div class="scroll"><div class="column"></div></div>
  <footer>
    ${button('bottom', 'jump', 'К последнему сообщению')}
    <div class="composer">
      <textarea rows="1" aria-label="Сообщение" placeholder="Спросите что угодно…"></textarea>
      <div class="tools">
        ${button('prompts', 'plus', 'Подсказки')}
        <button data-act="models"></button>
        <button class="submit"></button>
      </div>
    </div>
    <div class="status"></div>
    <div class="foot-context"></div>
  </footer>
  <div class="menu" hidden></div>
  <div class="notice" role="status" hidden></div>`
  const scroll = get('.scroll')
  const column = get('.column')
  const input = get('textarea')
  const submit = get('.submit')
  const picker = get('[data-act="models"]')
  const popover = get('.menu')
  const notice = get('.notice')
  const jump = get('[data-act="bottom"]')
  const focus = () => (readOnly() ? get('[data-act="history"]') : input).focus({ preventScroll: true })
  let noticeTimer
  function notify(message) {
    clearTimeout(noticeTimer)
    notice.textContent = message
    notice.hidden = false
    noticeTimer = setTimeout(() => { notice.hidden = true }, 2000)
  }
  function updateInput() {
    input.style.height = 'auto'
    input.style.height = Math.min(input.scrollHeight || 24, 132) + 'px'
    submit.disabled = !pending() && !input.value.trim()
  }
  const atBottom = () => scroll.scrollHeight - scroll.clientHeight - scroll.scrollTop < 36
  const bottom = () => { scroll.scrollTop = scroll.scrollHeight }
  scroll.onscroll = () => { jump.hidden = atBottom() }
  const observer = new ResizeObserver(() => {
    if (!root.clientWidth) return
    updateInput()
    jump.hidden = atBottom()
  })
  observer.observe(scroll)
  observer.observe(column)

  function paint(pin = true) {
    const same = column.dataset.thread === current.id
    const expanded = same ? [...column.querySelectorAll('details')].map(node => node.open) : []
    column.dataset.thread = current.id
    const busy = pending()
    const gated = current.page === 'gate'
    const flow = current.page === 'flow'
    const name = get('.heading')
    name.querySelector('b').textContent = current.title
    name.disabled = gated
    name.setAttribute('aria-label', current.title)
    name.dataset.tooltip = current.title
    get('[data-act="new"]').hidden = gated
    const context = `${icon('folder')}orders-web ${icon('right')}${flow ? 'Сценарий «Экспорт заказов»' : gated ? 'Гейт · 9a26e5c4' : 'Запуск 9a26e5c4'}`
    get('.context').innerHTML = get('.foot-context').innerHTML = context
    const turns = current.turns.map(turn => bubble(turn.question) +
      (turn.stopped ? '<div class="quiet">Ответ остановлен</div>' : turn.answer ? reply(turn.answer, true) : '')
    ).join('')
    column.innerHTML = firstTurn() + turns +
      (busy ? `<div class="progress-label" role="status"><i></i>${current.id === 'working' && !current.stopped ? 'Проверяю фильтрацию…' : 'Готовлю ответ…'}</div>` : '')
    if (expanded.length) column.querySelectorAll('details').forEach((node, i) => { node.open = expanded[i] ?? node.open })
    get('.composer').hidden = readOnly()
    get('.status').innerHTML = readOnly() ? `${icon('lock')}Гейт закрыт · Только для чтения` :
      gated ? `<button data-act="sessions">${icon('gate')}${sessions[current.session]}${icon('down')}</button>` : ''
    input.value = current.draft
    input.disabled = busy
    input.placeholder = busy ? 'Ассистент работает…' : gated ? 'Задайте вопрос по гейту…' : 'Спросите что угодно…'
    picker.innerHTML = `${models[current.model]}${icon('down')}`
    picker.disabled = get('[data-act="prompts"]').disabled = busy
    submit.innerHTML = busy ? '<span></span>' : icon('arrow')
    submit.dataset.act = busy ? 'stop' : 'send'
    submit.dataset.tooltip = busy ? 'Остановить ответ' : 'Отправить'
    submit.setAttribute('aria-label', submit.dataset.tooltip)
    updateInput()
    if (pin) {
      if (current.turns.length) bottom()
      else scroll.scrollTop = 0
    }
    scroll.onscroll()
    const scene = current.id === 'closed' ? 'gate' : current.id in examples ? current.id : 'empty'
    changed(scene, flow && decision === 'accept' ? 'flow-applied' : current.page)
  }
  function hideMenu(restore = false) {
    if (popover.hidden) return
    popover.hidden = true
    if (restore) opener.focus()
    opener.setAttribute('aria-expanded', 'false')
    menu = ''
  }
  function show(id, fresh = false) {
    hideMenu()
    if (!threads.has(id) || fresh) threads.set(id, create(id))
    current = threads.get(id)
    paint()
  }
  function newChat() {
    const id = 'custom' + (++sequence)
    threads.set(id, { ...create('empty'), id, page: current.page })
    show(id)
    focus()
  }
  function history() {
    const gateContext = current.page === 'gate'
    const relevant = t => t.page !== 'gate' && (showAll || t.page === (gateContext ? 'run' : current.page))
    const row = t => item('go:' + t.id, t.page === 'gate' ? (t.id === 'closed' ? 'lock' : 'gate') : 'chat', t.title, t === current)
    return `<small>${showAll ? 'Все чаты' : 'Чаты этого экрана'}</small>
      ${[...threads.values()].filter(relevant).map(row).join('')}
      ${current.page !== 'flow' ? `<small>Гейты запуска</small>${row(threads.get('gate'))}${row(threads.get('closed'))}` : ''}
      <hr>${item('scope', 'layers', showAll ? 'Чаты этого экрана' : 'Показать все чаты')}`
  }
  function openMenu(type, trigger) {
    if (menu === type) return hideMenu(true)
    hideMenu()
    menu = type
    opener = trigger
    opener.setAttribute('aria-expanded', 'true')
    popover.className = 'menu ' + type
    const choices = (values, key, label) => `<small>${label}</small>` +
      values.map((value, i) => item(key + ':' + i, key === 'model' ? 'layers' : 'gate', value, i === current[key])).join('')
    switch (type) {
      case 'history': popover.innerHTML = history(); break
      case 'options': popover.innerHTML = item('rename', 'create', 'Переименовать') + item('remove', 'trash', 'Удалить чат'); break
      case 'rename': popover.innerHTML = `<label>Название чата<input maxlength="60" value="${escape(current.title)}"></label>
        <div class="choose"><button data-act="cancel">Отмена</button><button class="solid" data-act="save">Сохранить</button></div>`; break
      case 'remove': popover.innerHTML = `<p>Удалить чат «${escape(current.title)}»?</p>
        <div class="choose"><button data-act="cancel">Отмена</button><button class="solid" data-act="confirm">Удалить</button></div>`; break
      case 'models': popover.innerHTML = choices(models, 'model', 'Модель'); break
      case 'sessions': popover.innerHTML = choices(sessions, 'session', 'Сессия'); break
      case 'prompts': popover.innerHTML = '<small>Подсказки</small>' + suggestions(); break
    }
    if (['models', 'sessions', 'prompts'].includes(type)) {
      const offset = root.getBoundingClientRect().bottom - trigger.getBoundingClientRect().top + 8
      popover.style.bottom = Math.min(offset, root.clientHeight - 155) + 'px'
      popover.style.maxHeight = root.clientHeight - parseFloat(popover.style.bottom) - 8 + 'px'
    } else {
      popover.style.bottom = ''
      popover.style.maxHeight = ''
    }
    popover.hidden = false
    const target = popover.querySelector('input, button')
    target.focus({preventScroll: true})
    if (type === 'rename') target.select()
  }
  function send() {
    const question = input.value.trim()
    if (!question || readOnly() || pending()) return
    const thread = current
    const turn = { question }
    const answer = followUp(question)
    if (!thread.question && !thread.turns.length && thread.title === 'Новый чат') thread.title = question.slice(0, 52)
    thread.draft = ''
    thread.turns.push(turn)
    thread.busy = setTimeout(() => {
      thread.busy = null
      turn.answer = answer
      if (current === thread) {
        const resumeInput = document.activeElement === submit && !menu && !root.closest('[hidden]')
        paint(atBottom())
        if (resumeInput) focus()
      }
    }, 1400)
    paint()
    submit.focus({preventScroll: true})
  }
  async function copy(source, trigger) {
    try {
      await navigator.clipboard.writeText(source)
      trigger.innerHTML = icon('check')
      setTimeout(() => { trigger.innerHTML = icon('copy') }, 1200)
    } catch {
      const field = document.createElement('textarea')
      field.value = source
      popover.replaceChildren(field)
      popover.className = 'menu copy-text'
      popover.style.bottom = ''
      opener = trigger
      menu = 'copy-text'
      popover.hidden = false
      field.select()
      notify('Скопируйте выделенный текст')
    }
  }
  input.oninput = () => { current.draft = input.value; updateInput() }
  root.onkeydown = event => {
    if (event.isComposing) return
    if (event.key === 'Escape' && menu) { event.preventDefault(); hideMenu(true) }
    if (event.key !== 'Enter' || event.shiftKey) return
    if (event.target === input) { event.preventDefault(); send() }
    if (event.target.matches('.rename input')) get('[data-act="save"]').click()
  }
  document.addEventListener('pointerdown', event => {
    if (!popover.hidden && !popover.contains(event.target) && !opener.contains(event.target)) hideMenu()
  })
  root.onclick = event => {
    const target = event.target.closest('button[data-act]')
    if (!target) return
    const [action, key] = target.dataset.act.split(':')
    if (['history', 'options', 'prompts', 'models', 'sessions'].includes(action)) return openMenu(action, target)
    if (['rename', 'remove'].includes(action)) return openMenu(action, opener)
    if (action === 'scope') { showAll = !showAll; popover.innerHTML = history(); get('[data-act="scope"]').focus(); return }
    if (action === 'save') {
      const title = get('.rename input').value.trim()
      if (!title) return get('.rename input').focus()
      current.title = title
    }
    hideMenu(action === 'cancel')
    switch (action) {
      case 'close': close(); break
      case 'new': newChat(); break
      case 'go': show(key); break
      case 'confirm': threads.delete(current.id); newChat(); break
      case 'save': paint(false); opener.focus(); break
      case 'bottom': bottom(); break
      case 'model': case 'session': current[action] = Number(key); paint(false); focus(); break
      case 'copy-code': copy([...target.parentElement.querySelectorAll('.plus code')].map(el => el.textContent).join(String.fromCharCode(10)), target); break
      case 'copy': copy(target.closest('.reply').querySelector('.answer').innerText, target); break
      case 'prompt':
        input.value = (input.value ? input.value + ' ' : '') + prompts[current.page][key][1]
        input.oninput()
        focus()
        break
      case 'accept': case 'decline': decision = action; paint(false); break
      case 'send': send(); break
      case 'stop':
        if (current.busy) {
          clearTimeout(current.busy)
          current.busy = null
          current.turns.at(-1).stopped = true
        } else current.stopped = true
        paint()
        focus()
        break
      case 'again':
        if (pending()) break
        const answer = target.closest('.reply').querySelector('.answer')
        const previous = answer.innerHTML
        target.disabled = true
        answer.innerHTML = '<div class="progress-label"><i></i>Готовлю ответ…</div>'
        setTimeout(() => { answer.innerHTML = previous; target.disabled = false }, 1100)
        break
    }
  }
  for (const id of ['run', 'flow', 'gate', 'closed']) threads.set(id, create(id))
  show(initial)
  // Вкладки открывают примеры. История возвращает к уже начатой переписке.
  return {
    focus,
    show(id) {
      if (id === 'flow') decision = ''
      if (id === 'empty' && threads.get(id)?.turns.length) {
        const old = threads.get(id)
        old.id = 'custom' + (++sequence)
        threads.set(old.id, old)
        threads.delete(id)
      }
      show(id, id === 'working' && threads.get(id)?.stopped)
    },
  }
}
