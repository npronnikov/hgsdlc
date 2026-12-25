import { afterEach, describe, expect, it } from 'vitest';
import { i18n } from '@shared/i18n/index';
import {
  ACTIVITY_CATEGORY_KEYS,
  ACTIVITY_EVENT_TYPES,
  activityAuthMethodLabel,
  activityCategoryLabel,
  activityCategoryLock,
  activityCategoryOf,
  activityHistoryPath,
  activityNotes,
  activityPageFromSearch,
  activityTypeLabel,
  activityTypeTone,
  buildActivityQuery,
  buildActivitySearch,
  dayRangeFilters,
  describeActivityEvent,
  extractFieldChanges,
  formatActivityTime,
  hasActiveFilters,
  humanize,
  isTypeDisabled,
  isTypeUnavailable,
  effectiveFilters,
  parseActivitySearch,
  presetFilters,
  utcCalendarDate,
  withoutContextFilters,
  type ActivityCategorySettings,
  type ActivityEventType,
  type ActivityLabel,
  type UserActivityEvent,
} from './index';

// заглушка перевода: возвращает ключ с подставленными опциями, чтобы проверять и то, и другое
function recorder(): { t: ActivityLabel; keys: string[] } {
  const keys: string[] = [];
  const t = ((key: string, options?: Record<string, unknown>) => {
    keys.push(key);
    return options ? `${key}|${JSON.stringify(options)}` : key;
  }) as ActivityLabel;
  return { t, keys };
}

function event(patch: Partial<UserActivityEvent>): UserActivityEvent {
  return {
    seq: 1,
    occurred_at: '2026-11-22T12:41:07Z',
    user_id: 'alice',
    username_snapshot: 'Alice',
    event_type: 'USER_MUTATION',
    category: 'user_mutation',
    action: 'run_schedules.pause',
    result: 'SUCCESS',
    ...patch,
  };
}

/** Системное событие: его пишет платформа, а не человек. */
function runEvent(
  eventType: ActivityEventType,
  action: string,
  details: Record<string, unknown> = {},
  patch: Partial<UserActivityEvent> = {},
): UserActivityEvent {
  return event({
    event_type: eventType,
    category: activityCategoryOf(eventType),
    user_id: 'system',
    username_snapshot: 'system',
    action,
    entity_type: 'run',
    entity_id: '9f1c2d3e-0000-4000-8000-000000000001',
    entity_title: 'nightly-main',
    details,
    ...patch,
  });
}

afterEach(async () => {
  await i18n.changeLanguage('en');
});

describe('activityModel.taxonomy', () => {
  it('covers the 17 event types of UserActivityType and the 8 switchable categories of ActivityCategory', () => {
    expect(ACTIVITY_EVENT_TYPES).toHaveLength(17);
    expect(ACTIVITY_CATEGORY_KEYS).toHaveLength(8);
    expect(new Set(ACTIVITY_EVENT_TYPES.map(activityCategoryOf))).toEqual(new Set(ACTIVITY_CATEGORY_KEYS));
  });

  it('puts every type of the extended contract into its category', () => {
    expect(activityCategoryOf('ACCESS_DENIED')).toBe('auth');
    expect(activityCategoryOf('JOURNAL_ACCESSED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_PURGED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_ARCHIVED')).toBe('export');
    expect(activityCategoryOf('EXPORT')).toBe('export');
    expect(activityCategoryOf('AUDIT_DELIVERY_FAILED')).toBe('system');
  });

  it('gives every type and category a name in both locales', async () => {
    const names: Record<'en' | 'ru', string[]> = { en: [], ru: [] };
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const type of ACTIVITY_EVENT_TYPES) {
        // нет перевода — i18next возвращает сам ключ
        expect(activityTypeLabel(type, i18n.t)).not.toBe(`activity.type.${type}`);
      }
      for (const key of ACTIVITY_CATEGORY_KEYS) {
        expect(activityCategoryLabel(key, i18n.t)).not.toBe(`activity.category.${key}`);
      }
      names[language] = [
        ...ACTIVITY_EVENT_TYPES.map((type) => activityTypeLabel(type, i18n.t)),
        ...ACTIVITY_CATEGORY_KEYS.map((key) => activityCategoryLabel(key, i18n.t)),
      ];
    }
    // русская локаль не подменяется английским фолбэком: каждый перевод отличается от английского
    expect(names.ru).toHaveLength(names.en.length);
    names.ru.forEach((russian, index) => expect(russian).not.toBe(names.en[index]));
  });

  it('colours a type by how much attention it deserves', () => {
    // попытка обратиться к ресурсу без прав — того же ряда, что и неудачный вход
    expect(activityTypeTone('LOGIN_FAILED')).toBe('err');
    expect(activityTypeTone('ACCESS_DENIED')).toBe('err');
    // строки журнала удалены, журнал недосчитался событий
    expect(activityTypeTone('JOURNAL_PURGED')).toBe('warn');
    expect(activityTypeTone('AUDIT_DELIVERY_FAILED')).toBe('warn');
    // работа платформы без действия человека; просмотр остаётся нейтральным
    for (const type of ['JOURNAL_ACCESSED', 'JOURNAL_ARCHIVED'] as const) {
      expect(activityTypeTone(type)).toBe('info');
    }
    expect(activityTypeTone('USER_VIEW')).toBe('neutral');
    expect(activityTypeTone('SOMETHING_NEW')).toBe('neutral');
  });

  it('names the way the request was authenticated and tolerates a method it does not know', async () => {
    await i18n.changeLanguage('en');
    expect(activityAuthMethodLabel('session', i18n.t)).toBe('Session');
    expect(activityAuthMethodLabel('oidc', i18n.t)).toBe('OIDC');
    expect(activityAuthMethodLabel('api_key', i18n.t)).toBe('API key');
    await i18n.changeLanguage('ru');
    expect(activityAuthMethodLabel('session', i18n.t)).toBe('Сессия');
    expect(activityAuthMethodLabel('api_key', i18n.t)).toBe('API-ключ');
    // неизвестный способ показывается читаемым идентификатором, отсутствие — пустой строкой
    expect(activityAuthMethodLabel('saml_ad', i18n.t)).toBe('saml ad');
    expect(activityAuthMethodLabel(undefined, i18n.t)).toBe('');
  });

  it('marks a type as disabled by its category, not by code', () => {
    expect(isTypeDisabled('LOGIN_FAILED', ['auth'])).toBe(true);
    expect(isTypeDisabled('LOGIN', ['user_view'])).toBe(false);
    expect(isTypeDisabled('USER_VIEW', ['user_view'])).toBe(true);
    expect(isTypeDisabled('LOGIN', undefined)).toBe(false);
  });

  it('humanizes identifiers for entities the locale does not know', () => {
    expect(humanize('run_schedules.pause')).toBe('run schedules pause');
    expect(humanize('external_gate_adapter')).toBe('external gate adapter');
    expect(humanize(null)).toBe('');
  });
});

