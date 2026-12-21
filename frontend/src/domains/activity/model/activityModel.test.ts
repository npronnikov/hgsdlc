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
  activityPagesFromSearch,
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
  mergeActivityEvents,
  effectiveFilters,
  parseActivitySearch,
  presetFilters,
  utcCalendarDate,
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

/** Системное событие запуска: относится к одному запуску, подлежащее — его сценарий. */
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
  it('covers the 28 event types and the 10 switchable categories', () => {
    expect(ACTIVITY_EVENT_TYPES).toHaveLength(28);
    expect(ACTIVITY_CATEGORY_KEYS).toHaveLength(10);
    expect(new Set(ACTIVITY_EVENT_TYPES.map(activityCategoryOf))).toEqual(new Set(ACTIVITY_CATEGORY_KEYS));
  });

  it('puts every type of the extended contract into its category', () => {
    expect(activityCategoryOf('ACCESS_DENIED')).toBe('auth');
    expect(activityCategoryOf('JOURNAL_ACCESSED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_PURGED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_ARCHIVED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_INTEGRITY_FAILED')).toBe('export');
    expect(activityCategoryOf('EXPORT')).toBe('export');
    for (const type of ['RUN_EVENT', 'GATE_EVENT', 'AGENT_EVENT', 'PUBLICATION_EVENT', 'INTEGRATION_CALL', 'AUDIT_DELIVERY_FAILED', 'COMPONENT_UNAVAILABLE'] as const) {
      expect(ACTIVITY_EVENT_TYPES).toContain(type);
      expect(activityCategoryOf(type)).toBe('system');
    }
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
    // компонент платформы не отвечал — того же ряда, что и сбой доставки журнала
    expect(activityTypeTone('COMPONENT_UNAVAILABLE')).toBe('warn');
    // в журнале найдена изменённая строка или разрыв цепочки — требует разбора
    expect(activityTypeTone('JOURNAL_INTEGRITY_FAILED')).toBe('err');
    // работа платформы без действия человека — как запуск по расписанию; просмотр остаётся нейтральным
    expect(activityTypeTone('SCHEDULER_MUTATION')).toBe('info');
    for (const type of ['RUN_EVENT', 'GATE_EVENT', 'AGENT_EVENT', 'PUBLICATION_EVENT', 'INTEGRATION_CALL', 'JOURNAL_ACCESSED', 'JOURNAL_ARCHIVED'] as const) {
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

  it('names the type of key and token events after what they are, not after the model code', async () => {
    // SECRET_VIEW собирает создание ключей и выдачу токенов — значение показывается один раз
    await i18n.changeLanguage('en');
    expect(activityTypeLabel('SECRET_VIEW', i18n.t)).toBe('Keys and tokens');
    await i18n.changeLanguage('ru');
    expect(activityTypeLabel('SECRET_VIEW', i18n.t)).toBe('Ключи и токены');
  });

  it('humanizes identifiers for entities the locale does not know', () => {
    expect(humanize('run_schedules.pause')).toBe('run schedules pause');
    expect(humanize('external_gate_adapter')).toBe('external gate adapter');
    expect(humanize(null)).toBe('');
  });
});

describe('activityModel.filters', () => {
  it('builds query only from the filters that are set', () => {
    const params = buildActivityQuery({ types: ['LOGIN', 'LOGOUT'], q: '  203.0.113  ', result: 'DENIED' }, 'cur-1', 50);
    expect(Object.fromEntries(params)).toEqual({
      types: 'LOGIN,LOGOUT', q: '203.0.113', result: 'DENIED', cursor: 'cur-1', limit: '50',
    });
    expect(buildActivityQuery({}).toString()).toBe('');
  });

  it('sends the filters that come from a link — user, entity and project — to the server', () => {
    const params = buildActivityQuery({ user: 'demo_peter', entity_type: 'run', entity_id: '0b095e35', project_id: '6b6fc84b' }, null, 50);
    expect(Object.fromEntries(params)).toEqual({
      user: 'demo_peter', project_id: '6b6fc84b', entity_type: 'run', entity_id: '0b095e35', limit: '50',
    });
    // пресет — только подсветка чипа, серверу он не нужен
    expect(buildActivityQuery({ types: ['LOGIN_FAILED'], preset: 'failedLogins' }, null, 50).toString()).toBe('types=LOGIN_FAILED&limit=50');
  });

  it('presets narrow the journal to one question', () => {
    const now = new Date('2026-11-22T12:40:00Z');
    expect(presetFilters('lastHour', now)).toEqual({ from: '2026-11-22T11:40:00.000Z', preset: 'lastHour' });
    expect(presetFilters('failedLogins', now)).toEqual({ types: ['LOGIN_FAILED'], preset: 'failedLogins' });
    expect(presetFilters('scheduled', now)).toEqual({ types: ['SCHEDULER_MUTATION'], preset: 'scheduled' });
    expect(presetFilters('adminActions', now).types).toEqual([
      'ADMIN_SETTINGS_CHANGED', 'ADMIN_ROLE_CHANGED', 'ADMIN_USER_CHANGED', 'ADMIN_AUDIT_TOGGLED',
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
      + '&user=demo_peter&project_id=6b6fc84b&entity_type=run&entity_id=0b095e35&preset=lastHour&pages=3',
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
    // число страниц: целое и не меньше одной; unreasonable values fall back to one page
    expect(activityPagesFromSearch(new URLSearchParams('pages=4'))).toBe(4);
    expect(activityPagesFromSearch(new URLSearchParams('pages=0'))).toBe(1);
    expect(activityPagesFromSearch(new URLSearchParams('pages=2.7'))).toBe(1);
    expect(activityPagesFromSearch(new URLSearchParams('pages=999999'))).toBe(200);
    expect(activityPagesFromSearch(new URLSearchParams())).toBe(1);
  });

  it('applies a quick filter named in the address alone as its button does, explicit values winning', () => {
    // ссылка «неудачные входы» без явных типов — та же выборка, что по кнопке фильтра
    expect(buildActivityQuery({ preset: 'failedLogins' }).toString()).toBe('types=LOGIN_FAILED');
    expect(buildActivityQuery({ preset: 'adminActions' }).get('types'))
      .toBe('ADMIN_SETTINGS_CHANGED,ADMIN_ROLE_CHANGED,ADMIN_USER_CHANGED,ADMIN_AUDIT_TOGGLED');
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

  it('builds the address of a selection by entity or project for the links of the event card', () => {
    expect(activityHistoryPath({ entity_type: 'run', entity_id: '9f1c2d3e' })).toBe('/user-activity?entity_type=run&entity_id=9f1c2d3e');
    expect(activityHistoryPath({ project_id: '6b6fc84b-550c-4aa8-9a5d-efd21574db15' }))
      .toBe('/user-activity?project_id=6b6fc84b-550c-4aa8-9a5d-efd21574db15');
    expect(parseActivitySearch(new URLSearchParams(activityHistoryPath({ project_id: 'p-1' }).split('?')[1]))).toEqual({ project_id: 'p-1' });
  });

  it('append page is deduplicated by cursor sequence', () => {
    const existing = [event({ seq: 3 }), event({ seq: 2 })];
    const merged = mergeActivityEvents(existing, [event({ seq: 2 }), event({ seq: 1 })], true);
    expect(merged.map((item) => item.seq)).toEqual([3, 2, 1]);
    expect(mergeActivityEvents(existing, [event({ seq: 9 })], false).map((item) => item.seq)).toEqual([9]);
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

  it('names the schedule for a scheduled launch and keeps on_behalf_of separate', () => {
    const { t } = recorder();
    expect(describeActivityEvent(event({
      event_type: 'SCHEDULER_MUTATION', category: 'scheduler_mutation', action: 'run.launched',
      is_scheduled: true, on_behalf_of: 'system', details: { flow: 'nightly-main' },
    }), t)).toBe('activity.action.scheduledLaunch|{"flow":"nightly-main"}');
  });

  it('explains administrative changes by the target account', () => {
    const { t } = recorder();
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'admin.user.role_changed', entity_title: 'svc-report',
    }), t)).toBe('activity.action.roleChanged|{"name":"svc-report"}');
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.user.password_changed', entity_title: 'bob',
    }), t)).toBe('activity.action.userPasswordChanged|{"name":"bob"}');
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_SETTINGS_CHANGED', category: 'admin', action: 'settings.scm_providers.create',
    }), t)).toBe('activity.action.settingsChanged|{"section":"scm providers"}');
  });

  it('reads team membership as adding or removing an employee, naming his login and the team', async () => {
    const membership = (action: string, details: Record<string, unknown>, patch: Partial<UserActivityEvent> = {}): UserActivityEvent => event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action,
      entity_type: 'team', entity_id: '15c64ce4', entity_title: 'demo-aurora-checkout', details, ...patch,
    });
    const added = { object_login: 'demo_peter', team_id: { old: null, new: '15c64ce4' }, team: { old: null, new: 'demo-aurora-checkout' }, team_role: { old: null, new: 'TEAM_MEMBER' } };
    const removed = { object_login: 'demo_peter', team_id: { old: '15c64ce4', new: null }, team: { old: 'demo-aurora-checkout', new: null }, team_role: { old: 'QA', new: null } };
    const moved = { object_login: 'v1_acc_t', team_id: { old: 'b', new: 'a' }, team: { old: 'v1_team_b', new: 'v1_team_a' }, team_role: { old: 'QA', new: 'QA' } };
    const role = { object_login: 'v1_acc_t', team_id: { old: 'b', new: 'b' }, team: { old: 'v1_team_b', new: 'v1_team_b' }, team_role: { old: 'DEV', new: 'QA' } };

    await i18n.changeLanguage('en');
    expect(describeActivityEvent(membership('teams.member_added', added), i18n.t))
      .toBe('Account «demo_peter» added to team «demo-aurora-checkout»');
    expect(describeActivityEvent(membership('teams.member_removed', removed), i18n.t))
      .toBe('Account «demo_peter» removed from team «demo-aurora-checkout»');
    expect(describeActivityEvent(membership('teams.member_moved', moved), i18n.t))
      .toBe('Account «v1_acc_t» moved from team «v1_team_b» to team «v1_team_a»');
    expect(describeActivityEvent(membership('teams.member_role_changed', role), i18n.t))
      .toBe('Role changed in team «v1_team_b»: account «v1_acc_t», DEV → QA');

    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(membership('teams.member_added', added), i18n.t))
      .toBe('Учётная запись «demo_peter» добавлена в команду «demo-aurora-checkout»');
    expect(describeActivityEvent(membership('teams.member_removed', removed), i18n.t))
      .toBe('Учётная запись «demo_peter» удалена из команды «demo-aurora-checkout»');
    expect(describeActivityEvent(membership('teams.member_moved', moved), i18n.t))
      .toBe('Учётная запись «v1_acc_t» переведена из команды «v1_team_b» в команду «v1_team_a»');
    expect(describeActivityEvent(membership('teams.member_role_changed', role), i18n.t))
      .toBe('Изменена роль в команде «v1_team_b»: учётная запись «v1_acc_t», DEV → QA');
  });

  it('keeps the login in a membership sentence even when the team is not named, and never calls a team an account', async () => {
    await i18n.changeLanguage('ru');
    // команда не найдена (удалена) — название пустое, логин сотрудника всё равно в строке
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'teams.member_added',
      entity_type: 'team', entity_id: '15c64ce4', details: { object_login: 'demo_peter', team_id: { old: null, new: '15c64ce4' } },
    }), i18n.t)).toBe('Учётная запись «demo_peter» добавлена в команду');
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'teams.member_removed',
      entity_type: 'team', entity_id: '15c64ce4', entity_title: 'demo-aurora-checkout',
      details: { object_login: 'demo_peter', team_id: { old: '15c64ce4', new: null } },
    }), i18n.t)).toBe('Учётная запись «demo_peter» удалена из команды «demo-aurora-checkout»');
    // логина сотрудника в событии нет — остаётся подпись по названию сущности
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'teams.member_role_changed',
      entity_type: 'team', entity_title: 'v1_team_b', details: { team_role: { old: 'DEV', new: 'QA' } },
    }), i18n.t)).toBe('Изменена роль учётной записи «v1_team_b»');
    // смена глобальной роли учётной записи — по-прежнему про учётную запись
    expect(describeActivityEvent(event({
      event_type: 'ADMIN_ROLE_CHANGED', category: 'admin', action: 'admin.user.role_changed', entity_title: 'demo_peter',
    }), i18n.t)).toBe('Изменена роль учётной записи «demo_peter»');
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

  it('names a blocked and an unblocked account instead of a generic change', async () => {
    await i18n.changeLanguage('en');
    const account = (action: string): string => describeActivityEvent(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action, entity_type: 'user', entity_title: 'bob',
    }), i18n.t);
    expect(account('admin.user.blocked')).toBe('Account «bob» blocked');
    expect(account('admin.user.unblocked')).toBe('Account «bob» unblocked');
    await i18n.changeLanguage('ru');
    expect(account('admin.user.blocked')).toBe('Заблокирована учётная запись «bob»');
    expect(account('admin.user.unblocked')).toBe('Разблокирована учётная запись «bob»');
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
    expect(describeActivityEvent(event({ event_type: 'API_KEY_USED', category: 'api_key_used', action: 'api_key.used', entity_title: 'ci-bot' }), i18n.t))
      .toBe('Запрос по API-ключу «ci-bot»');
    // неудача названа в подписи, а не только в чипах типа и результата
    expect(describeActivityEvent(event({ event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', details: { attempted_username: 'mallory' } }), i18n.t))
      .toBe('Неудачный вход: учётная запись «mallory»');
    // фраза одна для сущностей любого рода — расписание и учётная запись
    expect(describeActivityEvent(event({ action: 'x.things.enable', entity_type: 'run_schedule' }), i18n.t)).toBe('Включение: расписание');
    expect(describeActivityEvent(event({ action: 'x.things.disable', entity_type: 'user' }), i18n.t)).toBe('Выключение: учётная запись');
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(event({ event_type: 'API_KEY_USED', category: 'api_key_used', action: 'api_key.used', entity_title: 'ci-bot' }), i18n.t))
      .toBe('Request with API key «ci-bot»');
  });

  it('names the page the same way in the menu and in the document title', async () => {
    await i18n.changeLanguage('ru');
    expect(i18n.t('route.userActivity')).toBe('Журнал действий');
    expect(i18n.t('route.userActivity')).toBe(i18n.t('nav.userActivity'));
  });

  it('names the sessions an administrator terminated after the account, their number and the cause — not as a sign-out', async () => {
    // UserManagementService.recordSessionsTerminated: тип SESSION_EXPIRED, актёр — администратор,
    // затронутая учётная запись — сущность и details.account; старые строки писались типом LOGOUT
    const terminated = (details: Record<string, unknown>, eventType: ActivityEventType = 'SESSION_EXPIRED'): string => describeActivityEvent(event({
      event_type: eventType, category: 'auth', action: 'auth.session.terminated', user_id: 'admin', username_snapshot: 'Admin',
      entity_type: 'user', entity_id: '7c1e2f0a', entity_title: 'bob', details,
    }), i18n.t);
    const blocked = { account: 'bob', cause: 'user_blocked', sessions_terminated: 3 };
    await i18n.changeLanguage('en');
    expect(terminated(blocked)).toBe('3 sessions of account «bob» terminated: account blocked');
    expect(terminated({ account: 'bob', cause: 'password_changed', sessions_terminated: 1 }))
      .toBe('1 session of account «bob» terminated: password changed by an administrator');
    expect(terminated({ account: 'bob', cause: 'user_deleted', sessions_terminated: 12 })).not.toMatch(/password/);
    // строка, записанная прежним типом, читается так же; учётная запись названа и без details.account
    expect(terminated({ cause: 'user_blocked', sessions_terminated: 3 }, 'LOGOUT')).toBe('3 sessions of account «bob» terminated: account blocked');
    // числа сессий в событии нет — подпись не выдумывает его
    expect(terminated({ account: 'bob', cause: 'user_blocked' })).toBe('Sessions of account «bob» terminated: account blocked');
    await i18n.changeLanguage('ru');
    expect(terminated(blocked)).toBe('Завершены 3 сессии учётной записи «bob»: учётная запись заблокирована');
    expect(terminated({ account: 'bob', cause: 'user_deleted', sessions_terminated: 1 })).toBe('Завершена 1 сессия учётной записи «bob»: учётная запись удалена');
    expect(terminated({ account: 'bob', cause: 'password_changed', sessions_terminated: 5 })).toBe('Завершено 5 сессий учётной записи «bob»: пароль сменён администратором');
    expect(terminated(blocked, 'LOGOUT')).toBe('Завершены 3 сессии учётной записи «bob»: учётная запись заблокирована');
    // истёкшая по времени сессия и собственный выход — другие события
    expect(describeActivityEvent(event({ event_type: 'SESSION_EXPIRED', category: 'auth', action: 'auth.session.expired' }), i18n.t))
      .toBe('Сессия истекла');
    expect(describeActivityEvent(event({ event_type: 'LOGOUT', category: 'auth', action: 'auth.logout' }), i18n.t))
      .toBe('Выход выполнен');
  });

  it('names an account the identity provider created at the first sign-in, not an account changed by an administrator', async () => {
    // OidcLoginJournal.accountProvisioned
    const provisioned = (): string => describeActivityEvent(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.user.jit_created', user_id: 'bob',
      entity_type: 'user', entity_id: '7c1e2f0a', entity_title: 'bob', details: { global_role: 'DEVELOPER', issuer: 'https://idp.example.com' },
    }), i18n.t);
    await i18n.changeLanguage('en');
    expect(provisioned()).toBe('Account «bob» created at the first sign-in through OIDC');
    await i18n.changeLanguage('ru');
    expect(provisioned()).toBe('Учётная запись «bob» создана при первом входе через OIDC');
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

const SYSTEM_SENTENCES: SentenceCase[] = [
  ['RUN_EVENT', 'run.created', {}, 'Run created: flow «nightly-main»', 'Запуск создан: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.started', {}, 'Run started: flow «nightly-main»', 'Запуск начат: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.queued', { reason: 'concurrency_limit' }, 'Run queued: flow «nightly-main»', 'Запуск поставлен в очередь: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.resumed', {}, 'Run resumed: flow «nightly-main»', 'Запуск возобновлён: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.completed', {}, 'Run completed: flow «nightly-main»', 'Запуск завершён: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.failed', { error_code: 'E_RUN' }, 'Run failed: flow «nightly-main»', 'Запуск завершился ошибкой: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.crashed', {}, 'Run crashed: flow «nightly-main»', 'Запуск аварийно прерван: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.cancelled', {}, 'Run cancelled: flow «nightly-main»', 'Запуск отменён: сценарий «nightly-main»'],
  ['RUN_EVENT', 'run.stage_changed', { transition: 'on_approve', target_node_id: 'build' },
    'Run moved to another stage: flow «nightly-main», transition on approve → build', 'Запуск перешёл на другую стадию: сценарий «nightly-main», переход on approve → build'],
  ['RUN_EVENT', 'run.node_started', { node_id: 'build', node_kind: 'command', attempt_no: 1 },
    'Run node started: flow «nightly-main», node build', 'Начал выполняться узел запуска: сценарий «nightly-main», узел build'],
  ['RUN_EVENT', 'run.node_failed', { node_id: 'build', error_code: 'E_NODE' },
    'Run node failed: flow «nightly-main», node build', 'Узел запуска завершился ошибкой: сценарий «nightly-main», узел build'],
  ['RUN_EVENT', 'run.node_cancelled', { node_id: 'build' },
    'Run node cancelled: flow «nightly-main», node build', 'Узел запуска отменён: сценарий «nightly-main», узел build'],
  ['GATE_EVENT', 'gate.opened', { gate_kind: 'human', assignee_role: 'DEVELOPER' }, 'Gate opened: flow «nightly-main»', 'Открыт гейт: сценарий «nightly-main»'],
  ['AGENT_EVENT', 'agent.invocation_started', { node_id: 'implement', node_model: 'model-x' },
    'Agent invocation started: flow «nightly-main», node implement, model model-x', 'Начат вызов агента: сценарий «nightly-main», узел implement, модель model-x'],
  ['AGENT_EVENT', 'agent.invocation_finished', { node_id: 'implement' },
    'Agent invocation finished: flow «nightly-main», node implement', 'Вызов агента завершён: сценарий «nightly-main», узел implement'],
  ['AGENT_EVENT', 'agent.session_selected', { node_id: 'implement', requested_model: 'model-x', effective_model: 'model-y' },
    'Agent session selected: flow «nightly-main», node implement, model model-y', 'Выбрана сессия агента: сценарий «nightly-main», узел implement, модель model-y'],
  ['AGENT_EVENT', 'agent.token_usage', { node_id: 'implement' },
    'Agent token usage recorded: flow «nightly-main», node implement', 'Учтён расход токенов агента: сценарий «nightly-main», узел implement'],
  ['PUBLICATION_EVENT', 'publication.started', {}, 'Publication started: flow «nightly-main»', 'Начата публикация: сценарий «nightly-main»'],
  ['PUBLICATION_EVENT', 'publication.commit_succeeded', { publish_commit_sha: 'a1b2c3d' },
    'Publication commit created: flow «nightly-main», commit a1b2c3d', 'Создан коммит публикации: сценарий «nightly-main», коммит a1b2c3d'],
  ['PUBLICATION_EVENT', 'publication.pr_succeeded', { pr_number: 7, pr_url: '/pulls/7' },
    'Publication pull request created: flow «nightly-main», PR #7', 'Создан PR публикации: сценарий «nightly-main», PR #7'],
  ['PUBLICATION_EVENT', 'publication.push_succeeded', { work_branch: 'feature/nightly' },
    'Publication branch pushed: flow «nightly-main», branch «feature/nightly»', 'Ветка публикации отправлена в репозиторий: сценарий «nightly-main», ветка «feature/nightly»'],
  ['PUBLICATION_EVENT', 'publication.pr_group_merged', { repositories: 2 },
    'All publication pull requests merged: flow «nightly-main»', 'Все PR публикации слиты: сценарий «nightly-main»'],
  ['PUBLICATION_EVENT', 'publication.pr_group_rejected', { rejected_repositories: ['ui'] },
    'Some publication pull requests closed without merging: flow «nightly-main»', 'Часть PR публикации закрыта без слияния: сценарий «nightly-main»'],
  ['PUBLICATION_EVENT', 'publication.failed', { step: 'push' },
    'Publication failed: flow «nightly-main», step push', 'Публикация завершилась ошибкой: сценарий «nightly-main», этап push'],
];

const INTEGRATION_TARGET = { entity_type: 'integration_target', entity_id: 'release-hook', entity_title: undefined };

const INTEGRATION_SENTENCES: SentenceCase[] = [
  ['INTEGRATION_CALL', 'integration.webhook', { destination_system: 'release-hook' },
    'Integration call: webhook «release-hook»', 'Вызов интеграции: вебхук «release-hook»'],
  ['INTEGRATION_CALL', 'integration.external_gate', { destination_system: 'task-adapter' },
    'Integration call: external gate «task-adapter»', 'Вызов интеграции: внешний гейт «task-adapter»'],
  ['INTEGRATION_CALL', 'integration.scm', { destination_system: 'repo-host' },
    'Integration call: SCM provider «repo-host»', 'Вызов интеграции: провайдер SCM «repo-host»'],
  // система — динамический суффикс: неизвестная остаётся читаемым идентификатором, а не теряется
  ['INTEGRATION_CALL', 'integration.chat', { destination_system: 'notify-bot' },
    'Integration call: chat «notify-bot»', 'Вызов интеграции: chat «notify-bot»'],
];

const JOURNAL_SENTENCES: SentenceCase[] = [
  ['JOURNAL_ACCESSED', 'user_activity.list', { records_number: 25 }, 'Activity journal opened · 25 records', 'Открыт журнал действий · 25 записей'],
  ['JOURNAL_ACCESSED', 'user_activity.list', {}, 'Activity journal opened', 'Открыт журнал действий'],
  // UserActivityController.integrity: сверка цепочки записывается как обращение к журналу
  ['JOURNAL_ACCESSED', 'user_activity.integrity', { intact: true, problem_count: 0 },
    'Activity journal integrity check run', 'Выполнена проверка целостности журнала действий'],
  ['JOURNAL_PURGED', 'journal.purged', { reason: 'retention', rows: 500, category: 'auth' },
    'Activity journal purged: retention period expired · 500 records', 'Очистка журнала действий: истёк срок хранения · 500 записей'],
  ['JOURNAL_PURGED', 'journal.purged', { reason: 'overflow', rows: 120 },
    'Activity journal purged: storage limit reached · 120 records', 'Очистка журнала действий: переполнение хранилища · 120 записей'],
  ['JOURNAL_PURGED', 'journal.purged', {}, 'Activity journal purged', 'Очистка журнала действий'],
  ['JOURNAL_ARCHIVED', 'journal.archived', { rows: 300, category: 'export' },
    'Activity journal archived · 300 records', 'Архивация журнала действий · 300 записей'],
  ['JOURNAL_INTEGRITY_FAILED', 'journal.integrity_failed', { problems: 3, seqs: [12, 48] },
    'Activity journal integrity check failed: 3 problems', 'Проверка целостности журнала не прошла: нарушений — 3'],
  ['JOURNAL_INTEGRITY_FAILED', 'journal.integrity_failed', {},
    'Activity journal integrity check failed', 'Проверка целостности журнала не прошла'],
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

  it('names the run, gate, agent and publication actions after their run', async () => {
    await expectInBothLocales(SYSTEM_SENTENCES, (type, action, details) => runEvent(type, action, details));
  });

  it('names an outgoing integration call after the system it went to, whatever the suffix is', async () => {
    await expectInBothLocales(INTEGRATION_SENTENCES, (type, action, details) => runEvent(type, action, details, INTEGRATION_TARGET));
  });

  it('names the access to the journal, its purge and archive, and the delivery report', async () => {
    await expectInBothLocales(JOURNAL_SENTENCES, (type, action, details) => runEvent(type, action, details, { entity_type: 'user_activity' }));
  });

  it('names the actions that used to leak technical fragments after their meaning', async () => {
    const cases: SentenceCase[] = [
      ['RUN_EVENT', 'run.node_succeeded', { node_id: 'terminal-done', node_kind: 'terminal' },
        'Run node succeeded: flow «nightly-main», node terminal-done', 'Узел запуска выполнен: сценарий «nightly-main», узел terminal-done'],
      ['RUN_EVENT', 'run.waiting_publish', { publish_mode: 'local', work_branch: 'run/9a9c' },
        'Run waiting for publication: flow «nightly-main»', 'Запуск ожидает публикации: сценарий «nightly-main»'],
      ['GATE_EVENT', 'gate.approved', { comment: 'ok' }, 'Gate approved: flow «nightly-main»', 'Гейт согласован: сценарий «nightly-main»'],
      ['GATE_EVENT', 'gate.rework_requested', { mode: 'keep' }, 'Gate rework requested: flow «nightly-main»', 'По гейту запрошена доработка: сценарий «nightly-main»'],
      ['GATE_EVENT', 'gate.approve_commit_created', { commit_sha: 'a1b2c3d' },
        'Approval commit created: flow «nightly-main», commit a1b2c3d', 'Создан коммит согласования: сценарий «nightly-main», коммит a1b2c3d'],
      ['GATE_EVENT', 'gate.auto_skipped', { node_id: 'review' },
        'Gate skipped automatically: flow «nightly-main», node review', 'Гейт пропущен автоматически: сценарий «nightly-main», узел review'],
      ['GATE_EVENT', 'gate.external_delivery_unknown', {},
        'External gate answer delivery unconfirmed: flow «nightly-main»', 'Не подтверждена доставка ответа внешнего гейта: сценарий «nightly-main»'],
      ['AGENT_EVENT', 'agent.token_usage_unavailable', { node_id: 'ai-stub-do-work' },
        'Agent token usage unavailable: flow «nightly-main», node ai-stub-do-work', 'Расход токенов агента недоступен: сценарий «nightly-main», узел ai-stub-do-work'],
      ['AGENT_EVENT', 'agent.action_unmatched', { node_id: 'implement' },
        'Agent action not recognised: flow «nightly-main», node implement', 'Действие агента не найдено: сценарий «nightly-main», узел implement'],
      ['PUBLICATION_EVENT', 'publication.awaiting_pr_merge', {},
        'Publication waiting for pull request merge: flow «nightly-main»', 'Публикация ожидает слияния PR: сценарий «nightly-main»'],
    ];
    await expectInBothLocales(cases, (type, action, details) => runEvent(type, action, details));
  });

  it('gives every action the run audit bridge forwards a sentence of its own', async () => {
    // действия журнала, которые мост переносит из аудита запуска; без подписи действие показалось бы техническим кодом вперемешку с текстом
    const bridge: Record<'RUN_EVENT' | 'GATE_EVENT' | 'AGENT_EVENT' | 'PUBLICATION_EVENT', string[]> = {
      RUN_EVENT: [
        'run.created', 'run.started', 'run.queued', 'run.resumed', 'run.completed', 'run.failed', 'run.crashed', 'run.cancelled',
        'run.stage_changed', 'run.waiting_publish', 'run.retry_requested', 'run.crash_recovery_requested',
        'run.node_started', 'run.node_succeeded', 'run.node_failed', 'run.node_cancelled', 'run.node_retry_scheduled',
        'run.node_retry_exhausted', 'node.validation_failed', 'checkpoint.creation_failed', 'workspace.rollback_applied',
        'failure_snapshot.push_result', 'debug.continuation_committed', 'run.human_takeover_started',
        'run.human_takeover_continue_requested', 'run.human_takeover_completed', 'run.human_takeover_validation_failed',
        'run.human_takeover_fetch_failed',
      ],
      GATE_EVENT: [
        'gate.opened', 'gate.approved', 'gate.rework_requested', 'gate.input_submitted', 'gate.auto_skipped', 'gate.approve_commit_created',
        'gate.external_opened', 'gate.external_resolved', 'gate.external_timed_out', 'gate.external_technical_failure',
        'gate.external_delivery_unknown',
      ],
      AGENT_EVENT: [
        'agent.invocation_started', 'agent.invocation_finished', 'agent.session_selected', 'agent.token_usage',
        'agent.token_usage_unavailable', 'agent.token_usage_capture_failed', 'agent.retry_continuation_requested',
        'agent.retry_continuation_succeeded', 'agent.retry_continuation_failed', 'agent.action_unmatched', 'agent.static_route_ignored',
      ],
      PUBLICATION_EVENT: [
        'publication.started', 'publication.commit_succeeded', 'publication.pr_succeeded', 'publication.push_succeeded',
        'publication.pr_group_merged', 'publication.pr_group_rejected', 'publication.failed', 'publication.commit_skipped',
        'publication.awaiting_pr_merge', 'publication.retry_requested', 'publication.stale_pr_recreated',
        'publication.target_sync_finished', 'publication.target_push_finished',
      ],
    };
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const [type, actions] of Object.entries(bridge) as [keyof typeof bridge, string[]][]) {
        // неизвестное действие подписывается названием типа — у известного подпись своя
        const fallback = describeActivityEvent(runEvent(type, '__unknown__'), i18n.t);
        for (const action of actions) {
          const sentence = describeActivityEvent(runEvent(type, action), i18n.t);
          expect(sentence, `${type} ${action} (${language})`).not.toBe(fallback);
        }
      }
    }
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

  it('tells a schedule firing that created no run from a launch', async () => {
    const firing = (action: string): UserActivityEvent => runEvent('SCHEDULER_MUTATION', action, { flow: 'nightly-main', schedule_id: 's-1', target_branch: 'main' }, { entity_type: 'run_schedule' });
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(firing('run.launched'), i18n.t)).toBe('Scheduled launch: flow «nightly-main»');
    expect(describeActivityEvent(firing('run.launch_blocked'), i18n.t)).toBe('Scheduled launch blocked: flow «nightly-main»');
    expect(describeActivityEvent(firing('run.launch_failed'), i18n.t)).toBe('Scheduled launch failed: flow «nightly-main»');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(firing('run.launched'), i18n.t)).toBe('Запуск по расписанию: сценарий «nightly-main»');
    expect(describeActivityEvent(firing('run.launch_blocked'), i18n.t)).toBe('Запуск по расписанию заблокирован: сценарий «nightly-main»');
    expect(describeActivityEvent(firing('run.launch_failed'), i18n.t)).toBe('Запуск по расписанию не выполнен: сценарий «nightly-main»');
  });

  it('names an action it does not know by its type instead of mixing a technical fragment into the sentence', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.paused'), i18n.t)).toBe('Run event: flow «nightly-main»');
    expect(describeActivityEvent(runEvent('GATE_EVENT', 'gate.paused'), i18n.t)).toBe('Gate event: flow «nightly-main»');
    expect(describeActivityEvent(runEvent('AUDIT_DELIVERY_FAILED', 'audit.something_new', {}, { entity_type: 'user_activity' }), i18n.t))
      .toBe('Journal delivery');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.paused'), i18n.t)).toBe('Событие запуска: сценарий «nightly-main»');
    expect(describeActivityEvent(runEvent('AGENT_EVENT', 'agent.something_new'), i18n.t)).toBe('Событие агента: сценарий «nightly-main»');
  });

  it('does not invent a subject when the run has no name: the run id stands in, then nothing', async () => {
    await i18n.changeLanguage('en');
    const unnamed = runEvent('RUN_EVENT', 'run.started', {}, { entity_title: undefined });
    expect(describeActivityEvent(unnamed, i18n.t)).toBe('Run started: run 9f1c2d3e-0000-4000-8000-000000000001');
    expect(describeActivityEvent({ ...unnamed, entity_id: undefined }, i18n.t)).toBe('Run started');
    // того же события без details: узел и переход не упоминаются
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.node_failed', { error_code: 'E' }), i18n.t)).toBe('Run node failed: flow «nightly-main»');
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
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.started'), t))
      .toBe('activity.action.runStarted: activity.subject.flow|{"flow":"nightly-main"}');
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.started', {}, { entity_title: undefined }), t))
      .toBe('activity.action.runStarted: activity.subject.run|{"value":"9f1c2d3e-0000-4000-8000-000000000001"}');
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.started'), t)).not.toContain('undefined');
    expect(keys).toContain('activity.action.runStarted');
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

  it('tells an administration section, a log and a resource view apart', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(view('settings.mcp_servers.get', { view_kind: 'admin_section', section: 'mcp_servers' }), i18n.t))
      .toBe('Administration section opened: mcp servers');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Opened: run audit · 120 records');
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: 8 }, { entity_type: 'project' }), i18n.t))
      .toBe('Viewed: project · 8 records');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(view('settings.mcp_servers.get', { view_kind: 'admin_section', section: 'mcp_servers' }), i18n.t))
      .toBe('Открыт раздел администрирования: mcp servers');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Открыто: аудит запуска · 120 записей');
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

  it('does not read a view of run materials as opening the activity journal, and names the known sections', async () => {
    const diff = view('runs.diff.get', { view_kind: 'log', section: 'diff' });
    const users = view('admin.users.get', { view_kind: 'admin_section', section: 'users', records_number: 9 });
    const scm = view('settings.scm_providers.get', { view_kind: 'admin_section', section: 'scm-providers' });
    await i18n.changeLanguage('en');
    // «Открыт журнал: diff» на странице «Журнал действий» читается как открытие самого журнала действий
    expect(describeActivityEvent(diff, i18n.t)).toBe('Opened: changes (diff)');
    expect(describeActivityEvent(view('runs.1.nodes.n.log', { view_kind: 'log', section: 'log', records_number: 312 }), i18n.t))
      .toBe('Opened: node log · 312 records');
    expect(describeActivityEvent(users, i18n.t)).toBe('Administration section opened: user accounts · 9 records');
    expect(describeActivityEvent(scm, i18n.t)).toBe('Administration section opened: SCM providers');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(diff, i18n.t)).toBe('Открыто: изменения (diff)');
    expect(describeActivityEvent(users, i18n.t)).toBe('Открыт раздел администрирования: учётные записи · 9 записей');
    expect(describeActivityEvent(scm, i18n.t)).toBe('Открыт раздел администрирования: провайдеры SCM');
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
    expect(describeActivityEvent(view('settings.mcp_servers.get', {}, { entity_type: 'mcp_server' }), i18n.t)).toBe('Просмотрено: сервер MCP');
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
/** Событие доступности компонента: сущность — сам компонент, поэтому вид и имя задаются в событии. */
function componentEvent(action: string, details: Record<string, unknown>, kind: string, name: string): UserActivityEvent {
  return event({
    event_type: 'COMPONENT_UNAVAILABLE',
    category: 'system',
    user_id: 'system',
    username_snapshot: 'system',
    action,
    entity_type: kind,
    entity_id: name,
    entity_title: name,
    details,
  });
}

  it('names the component whose availability changed, and the length of the outage on recovery', async () => {
    const cases: [string, Record<string, unknown>, string, string, string, string][] = [
      ['component.unavailable', { component_kind: 'coding_agent', component: 'claude-code', error_code: 'ACP_TIMEOUT' },
        'coding_agent', 'claude-code',
        'Component unavailable: coding agent «claude-code»', 'Компонент недоступен: агент «claude-code»'],
      ['component.unavailable', { component_kind: 'webhook_target' }, 'webhook_target', 'release-hook',
        'Component unavailable: webhook target «release-hook»', 'Компонент недоступен: цель вебхука «release-hook»'],
      ['component.recovered',
        { component_kind: 'journal_store', component: 'jdbc', unavailable_seconds: 120, failed_calls: 3 },
        'journal_store', 'jdbc',
        'Component available again: activity journal store «jdbc», 120 seconds unavailable, 3 failed calls',
        'Компонент снова доступен: хранилище журнала «jdbc», 120 секунд недоступности, 3 неудачных вызова'],
      // длительность и число отказов известны не всегда: подлежащее остаётся
      ['component.recovered', { component_kind: 'scm_provider' }, 'scm_provider', 'gitlab',
        'Component available again: SCM provider «gitlab»', 'Компонент снова доступен: провайдер SCM «gitlab»'],
    ];
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const [action, details, kind, name, english, russian] of cases) {
        expect(describeActivityEvent(componentEvent(action, details, kind, name), i18n.t), `${action} (${language})`)
          .toBe(language === 'en' ? english : russian);
      }
    }
  });

  it('keeps a readable name for a component kind it does not know', async () => {
    await i18n.changeLanguage('en');
    const unknown = componentEvent('component.unavailable', {}, 'message_queue', 'rabbit');
    delete unknown.details;

    expect(describeActivityEvent(unknown, i18n.t)).toBe('Component unavailable: message queue «rabbit»');
    // без названия компонента — только вид
    expect(describeActivityEvent({ ...unknown, entity_id: undefined, entity_title: undefined }, i18n.t))
      .toBe('Component unavailable: message queue');
  });
});

