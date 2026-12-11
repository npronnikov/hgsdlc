import { afterEach, describe, expect, it } from 'vitest';
import { i18n } from '@shared/i18n/index';
import {
  ACTIVITY_CATEGORY_KEYS,
  ACTIVITY_EVENT_TYPES,
  activityAuthMethodLabel,
  activityCategoryLabel,
  activityCategoryLock,
  activityCategoryOf,
  activityTypeLabel,
  activityTypeTone,
  buildActivityQuery,
  dayRangeFilters,
  describeActivityEvent,
  extractFieldChanges,
  hasActiveFilters,
  humanize,
  isTypeDisabled,
  isTypeUnavailable,
  type ActivityCategorySettings,
  type ActivityEventType,
  mergeActivityEvents,
  presetFilters,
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
  it('covers the 26 event types and the 10 switchable categories', () => {
    expect(ACTIVITY_EVENT_TYPES).toHaveLength(26);
    expect(ACTIVITY_CATEGORY_KEYS).toHaveLength(10);
    expect(new Set(ACTIVITY_EVENT_TYPES.map(activityCategoryOf))).toEqual(new Set(ACTIVITY_CATEGORY_KEYS));
  });

  it('puts every type of the extended contract into its category', () => {
    expect(activityCategoryOf('ACCESS_DENIED')).toBe('auth');
    expect(activityCategoryOf('JOURNAL_ACCESSED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_PURGED')).toBe('export');
    expect(activityCategoryOf('JOURNAL_ARCHIVED')).toBe('export');
    expect(activityCategoryOf('EXPORT')).toBe('export');
    for (const type of ['RUN_EVENT', 'GATE_EVENT', 'AGENT_EVENT', 'PUBLICATION_EVENT', 'INTEGRATION_CALL', 'AUDIT_DELIVERY_FAILED'] as const) {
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
  });

  it('period picked by days covers the whole of the first and the last day', () => {
    expect(dayRangeFilters(new Date(2026, 10, 26, 15, 30), new Date(2026, 10, 28, 9, 0))).toEqual({
      from: new Date(2026, 10, 26, 0, 0, 0, 0).toISOString(),
      to: new Date(2026, 10, 28, 23, 59, 59, 999).toISOString(),
    });
    expect(dayRangeFilters(new Date(2026, 10, 26), null)).toEqual({ from: new Date(2026, 10, 26).toISOString(), to: undefined });
    expect(dayRangeFilters(null, null)).toEqual({ from: undefined, to: undefined });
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

  it('names the run, gate, agent and publication actions after their run', async () => {
    await expectInBothLocales(SYSTEM_SENTENCES, (type, action, details) => runEvent(type, action, details));
  });

  it('names an outgoing integration call after the system it went to, whatever the suffix is', async () => {
    await expectInBothLocales(INTEGRATION_SENTENCES, (type, action, details) => runEvent(type, action, details, INTEGRATION_TARGET));
  });

  it('names the access to the journal, its purge and archive, and the delivery report', async () => {
    await expectInBothLocales(JOURNAL_SENTENCES, (type, action, details) => runEvent(type, action, details, { entity_type: 'user_activity' }));
  });

  it('does not invent a subject when the run has no name: the run id stands in, then nothing', async () => {
    await i18n.changeLanguage('en');
    const unnamed = runEvent('RUN_EVENT', 'run.started', {}, { entity_title: undefined });
    expect(describeActivityEvent(unnamed, i18n.t)).toBe('Run started: run 9f1c2d3e-0000-4000-8000-000000000001');
    expect(describeActivityEvent({ ...unnamed, entity_id: undefined }, i18n.t)).toBe('Run started');
    // того же события без details: узел и переход не упоминаются
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.node_failed', { error_code: 'E' }), i18n.t)).toBe('Run node failed: flow «nightly-main»');
  });

  it('keeps the generic sentence for an action it does not know', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(runEvent('RUN_EVENT', 'run.paused'), i18n.t)).toBe('Run: paused');
    expect(describeActivityEvent(runEvent('AUDIT_DELIVERY_FAILED', 'audit.something_new', {}, { entity_type: 'user_activity' }), i18n.t))
      .toBe('Activity journal: something new');
    // очистка и архивация подписываются типом: действие может быть любым
    expect(describeActivityEvent(runEvent('JOURNAL_PURGED', 'journal.compacted', { rows: 10 }), i18n.t)).toBe('Activity journal purged · 10 records');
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
    // маршрут неизвестен (отказ до подбора обработчика) — остаётся метод запроса
    expect(describeActivityEvent(denied('http.get'), i18n.t)).toBe('Access denied: GET request');
    expect(describeActivityEvent(denied('http.delete', { http_method: 'DELETE' }), i18n.t)).toBe('Access denied: DELETE request');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(denied('projects.get', { entity_type: 'project', entity_id: 'p-1' }), i18n.t)).toBe('Отказано в доступе: проект');
    expect(describeActivityEvent(denied('http.get'), i18n.t)).toBe('Отказано в доступе: запрос GET');
  });

  it('does not leave an empty target when neither the entity nor the route is known', () => {
    const { t } = recorder();
    expect(describeActivityEvent(denied('projects.get'), t)).toBe('activity.action.accessDenied|{"target":"projects"}');
  });

  it('tells an administration section, a log and a resource view apart', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(view('settings.mcp_servers.get', { view_kind: 'admin_section', section: 'mcp_servers' }), i18n.t))
      .toBe('Administration section opened: mcp servers');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Opened log: audit · 120 records');
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: 8 }, { entity_type: 'project' }), i18n.t))
      .toBe('Viewed: project · 8 records');
    await i18n.changeLanguage('ru');
    expect(describeActivityEvent(view('settings.mcp_servers.get', { view_kind: 'admin_section', section: 'mcp_servers' }), i18n.t))
      .toBe('Открыт раздел администрирования: mcp servers');
    expect(describeActivityEvent(view('runs.audit.get', { view_kind: 'log', section: 'audit', records_number: 120 }), i18n.t))
      .toBe('Открыт журнал: audit · 120 записей');
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource', records_number: 8 }, { entity_type: 'project' }), i18n.t))
      .toBe('Просмотрено: проект · 8 записей');
  });

  it('reads the viewed section under the name of the contract description as well', async () => {
    await i18n.changeLanguage('en');
    expect(describeActivityEvent(view('runs.diff.get', { view_kind: 'log', view_section: 'diff' }), i18n.t)).toBe('Opened log: diff');
    // без объёма предложение остаётся полным
    expect(describeActivityEvent(view('projects.get', { view_kind: 'resource' }, { entity_type: 'project' }), i18n.t)).toBe('Viewed: project');
    // вид и раздел не указаны — это просмотр ресурса по типу сущности
    expect(describeActivityEvent(view('projects.get', {}, { entity_type: 'project' }), i18n.t)).toBe('Viewed: project');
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
