import { afterEach, describe, expect, it } from 'vitest';
import { i18n } from '@shared/i18n/index';
import {
  ACTIVITY_EVENT_TYPES,
  EVENT_VOCABULARY,
  activityCategoryOf,
  activityEventCaption,
  activityTypeLabel,
  describeActivityEvent,
  type ActivityEventType,
  type ActivityLabel,
  type EventTypeVocabulary,
  type UserActivityEvent,
} from './index';

// заглушка перевода: ключ с подставленными опциями, а без опций — с отметкой (иначе «перевод» неотличим от отсутствующего);
// по собранным ключам видно, какой ключ прочитано
function recorder(): { t: ActivityLabel; keys: string[] } {
  const keys: string[] = [];
  const t = ((key: string, options?: Record<string, unknown>) => {
    keys.push(key);
    return options ? `${key}|${JSON.stringify(options)}` : `${key}^`;
  }) as ActivityLabel;
  return { t, keys };
}

/** Событие словаря: минимум, при котором фраза читается. */
function vocabularyEvent(type: ActivityEventType, action: string, patch: Partial<UserActivityEvent> = {}): UserActivityEvent {
  return {
    seq: 1, occurred_at: '2026-11-22T12:41:07Z', user_id: 'demo', event_type: type, category: activityCategoryOf(type), action,
    entity_type: 'user', entity_title: 'demo', result: 'SUCCESS', http_method: 'GET', http_path: '/api/x',
    details: { decision: 'accepted', sessions_terminated: 2, object_login: 'demo' }, ...patch,
  };
}

/** Перевод ключа — с числом (формы множественного числа) или без него; нет перевода — возвращён сам ключ. */
function translated(key: string): string {
  const plural = String(i18n.t(key, { count: 2 }));
  return plural === key ? String(i18n.t(key)) : plural;
}

function keysOf(item: EventTypeVocabulary): string[] {
  return [`activity.type.${item.type}`, ...item.actions.map((action) => action.key), ...(item.routes ?? []).map((route) => route.key)];
}

const UNKNOWN = '__unknown__';
/** Шаблон без слов — одинаков в обеих локалях. */
const SAME_IN_BOTH = new Set(['activity.action.generic']);

/** [тип, действие, английская подпись, русская подпись] */
type SentenceCase = [ActivityEventType, string, string, string];

afterEach(async () => {
  await i18n.changeLanguage('en');
});

describe('eventVocabulary', () => {
  it('lists the types of the contract in the order of the backend enum', () => {
    expect(EVENT_VOCABULARY.map((item) => item.type)).toEqual([...ACTIVITY_EVENT_TYPES]);
  });

  it('reads every fixed action and route template through the key the vocabulary names', () => {
    type Case = [string, string, Partial<UserActivityEvent>];
    for (const item of EVENT_VOCABULARY) {
      const cases: Case[] = [
        ...item.actions.map((action): Case => [action.action, action.key, {}]),
        ...(item.routes ?? []).map((route): Case => [route.example, route.key, { entity_type: route.entityType, details: route.details }]),
      ];
      for (const [action, key, patch] of cases) {
        const { t, keys } = recorder();
        describeActivityEvent(vocabularyEvent(item.type, action, patch), t);
        expect(keys, `${item.type} ${action}`).toContain(key);
      }
    }
  });

  it('gives every element of the vocabulary a translation of its own in both locales', async () => {
    const english = new Map<string, string>();
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const item of EVENT_VOCABULARY) {
        for (const key of keysOf(item)) {
          const text = translated(key);
          expect(text, `${language} ${key}`).not.toBe(key);
          if (language === 'en') english.set(key, text);
          else if (!SAME_IN_BOTH.has(key)) expect(text, key).not.toBe(english.get(key));
        }
      }
    }
  });

  it('sends an action it does not know to the fallback the vocabulary names', async () => {
    await i18n.changeLanguage('en');
    // решение ассистента называет не действие, а сведения — фраза типа читается с принятым решением
    const bare = (item: EventTypeVocabulary): Partial<UserActivityEvent> => ({
      entity_title: undefined, details: item.type === 'ASSISTANT_DECIDED' ? { decision: 'accepted' } : undefined,
    });
    for (const item of EVENT_VOCABULARY) {
      const { t, keys } = recorder();
      const sentence = describeActivityEvent(vocabularyEvent(item.type, UNKNOWN, bare(item)), t);
      if (item.unknown.kind === 'typePhrase') {
        expect(keys, item.type).toContain(item.unknown.key);
      } else if (item.unknown.kind === 'generic') {
        // запасной шаблон «{{entity}}: {{action}}»
        expect(sentence, item.type).toMatch(/^activity\.action\.generic\|/);
      } else {
        expect(describeActivityEvent(vocabularyEvent(item.type, UNKNOWN, bare(item)), i18n.t), item.type)
          .toBe(activityTypeLabel(item.type, i18n.t));
      }
    }
  });

  it('substitutes the type label for a masked row, whatever the row carries', async () => {
    await i18n.changeLanguage('ru');
    for (const item of EVENT_VOCABULARY) {
      const row = vocabularyEvent(item.type, item.actions[0]?.action ?? UNKNOWN, {
        entity_title: 'mallory', details: { attempted_username: 'mallory' },
      });
      const caption = activityEventCaption(row, true, i18n.t);
      expect(caption, item.type).toBe(activityTypeLabel(item.type, i18n.t));
      expect(caption, item.type).not.toContain('mallory');
      expect(activityEventCaption(row, false, i18n.t)).toBe(describeActivityEvent(row, i18n.t));
    }
  });

  it('keeps the free text of the details out of the sentence', async () => {
    for (const item of EVENT_VOCABULARY) {
      for (const action of item.actions) {
        const sentence = describeActivityEvent(
          vocabularyEvent(item.type, action.action, { details: { comment: 'RAW-COMMENT', reason: 'RAW-REASON' } }), i18n.t,
        );
        expect(sentence, `${item.type} ${action.action}`).not.toContain('RAW-');
      }
    }
  });

  it('names in words the events that had no phrase of their own', async () => {
    const cases: SentenceCase[] = [
      ['LOGIN_FAILED', 'auth.session.rejected', 'Session token rejected', 'Токен сессии отклонён'],
      ['API_KEY_USED', 'api_key.authentication_failed', 'Request with an API key rejected', 'Запрос по API-ключу отклонён'],
      ['ADMIN_AUDIT_TOGGLED', 'audit.policy.applied', 'Effective journal policy recorded at instance start',
        'Действующая политика журнала записана при старте экземпляра'],
    ];
    for (const language of ['en', 'ru'] as const) {
      await i18n.changeLanguage(language);
      for (const [type, action, english, russian] of cases) {
        const sentence = describeActivityEvent(
          vocabularyEvent(type, action, { entity_type: 'journal_store', entity_title: 'bob', details: undefined }), i18n.t,
        );
        expect(sentence, `${type} ${action} (${language})`).toBe(language === 'en' ? english : russian);
      }
    }
  });
});