describe('activityModel.filters', () => {
  it('builds query only from the filters that are set', () => {
    const params = buildActivityQuery({ types: ['LOGIN', 'LOGOUT'], q: '  203.0.113  ', result: 'DENIED' }, 2, 20);
    expect(Object.fromEntries(params)).toEqual({
      types: 'LOGIN,LOGOUT', q: '203.0.113', result: 'DENIED', page: '2', size: '20',
    });
    // без номера страницы — прежний способ, по курсору (выгрузка)
    expect(buildActivityQuery({}).toString()).toBe('');
    // первая страница по номерам тоже названа явно: только с ним сервер отвечает общим числом строк
    expect(buildActivityQuery({ user: 'demo_peter' }, 0).toString()).toBe('user=demo_peter&page=0');
  });

  it('sends the filters that come from a link — user, entity and project — to the server', () => {
    const params = buildActivityQuery({ user: 'demo_peter', entity_type: 'run', entity_id: '0b095e35', project_id: '6b6fc84b' });
    expect(Object.fromEntries(params)).toEqual({
      user: 'demo_peter', project_id: '6b6fc84b', entity_type: 'run', entity_id: '0b095e35',
    });
    // пресет — только подсветка чипа, серверу он не нужен
    expect(buildActivityQuery({ types: ['LOGIN_FAILED'], preset: 'failedLogins' }).toString()).toBe('types=LOGIN_FAILED');
  });

  it('presets narrow the journal to one question', () => {
    const now = new Date('2026-11-22T12:40:00Z');
    expect(presetFilters('lastHour', now)).toEqual({ from: '2026-11-22T11:40:00.000Z', preset: 'lastHour' });
    expect(presetFilters('failedLogins', now)).toEqual({ types: ['LOGIN_FAILED'], preset: 'failedLogins' });
    expect(presetFilters('adminActions', now).types).toEqual([
      'ADMIN_SETTINGS_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED',
    ]);
  });

  it('knows whether any filter is active', () => {
    expect(hasActiveFilters({})).toBe(false);
    expect(hasActiveFilters({ types: [] })).toBe(false);
    expect(hasActiveFilters({ q: 'x' })).toBe(true);
    expect(hasActiveFilters({ from: '2026-11-01T00:00:00Z' })).toBe(true);
    // фильтры, которые приходят только ссылкой, — тоже фильтры: их можно снять кнопкой сброса
    expect(hasActiveFilters({ user: 'demo_peter' })).toBe(true);
    expect(hasActiveFilters({ entity_type: 'run', entity_id: '0b095e35' })).toBe(true);
    expect(hasActiveFilters({ project_id: '6b6fc84b' })).toBe(true);
  });

  it('period picked by days covers the whole of the first and the last day — the UTC day the time column shows', () => {
    // журнал показывает время в UTC: «26 ноября» в фильтре — это сутки 26.11 по UTC, а не пояса браузера
    expect(dayRangeFilters(new Date(2026, 10, 26, 15, 30), new Date(2026, 10, 28, 9, 0))).toEqual({
      from: '2026-11-26T00:00:00.000Z',
      to: '2026-11-28T23:59:59.999999Z',
    });
    expect(dayRangeFilters(new Date(2026, 10, 26), null)).toEqual({ from: '2026-11-26T00:00:00.000Z', to: undefined });
    expect(dayRangeFilters(null, null)).toEqual({ from: undefined, to: undefined });
  });

  it('ends the period on the last microsecond of the day: the server compares inclusively and stores microseconds', () => {
    const bounds = dayRangeFilters(new Date(2026, 11, 13), new Date(2026, 11, 13));
    // мгновенье в микросекундах — как его сравнивает хранилище: включительно, до микросекунды
    const micros = (instant: string): number => Math.floor(Date.parse(`${instant.slice(0, 19)}Z`) / 1000) * 1_000_000
      + Number((instant.split('.')[1] ?? '').replace(/[^0-9].*$/, '').padEnd(6, '0').slice(0, 6));
    // событие 23:59:59.999456 показывается как 13.12 23:59:59 и принадлежит дню 13.12:
    // прежняя граница до миллисекунды (…999Z) его теряла, а следующие сутки включили бы их полночь
    expect(micros('2026-12-13T23:59:59.999456Z') <= micros('2026-12-13T23:59:59.999Z')).toBe(false);
    expect(micros('2026-12-13T23:59:59.999456Z') <= micros(bounds.to!)).toBe(true);
    expect(micros('2026-12-13T23:59:59.999999Z') <= micros(bounds.to!)).toBe(true);
    expect(micros('2026-12-14T00:00:00.000000Z') <= micros(bounds.to!)).toBe(false);
    // граница переживает адрес страницы и остаётся тем же днём для выбора периода
    expect(parseActivitySearch(buildActivitySearch(bounds)).to).toBe('2026-12-13T23:59:59.999999Z');
    expect(buildActivityQuery(bounds).toString()).toContain('to=2026-12-13T23%3A59%3A59.999999Z');
    expect(utcCalendarDate(bounds.to!).getDate()).toBe(13);
  });

  it('shows the period picker the same calendar day the time column shows', () => {
    // 21:00 UTC 26 ноября — в поясе UTC+3 уже 27-е; выбор периода должен показывать 26-е, как колонка времени
    const shown = utcCalendarDate('2026-11-26T21:00:00Z');
    expect([shown.getFullYear(), shown.getMonth(), shown.getDate()]).toEqual([2026, 10, 26]);
  });

  it('formats the journal time in UTC with seconds and an explicit zone, whatever the browser zone is', () => {
    expect(formatActivityTime('2026-12-13T20:56:31Z')).toBe('13.12.2026 20:56:31 UTC');
    // доли секунды хранилища не показываются
    expect(formatActivityTime('2026-12-13T20:56:31.373485Z')).toBe('13.12.2026 20:56:31 UTC');
    // конец суток по UTC не становится «завтрашним» числом
    expect(formatActivityTime('2026-12-31T23:30:05Z')).toBe('31.12.2026 23:30:05 UTC');
    expect(formatActivityTime('2026-12-31T23:30:05+03:00')).toBe('31.12.2026 20:30:05 UTC');
    expect(formatActivityTime(null)).toBe('—');
    expect(formatActivityTime('not a date')).toBe('—');
  });

  it('keeps the filters of a selection in the page address and reads them back', () => {
    const filters = {
      types: ['LOGIN', 'LOGIN_FAILED'] as ActivityEventType[], q: 'demo_peter', result: 'DENIED' as const,
      from: '2026-11-26T00:00:00.000Z', to: '2026-11-28T23:59:59.999Z', preset: 'lastHour' as const,
      user: 'demo_peter', project_id: '6b6fc84b', entity_type: 'run', entity_id: '0b095e35',
    };
    const search = buildActivitySearch(filters, 3);
    expect(search.toString()).toBe(
      'types=LOGIN%2CLOGIN_FAILED&q=demo_peter&result=DENIED&from=2026-11-26T00%3A00%3A00.000Z&to=2026-11-28T23%3A59%3A59.999Z'
      + '&user=demo_peter&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35&preset=lastHour&page=3',
    );
    expect(parseActivitySearch(search)).toEqual(filters);
    // без фильтров и с одной страницей адрес остаётся чистым
    expect(buildActivitySearch({}).toString()).toBe('');
  });

  it('drops what the server would reject from a hand-edited address', () => {
    const parsed = parseActivitySearch(new URLSearchParams(
      'types=LOGIN,NOT_A_TYPE,LOGIN&result=WHATEVER&from=yesterday&to=2026-11-28T00:00:00Z&preset=none&q=%20%20&user=%20',
    ));
    expect(parsed).toEqual({ types: ['LOGIN'], to: '2026-11-28T00:00:00Z' });
    // пустой адрес — журнал без фильтров
    expect(parseActivitySearch(new URLSearchParams())).toEqual({});
    // номер страницы: целое и не меньше единицы; ноль, дробь и текст — первая страница
    expect(activityPageFromSearch(new URLSearchParams('page=4'))).toBe(4);
    expect(activityPageFromSearch(new URLSearchParams('page=0'))).toBe(1);
    expect(activityPageFromSearch(new URLSearchParams('page=2.7'))).toBe(1);
    expect(activityPageFromSearch(new URLSearchParams('page=999999'))).toBe(999999);
    expect(activityPageFromSearch(new URLSearchParams())).toBe(1);
  });

  it('applies a quick filter named in the address alone as its button does, explicit values winning', () => {
    // ссылка «неудачные входы» без явных типов — та же выборка, что по кнопке фильтра
    expect(buildActivityQuery({ preset: 'failedLogins' }).toString()).toBe('types=LOGIN_FAILED');
    expect(buildActivityQuery({ preset: 'adminActions' }).get('types'))
      .toBe('ADMIN_SETTINGS_CHANGED,ADMIN_USER_CHANGED,ADMIN_AUDIT_TOGGLED');
    // прочие фильтры адреса остаются
    expect(buildActivityQuery({ preset: 'exports', user: 'demo_peter' }).toString()).toBe('types=EXPORT&user=demo_peter');
    // «за последний час» отсчитывается от момента запроса
    expect(effectiveFilters({ preset: 'lastHour' }, new Date('2026-12-21T10:00:00Z')))
      .toEqual({ from: '2026-12-21T09:00:00.000Z', preset: 'lastHour' });
    // явные значения адреса важнее фильтра
    expect(buildActivityQuery({ preset: 'failedLogins', types: ['LOGIN'] }).toString()).toBe('types=LOGIN');
    expect(effectiveFilters({ preset: 'lastHour', from: '2026-12-01T00:00:00Z' }, new Date('2026-12-21T10:00:00Z')).from)
      .toBe('2026-12-01T00:00:00Z');
    // без фильтра адреса ничего не подставляется
    expect(effectiveFilters({ user: 'demo_peter' })).toEqual({ user: 'demo_peter' });
    expect(buildActivityQuery({}).toString()).toBe('');
  });

  it('drops the context filters that a reader who sees only the fact of an event may not send, and keeps the rest', () => {
    // ссылка, переданная аудитором: поиск, пользователь, проект и сущность; тип, результат и период — о самом событии
    const linked = parseActivitySearch(new URLSearchParams(
      'types=LOGIN&q=mallory&result=DENIED&from=2026-11-26T00:00:00Z&user=mallory&project_id=6b6fc84b&entity_type=team&entity_id=15c64ce4&preset=failedLogins',
    ));
    const fact = withoutContextFilters(linked);
    expect(fact).toEqual({ types: ['LOGIN'], result: 'DENIED', from: '2026-11-26T00:00:00Z', preset: 'failedLogins' });
    // фильтры ссылки не меняются: выборку аудитора они описывают по-прежнему
    expect(linked).toMatchObject({ q: 'mallory', user: 'mallory', project_id: '6b6fc84b', entity_type: 'team', entity_id: '15c64ce4' });
    // в запрос и в адрес уходят только фильтры факта — то, что сервер закрыл не аудиторам, не посылается
    expect(buildActivityQuery(fact, 0).toString()).toBe('types=LOGIN&result=DENIED&from=2026-11-26T00%3A00%3A00Z&page=0');
    expect(buildActivitySearch(fact).toString()).toBe('types=LOGIN&result=DENIED&from=2026-11-26T00%3A00%3A00Z&preset=failedLogins');
    // выборка без фильтров контекста остаётся той же
    expect(withoutContextFilters({ types: ['LOGIN'], preset: 'lastHour' })).toEqual({ types: ['LOGIN'], preset: 'lastHour' });
    expect(withoutContextFilters({})).toEqual({});
    // фильтры контекста не возвращаются и адресом
    expect(hasActiveFilters(fact)).toBe(true);
    expect(hasActiveFilters(withoutContextFilters({ q: 'mallory', user: 'demo_peter' }))).toBe(false);
  });

  it('builds the address of a selection by entity or project for the links of the event card', () => {
    expect(activityHistoryPath({ entity_type: 'run', entity_id: '9f1c2d3e' })).toBe('/user-activity?entity_type=run&entity_id=9f1c2d3e');
    expect(activityHistoryPath({ project_id: '6b6fc84b-550c-4aa8-9a5d-efd21574db15' }))
      .toBe('/user-activity?project_id=6b6fc84b-550c-4aa8-9a5d-efd21574db15');
    expect(parseActivitySearch(new URLSearchParams(activityHistoryPath({ project_id: 'p-1' }).split('?')[1]))).toEqual({ project_id: 'p-1' });
  });

});

