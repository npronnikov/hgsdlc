import { describe, expect, it, beforeAll } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { TESTIDS } from './testids';

// vitest держит cwd = корень с vitest.config (frontend2/), поэтому src/ резолвится надёжно.
// В v2 сканируем три корневых поддерева продакшн-кода: shared/, app/ и domains/
// (не весь src/ целиком — там нет больше продакшн-кода; это刻意 isolates drift-checker
// от возможных будущих instrumentation директорий).
const SRC_DIRS = ['src/shared', 'src/app', 'src/domains'].map((p) =>
  path.resolve(process.cwd(), p),
);

// Собрать все продакшн-исходники под выбранными поддеревьями,
// исключая сам реестр testids.ts (он — канон, валидируется, не сканируется)
// и любые тесты (*.test.*).
function collectSourceFiles(dir: string, acc: string[] = []): string[] {
  let entries: fs.Dirent[];
  try {
    entries = fs.readdirSync(dir, { withFileTypes: true });
  } catch {
    return acc;
  }
  for (const ent of entries) {
    if (ent.name === 'node_modules' || ent.name === 'dist') continue;
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      collectSourceFiles(full, acc);
    } else if (/\.(jsx|js|mjs|tsx|ts)$/.test(ent.name)) {
      if (/\.test\./.test(ent.name)) continue; // тесты — не разметка
      if (/(^|[/\\])testids\.ts$/.test(full)) continue; // реестр — не сканируется
      if (/(^|[/\\])testids\.drift\.test\.ts$/.test(full)) continue; // сам drift-guard
      acc.push(full);
    }
  }
  return acc;
}

// Статические значения и keyed-функции реестра, с точкой-путём для читаемого имени кейса.
type StaticEntry = { path: string; value: string };
type KeyedEntry = { path: string; fn: (...args: unknown[]) => string };
type Registry = { statics: StaticEntry[]; keyed: KeyedEntry[] };

function collectRegistry(obj: unknown, prefix = '', statics: StaticEntry[] = [], keyed: KeyedEntry[] = []): Registry {
  if (obj && typeof obj === 'object') {
    for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
      const p = prefix ? `${prefix}.${k}` : k;
      if (typeof v === 'function') {
        keyed.push({ path: p, fn: v as (...args: unknown[]) => string });
      } else if (typeof v === 'string') {
        statics.push({ path: p, value: v });
      } else if (v && typeof v === 'object') {
        collectRegistry(v, p, statics, keyed);
      }
    }
  }
  return { statics, keyed };
}

const escapeRe = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
// Значение как целый токен: не окружено word-символом или дефисом (иначе 'editor' матчится
// внутри 'diff-editor', а 'gate-action-drawer' — внутри более длинного testid).
const asToken = (v: string): RegExp => new RegExp(`(?<![\\w-])${escapeRe(v)}(?![\\w-])`);

let dataTestidLines: string[] = [];
const { statics, keyed } = collectRegistry(TESTIDS);

beforeAll(() => {
  const files = SRC_DIRS.flatMap((d) => collectSourceFiles(d));
  const lines = files.flatMap((f) => fs.readFileSync(f, 'utf8').split('\n'));
  dataTestidLines = lines.filter((l) => l.includes('data-testid'));
  // Санитарная проверка: если сканер вдруг ничего не нашёл, тесты ниже прошли бы вакуумно.
  expect(dataTestidLines.length, 'scan found zero data-testid lines — scanner is broken').toBeGreaterThan(0);
});

describe('TESTIDS drift guard — каждое значение реестра используется в разметке', () => {
  it.each(statics.map(({ path: p, value }) => [p, value]))(
    'static  TESTIDS.%s = "%s"  есть в data-testid-разметке',
    (regPath, value) => {
      // v1 проверял только литерал. В v2 многие компоненты ссылаются на реестр напрямую
      // (data-testid={TESTIDS.gate.summaryCard}), и такая ссылка — даже более сильная
      // форма drift-guard'а: опечатка в пути поймается tsc. Поэтому принимаем обе формы.
      const refLiteral = `TESTIDS.${regPath}`;
      const literalFound = dataTestidLines.some((line) => asToken(value).test(line));
      const refFound = dataTestidLines.some((line) => line.includes(refLiteral));
      expect(
        literalFound || refFound,
        `TESTIDS.${regPath} = "${value}" не найден ни как литерал, ни как TESTIDS.${regPath} ` +
          `ни в одном data-testid-исходнике под src/{shared,app,domains}/.\n` +
          `Дрифт реестра и разметки: приведи литерал в компоненте (или значение в TESTIDS) в соответствие.`,
      ).toBe(true);
    },
  );

  it.each(keyed.map(({ path: p, fn }) => [p, fn]))(
    'keyed   TESTIDS.%s(...)  префикс шаблона есть в data-testid-разметке',
    (regPath, fn) => {
      // Вызываем с сентинелем, чтобы выделить статический префикс шаблона (${...} отбрасывается).
      const sample = String(fn('__DRIFT_SENTINEL__'));
      const prefix: string = sample.split('__DRIFT_SENTINEL__')[0] ?? '';
      expect(prefix.length, `не удалось выделить префикс для TESTIDS.${regPath}`).toBeGreaterThan(0);
      const refCall = `TESTIDS.${regPath}(`;
      const prefixFound = dataTestidLines.some((line) => line.includes('data-testid') && line.includes(prefix));
      const refCallFound = dataTestidLines.some((line) => line.includes(refCall));
      expect(
        prefixFound || refCallFound,
        `TESTIDS.${regPath}(...) → префикс шаблона "${prefix}" (или вызов ${refCall}) ` +
          `не найден в data-testid-разметке.\n` +
          `Если шаблон в компоненте переименован, обнови TESTIDS.${regPath} (или наоборот).`,
      ).toBe(true);
    },
  );
});
