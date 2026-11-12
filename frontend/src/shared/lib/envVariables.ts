/**
 * Чистые функции для env-переменных run/debug-run.
 *
 * Лежит в @shared/lib (не в домене runtime), потому что используется 3+ доменами
 * (runtime/flow-debug, runtime/run-launch, runtime/schedule) — правило «3+ домена → shared»
 * (05-decision.md §5.7).
 */

/** YAML declarations are the sole source of launch inputs. */
export interface EnvField {
  key: string;
  title: string;
  hint?: string;
}

export function envVariableLabel(fields: EnvField[] | null | undefined, key: string): string {
  const title = Array.isArray(fields) ? fields.find((field) => field?.key === key)?.title : undefined;
  return typeof title === 'string' && title.trim() ? title.trim() : `env.${key}`;
}

export function envVariableHint(fields: EnvField[] | null | undefined, key: string): string | undefined {
  const hint = Array.isArray(fields) ? fields.find((field) => field?.key === key)?.hint : undefined;
  return typeof hint === 'string' ? hint.trim() || undefined : undefined;
}

export function collectDeclaredEnvKeys(fields?: EnvField[] | null): string[] {
  if (!Array.isArray(fields)) return [];
  return [...new Set(fields.filter((field) => typeof field?.key === 'string' && field.key.trim())
    .map((field) => field.key))];
}

export function buildEnvObject(values: Record<string, unknown> = {}): Record<string, unknown> {
  const result: Record<string, unknown> = {};
  Object.entries(values ?? {}).forEach(([key, value]) => {
    const normalizedKey = String(key ?? '').trim();
    if (!normalizedKey) {
      return;
    }
    if (typeof value === 'string') {
      const normalizedValue = value.trim();
      if (!normalizedValue) {
        return;
      }
      result[normalizedKey] = normalizedValue;
      return;
    }
    if (value !== undefined && value !== null) {
      result[normalizedKey] = value;
    }
  });
  return result;
}