describe('activityModel.describeActivityEvent', () => {
  it('names the account that failed to sign in and never leaks the password field', () => {
    const { t, keys } = recorder();
    const text = describeActivityEvent(event({
      event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED',
      details: { attempted_username: 'mallory' },
    }), t);
    expect(text).toBe('activity.action.loginFailed|{"username":"mallory"}');
    expect(keys).toEqual(['activity.action.loginFailed']);
  });

  it('explains administrative changes by the settings section and by the account entity', () => {
    const { t } = recorder();
    // запрос к учётной записи (успех и неудача) пишет перехватчик именем маршрута — читается как всякое действие маршрута
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', entity_type: 'user', entity_title: 'bob',
    }), t)).toBe('activity.action.updated|{"entity":"user"}');
    // глагола «password» заглушка перевода не знает — читается понятным идентификатором
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.password', entity_type: 'user', entity_title: 'bob',
    }), t)).toBe('activity.action.generic|{"entity":"User","action":"password"}');
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_SETTINGS_CHANGED', category: 'admin', action: 'settings.scm_providers.create',
    }), t)).toBe('activity.action.settingsChanged|{"section":"scm providers"}');
  });

  it('turns a route-derived action into a sentence about the entity', () => {
    const { t, keys } = recorder();
    // перевод, вернувший ключ, означает «нет подписи» — тогда сущность читается из идентификатора
    expect(describeActivityEvent(event({ action: 'projects.create', entity_type: 'project' }), t))
      .toBe('activity.action.created|{"entity":"project"}');
    expect(describeActivityEvent(event({ action: 'run_schedules.pause', entity_type: 'run_schedule' }), t))
      .toBe('activity.action.generic|{"entity":"Run schedule","action":"pause"}');
    expect(keys).toContain('activity.entity.project');
    expect(keys).toContain('activity.verb.pause');
  });

  it('says what happened to the entity when the action name does not tell it', async () => {
    await i18n.changeLanguage('en');
    // у профиля запуска одно имя действия на создание и изменение — вид операции виден из details
    expect(describeActivityEvent(event({ action: 'projects.launch_profiles', entity_type: 'launch_profile', details: { changes: { gate_mode: { old: 'a', new: 'b' } } } }), i18n.t))
      .toBe('Changed: launch profile');
    expect(describeActivityEvent(event({ action: 'projects.launch_profiles', entity_type: 'launch_profile', details: { created: { name: 'nightly' } } }), i18n.t))
      .toBe('Created: launch profile');
    // включение и выключение сервера MCP записаны одним действием — направление подсказывает разница
    expect(describeActivityEvent(event({ action: 'projects.mcp_servers.enabled', entity_type: 'mcp_server', details: { enabled: { old: true, new: false } } }), i18n.t))
      .toBe('Switched off: MCP server');
    expect(describeActivityEvent(event({ action: 'projects.mcp_servers.enabled', entity_type: 'mcp_server', details: { enabled: { old: false, new: true } } }), i18n.t))
      .toBe('Switched on: MCP server');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(event({ action: 'projects.launch_profiles', entity_type: 'launch_profile', details: { changes: {} } }), i18n.t))
      .toBe('Изменение: профиль запуска');
    expect(describeActivityEvent(event({ action: 'projects.mcp_servers.enabled', entity_type: 'mcp_server', details: { enabled: { old: true, new: false } } }), i18n.t))
      .toBe('Выключение: сервер MCP');
    expect(describeActivityEvent(event({ action: 'projects.mcp_servers.enabled', entity_type: 'mcp_server', details: { enabled: { old: false, new: true } } }), i18n.t))
      .toBe('Включение: сервер MCP');
    // известный глагол важнее формы details: пауза расписания остаётся паузой, хотя записана через changes
    expect(describeActivityEvent(event({ action: 'run_schedules.pause', entity_type: 'run_schedule', details: { changes: { status: { old: 'ACTIVE', new: 'PAUSED' } } } }), i18n.t))
      .toBe('Расписание: пауза');
  });

  it('names in words the entities the journal writes without a caption yet', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(event({ action: 'settings.scm_providers.create', entity_type: 'scm_provider' }), i18n.t)).toBe('Created: SCM provider');
    expect(describeActivityEvent(event({ action: 'settings.mcp_servers.create', entity_type: 'mcp_server' }), i18n.t)).toBe('Created: MCP server');
    expect(describeActivityEvent(event({ action: 'assistant.conversations.rename', entity_type: 'assistant_conversation' }), i18n.t))
      .toBe('Assistant conversation: rename');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(event({ action: 'settings.scm_providers.create', entity_type: 'scm_provider' }), i18n.t)).toBe('Создание: провайдер SCM');
    expect(describeActivityEvent(event({ action: 'settings.mcp_servers.create', entity_type: 'mcp_server' }), i18n.t)).toBe('Создание: сервер MCP');
    expect(describeActivityEvent(event({ action: 'assistant.conversations.rename', entity_type: 'assistant_conversation' }), i18n.t))
      .toBe('Беседа с ассистентом: переименование');
  });

  it('names a manual launch from a schedule after its flow, not as a planner run', () => {
    const { t } = recorder();
    expect(describeActivityEvent(event({
      event_type: 'USER_MUTATION', action: 'run_schedules.trigger', entity_type: 'run',
      entity_title: 'flow@test', details: { flow: 'flow@test' },
    }), t)).toBe('activity.action.scheduleTriggered|{"flow":"flow@test"}');
    expect(describeActivityEvent(event({
      event_type: 'USER_MUTATION', action: 'run_schedules.trigger', entity_type: 'run', entity_title: 'flow@test',
    }), t)).toBe('activity.action.scheduleTriggered|{"flow":"flow@test"}');
  });

  it('knows the types whose recording is not implemented', () => {
    const categories: ActivityCategorySettings[] = [
      { key: 'user_view', retention_days: 90, capture_available: false },
      { key: 'auth', retention_days: 365, capture_available: true },
    ];
    expect(isTypeUnavailable('USER_VIEW', categories)).toBe(true);
    expect(isTypeUnavailable('LOGIN', categories)).toBe(false);
    expect(isTypeUnavailable('LOGIN', undefined)).toBe(false);
    expect(isTypeUnavailable('LOGIN', [])).toBe(false);
  });

  it('counts exported rows with a plural form', () => {
    const { t } = recorder();
    expect(describeActivityEvent(event({
      event_type: 'EXPORT', category: 'export', action: 'user_activity.export.csv', details: { rows: 512, format: 'csv' },
    }), t)).toBe('activity.action.export|{"count":512}');
  });

  it('reads the switching of an MCP server and the product owner access from the action names the backend writes', async () => {
    const mcp = (action: string, eventType: ActivityEventType, enabled: boolean): string => describeActivityEvent(event({
      event_type: eventType, category: activityCategoryOf(eventType), action, entity_type: 'mcp_server',
      details: { changes: { enabled: { old: !enabled, new: enabled } } },
    }), i18n.t);
    // доступ product owner выдан или снят у профиля запуска (UserActivityRoutesTest: oppositeOperationsOfOneRouteGetDistinctNames)
    const access = (action: string): string => describeActivityEvent(event({
      action, entity_type: 'launch_profile',
      details: { changes: { shared_with_product_owner: { old: false, new: true } } },
    }), i18n.t);
    await i18n.changeLanguage('en');
    expect(mcp('projects.mcp_servers.disable', 'USER_MUTATION', false)).toBe('Switched off: MCP server');
    expect(mcp('projects.mcp_servers.enable', 'USER_MUTATION', true)).toBe('Switched on: MCP server');
    // сервер из общих настроек записывается типом ADMIN_SETTINGS_CHANGED
    expect(mcp('settings.mcp_servers.disable', 'ADMIN_SETTINGS_CHANGED', false)).toBe('Switched off: MCP server');
    expect(mcp('settings.mcp_servers.enable', 'ADMIN_SETTINGS_CHANGED', true)).toBe('Switched on: MCP server');
    expect(access('projects.launch_profiles.product_owner_access.grant')).toBe('Product owner access granted: launch profile');
    expect(access('projects.launch_profiles.product_owner_access.revoke')).toBe('Product owner access revoked: launch profile');
    // запрос отклонён или закончился ошибкой: изменения не было, действие носит имя маршрута — выдачи и отзыва не было
    expect(access('projects.launch_profiles.product_owner_access')).toBe('Launch profile: product owner access');
    await i18n.changeLanguage('ru');
    expect(mcp('projects.mcp_servers.disable', 'USER_MUTATION', false)).toBe('Выключение: сервер MCP');
    expect(mcp('projects.mcp_servers.enable', 'USER_MUTATION', true)).toBe('Включение: сервер MCP');
    expect(mcp('settings.mcp_servers.disable', 'ADMIN_SETTINGS_CHANGED', false)).toBe('Выключение: сервер MCP');
    expect(mcp('settings.mcp_servers.enable', 'ADMIN_SETTINGS_CHANGED', true)).toBe('Включение: сервер MCP');
    expect(access('projects.launch_profiles.product_owner_access.grant')).toBe('Доступ владельца продукта выдан: профиль запуска');
    expect(access('projects.launch_profiles.product_owner_access.revoke')).toBe('Доступ владельца продукта отозван: профиль запуска');
    expect(access('projects.launch_profiles.product_owner_access')).toBe('Профиль запуска: доступ владельца продукта');
  });

  it('says in Russian what happened: a request by API key, a failed sign-in, and switching without the gender of the entity', async () => {
    await i18n.changeLanguage('ru');
    // событие — запрос по ключу, слитый в минуту, а не вход; английская подпись говорит то же
    expect(describeActivityEvent(event({ event_type: 'API_KEY_USED', category: 'api_key_used', action: 'api_key.authenticated', entity_title: 'ci-bot' }), i18n.t))
      .toBe('Запрос по API-ключу «ci-bot»');
    // неудача названа в подписи, а не только в чипах типа и результата
    expect(describeActivityEvent(event({ event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', details: { attempted_username: 'mallory' } }), i18n.t))
      .toBe('Неудачный вход: учётная запись «mallory»');
    // фраза одна для сущностей любого рода — расписание и учётная запись
    expect(describeActivityEvent(event({ action: 'x.things.enable', entity_type: 'run_schedule' }), i18n.t)).toBe('Включение: расписание');
    expect(describeActivityEvent(event({ action: 'x.things.disable', entity_type: 'user' }), i18n.t)).toBe('Выключение: учётная запись');
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(event({ event_type: 'API_KEY_USED', category: 'api_key_used', action: 'api_key.authenticated', entity_title: 'ci-bot' }), i18n.t))
      .toBe('Request with API key «ci-bot»');
  });

  it('names the page the same way in the menu and in the document title', async () => {
    await i18n.changeLanguage('ru');
    expect(i18n.t('route.userActivity')).toBe('Журнал действий');
    expect(i18n.t('route.userActivity')).toBe(i18n.t('nav.userActivity'));
  });

  it('separates a rejected journal settings change from an applied one', async () => {
    await i18n.changeLanguage('en');
    const change = (action: string): string => describeActivityEvent(event({
      event_type: 'ADMIN_AUDIT_TOGGLED', category: 'admin', action, entity_type: 'activity_category', entity_id: 'auth',
      details: { category: 'auth' },
    }), i18n.t);
    expect(change('audit.category.updated')).toBe('Journal settings changed: Sign-in and sign-out');
    expect(change('audit.category.rejected')).toBe('Journal settings change rejected: Sign-in and sign-out');
  });
});

/** [тип, действие, details, английская подпись, русская подпись] */
type SentenceCase = [ActivityEventType, string, Record<string, unknown>, string, string];

const JOURNAL_SENTENCES: SentenceCase[] = [
  ['JOURNAL_ACCESSED', 'user_activity.list', { records_number: 25 }, 'Activity journal opened · 25 records', 'Открыт журнал действий · 25 записей'],
  ['JOURNAL_ACCESSED', 'user_activity.list', {}, 'Activity journal opened', 'Открыт журнал действий'],
  ['JOURNAL_PURGED', 'journal.purged', { reason: 'retention', rows: 500, category: 'auth' },
    'Activity journal purged: retention period expired · 500 records', 'Очистка журнала действий: истёк срок хранения · 500 записей'],
  ['JOURNAL_PURGED', 'journal.purged', { reason: 'overflow', rows: 120 },
    'Activity journal purged: storage limit reached · 120 records', 'Очистка журнала действий: переполнение хранилища · 120 записей'],
  ['JOURNAL_PURGED', 'journal.purged', {}, 'Activity journal purged', 'Очистка журнала действий'],
  ['JOURNAL_ARCHIVED', 'journal.archived', { rows: 300, category: 'export' },
    'Activity journal archived · 300 records', 'Архивация журнала действий · 300 записей'],
  ['AUDIT_DELIVERY_FAILED', 'audit.delivery_lost', { lost_events: 3, delayed_events: 40 },
    'Activity journal: events lost, the store did not accept them', 'Журнал действий: события потеряны — хранилище не приняло запись'],
  ['AUDIT_DELIVERY_FAILED', 'audit.delivery_recovered', { delayed_events: 40, lost_events: 0 },
    'Activity journal: delivery recovered, delayed events were written', 'Журнал действий: запись восстановлена, события дописаны с задержкой'],
];

describe('activityModel.describeActivityEvent.system', () => {
  async function expectInBothLocales(
    cases: SentenceCase[],
    make: (type: ActivityEventType, action: string, details: Record<string, unknown>) => UserActivityEvent,
  ): Promise<void> {
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const [type, action, details, english, russian] of cases) {
        expect(describeActivityEvent(make(type, action, details), i18n.t), `${type} ${action} (${language})`)
          .toBe(language === 'en' ? english : russian);
      }
    }
  }

  it('names the access to the journal, its purge and archive, and the delivery report', async () => {
    await expectInBothLocales(JOURNAL_SENTENCES, (type, action, details) => runEvent(type, action, details, { entity_type: 'user_activity' }));
  });

  it('names a worker command after the command and the worker', async () => {
    const cases: [string, string, string][] = [
      ['runtime.server_state.workers.drain', 'Worker drain requested: worker «worker-7»',
        'Воркер переведён на завершение текущих запусков: воркер «worker-7»'],
      ['runtime.server_state.workers.shutdown', 'Worker shutdown requested: worker «worker-7»',
        'Запрошена остановка воркера: воркер «worker-7»'],
      ['runtime.server_state.workers.recovery.confirm', 'Previous worker instance stop confirmed: worker «worker-7»',
        'Подтверждена остановка прежнего экземпляра воркера: воркер «worker-7»'],
    ];
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const [action, english, russian] of cases) {
        const command = event({
          event_type: 'ADMIN_SETTINGS_CHANGED', category: 'admin', action,
          entity_type: 'worker', entity_id: 'worker-7', entity_title: 'worker-7',
          details: { worker_id: 'worker-7' },
        });
        expect(describeActivityEvent(command, i18n.t), `${action} (${language})`)
          .toBe(language === 'en' ? english : russian);
      }
    }
  });

  it('names an action it does not know by its type instead of mixing a technical fragment into the sentence', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(runEvent('AUDIT_DELIVERY_FAILED', 'audit.something_new', {}, { entity_type: 'user_activity' }), i18n.t))
      .toBe('Journal delivery');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(runEvent('AUDIT_DELIVERY_FAILED', 'audit.something_new', {}, { entity_type: 'user_activity' }), i18n.t))
      .toBe('Доставка журнала');
  });

  it('signs the purge and the archive of the journal by their type, whatever the action', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(runEvent('JOURNAL_PURGED', 'journal.compacted', { rows: 10 }), i18n.t)).toBe('Activity journal purged · 10 records');
    // доступ к журналу с неизвестным действием — названием типа, а не «журнал действий: <код>»
    expect(describeActivityEvent(runEvent('JOURNAL_ACCESSED', 'user_activity.something_new', { records_number: 3 }, { entity_type: 'user_activity' }), i18n.t))
      .toBe('Journal access · 3 records');
  });

  it('composes the sentence from a phrase and a subject key', () => {
    const { t, keys } = recorder();
    const command = event({
      event_type: 'ADMIN_SETTINGS_CHANGED', category: 'admin', action: 'runtime.server_state.workers.drain',
      entity_type: 'worker', entity_id: 'worker-7', entity_title: 'worker-7',
    });
    expect(describeActivityEvent(command, t)).toBe('activity.action.workerDrained: activity.subject.worker|{"value":"worker-7"}');
    expect(describeActivityEvent({ ...command, entity_title: undefined }, t)).not.toContain('undefined');
    expect(keys).toContain('activity.action.workerDrained');
  });
});

