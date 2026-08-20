import { describe, expect, it, beforeAll } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { TESTIDS } from './testids';

// vitest держит cwd = корень с vitest.config (frontend/), поэтому src/ резолвится надёжно.
// Сканируем три корневых поддерева продакшн-кода: shared/, app/ и domains/
// (не весь src/ целиком — там нет больше продакшн-кода; это изолирует drift-checker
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
      acc.push(full);
    }
  }
  return acc;
}

// Единый обходчик реестра → листья (строка | keyed-функция).
type Leaf =
  | { path: string; kind: 'string'; value: string }
  | { path: string; kind: 'function'; sample: string };

// Keyed-билдеры (fieldId/optionId) могут иметь арность 0/1/2 — перебираем по убыванию,
// пока вызов не удастся. Для темплейт-литералов sentinel-подстановка выделяет статический
// префикс/суффикс без привязки к бизнес-id; лишние аргументы игнорируются.
function callWithSentinels(fn: (...args: string[]) => string): string {
  const attempts: string[][] = [['__A__', '__B__'], ['__A__'], []];
  for (const args of attempts) {
    try {
      return String(fn(...args));
    } catch {
      // пробуем следующую арность
    }
  }
  return '<uncallable>';
}

function collectLeaves(obj: unknown, prefix = '', acc: Leaf[] = []): Leaf[] {
  if (!obj || typeof obj !== 'object') return acc;
  for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
    const p = prefix ? `${prefix}.${k}` : k;
    if (typeof v === 'string') {
      acc.push({ path: p, kind: 'string', value: v });
    } else if (typeof v === 'function') {
      acc.push({
        path: p,
        kind: 'function',
        sample: callWithSentinels(v as (...args: string[]) => string),
      });
    } else if (v && typeof v === 'object') {
      collectLeaves(v, p, acc);
    }
  }
  return acc;
}

const escapeRe = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
// Значение как целый токен: не окружено word-символом или дефисом (иначе 'editor' матчится
// внутри 'diff-editor', а 'gate-action-drawer' — внутри более длинного testid).
const asToken = (v: string): RegExp => new RegExp(`(?<![\\w-])${escapeRe(v)}(?![\\w-])`);

let dataTestidLines: string[] = [];
let allSourceLines: string[] = [];
const leaves = collectLeaves(TESTIDS);
const staticLeaves = leaves.filter((l) => l.kind === 'string');
const keyedLeaves = leaves.filter((l) => l.kind === 'function');

beforeAll(() => {
  const files = SRC_DIRS.flatMap((d) => collectSourceFiles(d));
  const lines = files.flatMap((f) => fs.readFileSync(f, 'utf8').split('\n'));
  allSourceLines = lines;
  dataTestidLines = lines.filter((l) => l.includes('data-testid'));
  // Санитарная проверка: если сканер вдруг ничего не нашёл, тесты ниже прошли бы вакуумно.
  expect(dataTestidLines.length, 'scan found zero data-testid lines — scanner is broken').toBeGreaterThan(0);
});

describe('TESTIDS drift guard — каждое значение реестра используется в разметке', () => {
  it.each(staticLeaves.map(({ path: p, value }) => [p, value]))(
    'static  TESTIDS.%s = "%s"  есть в data-testid-разметке',
    (regPath, value) => {
      // Многие компоненты ссылаются на реестр напрямую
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

  it.each(keyedLeaves.map(({ path: p, sample }) => [p, sample]))(
    'keyed   TESTIDS.%s(...)  префикс шаблона есть в data-testid-разметке',
    (regPath, sample) => {
      // Вызываем с сентинелем, чтобы выделить статический префикс шаблона (${...} отбрасывается).
      const prefix: string = sample.split('__A__')[0] ?? '';
      expect(prefix.length, `не удалось выделить префикс для TESTIDS.${regPath}`).toBeGreaterThan(0);
      const refCall = `TESTIDS.${regPath}(`;
      const prefixFound = dataTestidLines.some((line) => line.includes('data-testid') && line.includes(prefix));
      // Вызов реестра может жить и вне data-testid-строки (резолвер передаётся в общий
      // компонент) — такая ссылка сильнее: опечатку пути ловит tsc (как в static-ветке).
      // Но строка вызова обязана быть testid-контекстом (data-testid или идентификатор
      // вида *TestId*) — иначе вызов где угодно в коде вакуумно удовлетворял бы guard.
      const refCallFound = allSourceLines.some(
        (line) => line.includes(refCall) && /testid/i.test(line),
      );
      expect(
        prefixFound || refCallFound,
        `TESTIDS.${regPath}(...) → префикс шаблона "${prefix}" (или вызов ${refCall}) ` +
          `не найден в исходниках.\n` +
          `Если шаблон в компоненте переименован, обнови TESTIDS.${regPath} (или наоборот).`,
      ).toBe(true);
    },
  );
});