describe('activityModel.activityNotes', () => {
  it('names the block reason, the number of terminated sign-ins, the cancel comment and the cause as rows of the card', async () => {
    // UserManagementService.updateUser: блокировка учётной записи
    const block = event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.user.blocked', entity_type: 'user', entity_title: 'bob',
      details: { enabled: { old: true, new: false }, block_status: 'blocked', sessions_terminated: 3, reason: 'Left the company' },
    });
    expect(activityNotes(block, i18n.t)).toEqual([
      { key: 'blockReason', label: 'activity.dBlockReason', value: 'Left the company', detail: 'reason' },
      { key: 'terminated', label: 'activity.dTerminated', value: '3', detail: 'sessions_terminated' },
    ]);
    // OwnedRunStopService → RunAuditJournalBridge: run.cancelled
    expect(activityNotes(runEvent('RUN_EVENT', 'run.cancelled', { from_status: 'running', comment: 'Wrong branch' }), i18n.t)).toEqual([
      { key: 'cancelComment', label: 'activity.dCancelComment', value: 'Wrong branch', detail: 'comment' },
    ]);
    await i18n.changeLanguage('ru');
    // UserManagementService.recordSessionsTerminated: тип SESSION_EXPIRED, затронутая учётная запись — в details.account
    const terminated = event({
      event_type: 'SESSION_EXPIRED', category: 'auth', action: 'auth.session.terminated', entity_type: 'user', entity_title: 'bob',
      details: { account: 'bob', cause: 'password_changed', sessions_terminated: 2 },
    });
    expect(activityNotes(terminated, i18n.t)).toEqual([
      { key: 'cause', label: 'activity.dReason', value: 'пароль сменён администратором', detail: 'cause' },
      { key: 'terminated', label: 'activity.dTerminated', value: '2', detail: 'sessions_terminated' },
    ]);
  });

  it('adds no row for what the event does not say', () => {
    expect(activityNotes(null, i18n.t)).toEqual([]);
    // блокировка без причины и без прерванных входов
    expect(activityNotes(event({
      event_type: 'ADMIN_USER_CHANGED', category: 'admin', action: 'admin.user.blocked', details: { enabled: { old: true, new: false } },
    }), i18n.t)).toEqual([]);
    // комментарий — только у отмены запуска
    expect(activityNotes(event({ action: 'projects.update', details: { comment: 'x' } }), i18n.t)).toEqual([]);
    // причина неуспеха — уже строка «Причина» карточки: здесь она не повторяется
    expect(activityNotes(event({
      event_type: 'LOGIN_FAILED', category: 'auth', action: 'auth.login', result: 'DENIED', details: { reason: 'bad password' },
    }), i18n.t)).toEqual([]);
    // причина, которой интерфейс не знает, остаётся читаемым идентификатором
    expect(activityNotes(event({
      event_type: 'SESSION_EXPIRED', category: 'auth', action: 'auth.session.terminated', details: { cause: 'token_revoked', sessions_terminated: 1 },
    }), i18n.t)).toEqual([
      { key: 'cause', label: 'activity.dReason', value: 'token revoked', detail: 'cause' },
      { key: 'terminated', label: 'activity.dTerminated', value: '1', detail: 'sessions_terminated' },
    ]);
  });
});