describe('activityModel.describeActivityEvent.accessAndView', () => {
  const denied = (action: string, patch: Partial<UserActivityEvent> = {}): UserActivityEvent => event({
    event_type: 'ACCESS_DENIED', category: 'auth', action, result: 'DENIED', user_id: 'bob', username_snapshot: 'Bob',
    http_method: 'GET', http_path: '/api/projects/p-1', status_code: 403, ...patch,
  });
  const view = (action: string, details: Record<string, unknown>, patch: Partial<UserActivityEvent> = {}): UserActivityEvent => event({
    event_type: 'USER_VIEW', category: 'user_view', action, details, ...patch,
  });

  it('leads with the denial and names the resource that was asked for', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(denied('projects.get', { entity_type: 'project', entity_id: 'p-1' }), i18n.t)).toBe('Access denied: project');
    // у сущности есть название — оно в подписи: «над чем» видно в строке, а не только в карточке
    const skill = denied('skills.save', { entity_type: 'skill', entity_id: 's-1', entity_title: 'demo-skill-commit-message' });
    expect(describeActivityEvent(skill, i18n.t)).toBe('Access denied: skill «demo-skill-commit-message»');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(denied('projects.get', { entity_type: 'project', entity_id: 'p-1' }), i18n.t)).toBe('Отказано в доступе: проект');
    expect(describeActivityEvent(skill, i18n.t)).toBe('Отказано в доступе: навык «demo-skill-commit-message»');
  });

  it('names the request itself when the route is unknown or its entity type is unreadable', async () => {
    const unknownRoute = denied('http.get', { http_path: '/api/settings/user-activity' });
    const unreadableType = denied('runtime.acp.processes.get', { entity_type: 'processe', http_path: '/api/runtime/acp/processes' });
    await i18n.changeLanguage('en');
    // маршрут неизвестен (отказ до подбора обработчика) — метод и адрес запроса, а не код действия «http.get»
    expect(describeActivityEvent(unknownRoute, i18n.t)).toBe('Access denied: GET request /api/settings/user-activity');
    expect(describeActivityEvent(denied('http.delete', { http_path: '/api/runs/r-1', http_method: 'DELETE' }), i18n.t))
      .toBe('Access denied: DELETE request /api/runs/r-1');
    // адреса в событии нет — остаётся метод запроса
    expect(describeActivityEvent(denied('http.get', { http_path: undefined }), i18n.t)).toBe('Access denied: GET request');
    // тип сущности выведен из пути и читается как обрывок («processe» у /acp/processes) — называем запрос
    expect(describeActivityEvent(unreadableType, i18n.t)).toBe('Access denied: GET request /api/runtime/acp/processes');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(unknownRoute, i18n.t)).toBe('Отказано в доступе: запрос GET /api/settings/user-activity');
    expect(describeActivityEvent(unreadableType, i18n.t)).toBe('Отказано в доступе: запрос GET /api/runtime/acp/processes');
    expect(describeActivityEvent(denied('http.get', { http_path: undefined }), i18n.t)).toBe('Отказано в доступе: запрос GET');
  });

  it('does not leave an empty target when nothing names the denied resource', () => {
    const { t } = recorder();
    // перевода для типа сущности нет — ресурс называет запрос; нет и его — ресурс маршрута без глагола
    expect(describeActivityEvent(denied('projects.get'), t)).toBe('activity.action.accessDeniedRequest|{"method":"GET","path":"/api/projects/p-1"}');
    expect(describeActivityEvent(denied('projects.get', { http_method: undefined, http_path: undefined }), t))
      .toBe('activity.action.accessDenied|{"target":"projects"}');
  });

  it('tells a log view and a resource view apart', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Opened: run audit · 120 records');
    expect(describeActivityEvent(view('skills.1.versions.2.files.get', { view_kind: 'log', section: 'files' }), i18n.t))
      .toBe('Opened: skill files');
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: 8 }, { entity_type: 'project' }), i18n.t))
      .toBe('Viewed: project · 8 records');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Открыто: аудит запуска · 120 записей');
    expect(describeActivityEvent(view('skills.1.versions.2.files.get', { view_kind: 'log', section: 'files' }), i18n.t))
      .toBe('Открыто: файлы навыка');
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: 8 }, { entity_type: 'project' }), i18n.t))
      .toBe('Просмотрено: проект · 8 записей');
  });

  it('reads the viewed section under the name of the contract description as well', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(view('runs.diff.get', { view_kind: 'log', view_section: 'diff' }), i18n.t)).toBe('Opened: changes (diff)');
    // без объёма предложение остаётся полным
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource' }, { entity_type: 'project' }), i18n.t)).toBe('Viewed: project');
    // вид и раздел не указаны — это просмотр ресурса по типу сущности
    expect(describeActivityEvent(view('projects.get', {}, { entity_type: 'project' }), i18n.t)).toBe('Viewed: project');
  });

  it('does not read a view of run materials as opening the activity journal', async () => {
    const diff = view('runs.diff.get', { view_kind: 'log', section: 'diff' });
    await i18n.changeLanguage('en');
    // «Открыт журнал: diff» на странице «Журнал действий» читается как открытие самого журнала действий
    expect(describeActivityEvent(diff, i18n.t)).toBe('Opened: changes (diff)');
    expect(describeActivityEvent(view('runs.1.nodes.n.log', { view_kind: 'log', section: 'log', records_number: 312 }), i18n.t))
      .toBe('Opened: node log · 312 records');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(diff, i18n.t)).toBe('Открыто: изменения (diff)');
  });

  it('reads a resource list by its route when the entity type is only a path fragment', async () => {
    const pending = view('assistant.proposals.pending.get', { view_kind: 'resource', records_number: 0 }, { entity_type: 'pending' });
    await i18n.changeLanguage('en');
    // тип сущности «pending» выведен из /assistant/proposals/pending и ничего не называет
    expect(describeActivityEvent(pending, i18n.t)).toBe('Viewed: assistant proposals pending · 0 records');
    // известные типы — словами
    expect(describeActivityEvent(view('projects.launch_profiles', { view_kind: 'resource', records_number: 1 }, { entity_type: 'launch_profile' }), i18n.t))
      .toBe('Viewed: launch profile · 1 record');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(pending, i18n.t)).toBe('Просмотрено: assistant proposals pending · 0 записей');
    expect(describeActivityEvent(view('projects.webhooks.outbound.get', { view_kind: 'resource' }, { entity_type: 'outbound_webhook' }), i18n.t))
      .toBe('Просмотрено: исходящий вебхук');
    expect(describeActivityEvent(view('subagents.1.versions.2.get', {}, { entity_type: 'subagent' }), i18n.t)).toBe('Просмотрено: субагент');
  });

  it('agrees the record count with its number in each language', async () => {
    await i18n.changeLanguage('en');
    const opened = (count: number): string => describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: count }, { entity_type: 'project' }), i18n.t);
    expect(opened(1)).toBe('Viewed: project · 1 record');
    expect(opened(2)).toBe('Viewed: project · 2 records');
    await i18n.changeLanguage('ru');
    expect(opened(1)).toBe('Просмотрено: проект · 1 запись');
    expect(opened(2)).toBe('Просмотрено: проект · 2 записи');
    expect(opened(5)).toBe('Просмотрено: проект · 5 записей');
    expect(opened(21)).toBe('Просмотрено: проект · 21 запись');
  });
});

