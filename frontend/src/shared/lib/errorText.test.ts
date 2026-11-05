import { describe, expect, it } from 'vitest';
import { i18n } from '@shared/i18n';

import { ApiRequestError } from '@shared/api/request';
import { errorTexts, fieldLabel, formatViolation, isSafeDisplayText } from './errorText';

async function withLanguage(lang: 'ru' | 'en', run: () => void): Promise<void> {
  const previous = i18n.language;
  await i18n.changeLanguage(lang);
  try {
    run();
  } finally {
    await i18n.changeLanguage(previous);
  }
}

describe('errorTexts — structured violations (rule/path/params)', () => {
  it('localizes a single max_length violation in ru and en', async () => {
    const error = new ApiRequestError('validation_error: Check', 'validation_error', [], 400, [
      { code: 'max_length', location: 'body', path: '/description', message: 'x', params: { max: 1024, unit: 'characters' } },
    ]);

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual(['Описание: максимум 1024 символа']);
    });
    await withLanguage('en', () => {
      expect(errorTexts(error).lines).toEqual(['Description: maximum 1024 characters']);
    });
  });

  it('localizes plural forms by the limit value', async () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'max_length', location: 'body', path: '/name', params: { max: 1, unit: 'characters' } },
      { code: 'max_bytes', location: 'body', path: '/name', params: { max: 5000, unit: 'bytes' } },
    ]);

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual(['Имя: максимум 1 символ', 'Имя: максимум 5000 байт']);
    });
  });

  it('renders nested list paths as row labels and keeps server order', async () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/title' },
      { code: 'invalid_format', location: 'body', path: '/repositories/1/repo_url' },
      { code: 'duplicate', location: 'body', path: '/repositories/0/name' },
    ]);

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual([
        'Название: обязательно для заполнения',
        'Репозитории › строка 2 › URL репозитория: в недопустимом формате',
        'Репозитории › строка 1 › Имя: уже существует',
      ]);
    });
  });

  it('prefixes non-body locations', async () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'max_length', location: 'query', path: '/format', params: { max: 32, unit: 'characters' } },
      { code: 'required', location: 'header', path: '/Idempotency-Key' },
    ]);

    await withLanguage('ru', () => {
      const lines = errorTexts(error).lines;
      expect(lines[0]).toBe('параметр запроса format: максимум 32 символа');
      expect(lines[1]).toBe('заголовок Idempotency-Key: обязательно для заполнения');
    });
  });

  it('falls back to the safe server message for an unknown rule code', async () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'brand_new_rule', location: 'body', path: '/name', message: 'must start with a letter' },
    ]);

    await withLanguage('en', () => {
      expect(errorTexts(error).lines).toEqual(['Name: must start with a letter']);
    });
  });

  it('uses a generic phrase only when neither rule nor message is available', async () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'brand_new_rule', location: 'body', path: '/name' },
    ]);

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual(['Имя: ошибка проверки данных']);
    });
  });

  it('reports explicit backend truncation', () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/name' },
    ], { violations_truncated: true });

    expect(errorTexts(error).truncated).toBe(true);
  });
});

describe('errorTexts — legacy fallbacks', () => {
  it('keeps existing RULES translations for legacy errors', async () => {
    const error = new ApiRequestError(
      'validation_error: Duplicate node id: a',
      'validation_error',
      ['Duplicate node id: a', 'Unreachable node: b'],
      400,
    );

    await withLanguage('ru', () => {
      const lines = errorTexts(error).lines;
      expect(lines).toHaveLength(2);
      expect(lines[0]).toContain('a');
      expect(lines[0]).not.toBe('Duplicate node id: a');
    });
  });

  it('keeps an unmapped safe message visible instead of a generic phrase', async () => {
    const error = new ApiRequestError(
      'validation_error: Brand-new rule from a newer backend',
      'validation_error',
      ['Brand-new rule from a newer backend'],
      400,
    );

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual(['Brand-new rule from a newer backend']);
    });
  });

  it('hides technical payloads (HTML, JSON fragments) behind safe fallbacks', async () => {
    const html = new Error('<html><body>502 Bad Gateway</body></html>');
    (html as Error & { status: number }).status = 502;
    const json = new Error('{"timestamp":"2026-11-05"}');
    (json as Error & { status: number }).status = 503;
    const noStatus = new Error('{"timestamp":"2026-11-05"}');

    await withLanguage('ru', () => {
      // 5xx — всегда безопасная фраза, payload не показываем
      expect(errorTexts(html).lines).toEqual([i18n.t('errors.serverError')]);
      expect(errorTexts(json).lines).toEqual([i18n.t('errors.serverError')]);
      // без статуса JSON-обломок не показываем дословно — только транспортный fallback
      expect(errorTexts(noStatus).lines).toEqual([i18n.t('errors.transportFallback')]);
    });
  });

  it('shows a safe localized message for unexpected 5xx without payload', async () => {
    const error = new ApiRequestError(
      'internal_error: JDBC exception on table sdlc_secret',
      'internal_error',
      [],
      500,
    );

    await withLanguage('ru', () => {
      expect(errorTexts(error).lines).toEqual([i18n.t('errors.serverError')]);
    });
  });

  it('returns no lines for errors without any readable content', () => {
    expect(errorTexts(null).lines).toEqual([]);
    expect(errorTexts(new Error('')).lines).toEqual([]);
  });
});

describe('helpers', () => {
  it('humanizes unknown path segments and unescapes JSON pointers', async () => {
    await withLanguage('en', () => {
      expect(fieldLabel('/some_unknown_field')).toBe('some unknown field');
      expect(fieldLabel('/a~1b~0c')).toBe('a/b~c');
      expect(fieldLabel('', 'query')).toBe('query parameter');
    });
  });

  it('interpolates allowlist params', async () => {
    await withLanguage('en', () => {
      expect(formatViolation({ code: 'invalid_type', location: 'body', path: '/files', params: { expected_type: 'array' } }))
        .toBe('Files: expected type array');
    });
  });

  it('classifies unsafe display text', () => {
    expect(isSafeDisplayText('plain reason')).toBe(true);
    expect(isSafeDisplayText('<!DOCTYPE html>')).toBe(false);
    expect(isSafeDisplayText('{"a":1}')).toBe(false);
    expect(isSafeDisplayText('   ')).toBe(false);
  });
});