describe('activityModel.activityCategoryLock', () => {
  const item = (patch: Partial<ActivityCategorySettings>): ActivityCategorySettings => (
    { key: 'auth', enabled: true, retention_days: 365, ...patch }
  );

  it('locks the switch and the retention period of a mandatory category', () => {
    expect(activityCategoryLock(item({ mandatory: true }))).toEqual({ enabled: true, retention: true });
  });

  it('lets a mandatory category that is still off be switched on: the server rejects only switching it off', () => {
    expect(activityCategoryLock(item({ key: 'user_view', mandatory: true, enabled: false }))).toEqual({ enabled: false, retention: true });
  });

  it('leaves an ordinary category editable', () => {
    expect(activityCategoryLock(item({}))).toEqual({ enabled: false, retention: false });
    expect(activityCategoryLock(item({ mandatory: false }))).toEqual({ enabled: false, retention: false });
    expect(activityCategoryLock(undefined)).toEqual({ enabled: false, retention: false });
  });

  it('keeps locking both fields of a type whose recording is not implemented', () => {
    expect(activityCategoryLock(item({ capture_available: false, enabled: false }))).toEqual({ enabled: true, retention: true });
    expect(activityCategoryLock(item({ capture_available: true }))).toEqual({ enabled: false, retention: false });
  });
});

describe('activityModel.extractFieldChanges', () => {
  it('reads old/new from details.changes and conceals secret fields', () => {
    expect(extractFieldChanges({
      category: 'user_view',
      changes: {
        enabled: { old: false, new: true },
        git_token: { changed: true },
        unrelated: 'text',
      },
    })).toEqual([
      { field: 'enabled', old: 'false', next: 'true' },
      { field: 'git_token', concealed: true },
    ]);
  });

  it('reads old/new from flat details written by the settings interceptor', () => {
    expect(extractFieldChanges({ 'runtime.ai_timeout_seconds': { old: 900, new: 1800 } }))
      .toEqual([{ field: 'runtime.ai_timeout_seconds', old: '900', next: '1800' }]);
  });

  it('returns nothing when details carry no diff', () => {
    expect(extractFieldChanges(undefined)).toEqual([]);
    expect(extractFieldChanges({ attempted_username: 'x' })).toEqual([]);
  });
});

describe('activityModel.activityNotes', () => {
  it('names the number of terminated sign-ins as a row of the card', () => {
    // операция над учётной записью, прервавшая её входы; журнал не хранит её причину
    const block = event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', entity_type: 'user', entity_title: 'bob',
      details: { enabled: { old: true, new: false }, block_status: 'blocked', sessions_terminated: 3 },
    });
    expect(activityNotes(block, i18n.t)).toEqual([
      { key: 'terminated', label: 'activity.dTerminated', value: '3', detail: 'sessions_terminated' },
    ]);
  });

  it('adds no row for what the event does not say', () => {
    expect(activityNotes(null, i18n.t)).toEqual([]);
    // блокировка без прерванных входов
    expect(activityNotes(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.users.update', details: { enabled: { old: true, new: false } },
    }), i18n.t)).toEqual([]);
    // комментарий и код причины отказа — сведения события: строкой карточки они не становятся
    expect(activityNotes(event({ action: 'projects.update', details: { comment: 'x' } }), i18n.t)).toEqual([]);
    expect(activityNotes(event({ action: 'run.cancelled', details: { comment: 'x' } }), i18n.t)).toEqual([]);
    expect(activityNotes(event({
      event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', details: { reason: 'wrong_password' },
    }), i18n.t)).toEqual([]);
  });
});
