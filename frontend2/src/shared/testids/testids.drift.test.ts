import { describe, expect, it, beforeAll } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { TESTIDS } from './testids';
// v1-реестр — для кросс-древного drift-guard'а: e2e_v2 page-objects берут v2-реестр,
// а CI-матрица гоняет тот же сюит и против v1 (frontend/). Значения обязаны совпадать.
// (vitest frontend/ берёт только src/**/*.test.jsx, а v1-реестр — .ts, поэтому кросс-чек
// живёт здесь; tsc (include: ["src"]) дополнительно верифицирует кросс-импорт на typecheck.)
import { TESTIDS as V1_TESTIDS } from '../../../../frontend/src/testids';

// vitest держит cwd = корень с vitest.config (frontend2/), поэтому src/ резолвится надёжно.
// В v2 сканируем три корневых поддерева продакшн-кода: shared/, app/ и domains/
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

// Единый обходчик реестра → листья (строка | keyed-функция). Используется и для
// registry↔markup (внутри v2), и для cross-tree v1↔v2 parity — один обходчик, не два.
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
const v2Leaves = collectLeaves(TESTIDS);
const staticLeaves = v2Leaves.filter((l) => l.kind === 'string');
const keyedLeaves = v2Leaves.filter((l) => l.kind === 'function');

beforeAll(() => {
  const files = SRC_DIRS.flatMap((d) => collectSourceFiles(d));
  const lines = files.flatMap((f) => fs.readFileSync(f, 'utf8').split('\n'));
  dataTestidLines = lines.filter((l) => l.includes('data-testid'));
  // Санитарная проверка: если сканер вдруг ничего не нашёл, тесты ниже прошли бы вакуумно.
  expect(dataTestidLines.length, 'scan found zero data-testid lines — scanner is broken').toBeGreaterThan(0);
});

describe('TESTIDS drift guard — каждое значение реестра используется в разметке', () => {
  it.each(staticLeaves.map(({ path: p, value }) => [p, value]))(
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

  it.each(keyedLeaves.map(({ path: p, sample }) => [p, sample]))(
    'keyed   TESTIDS.%s(...)  префикс шаблона есть в data-testid-разметке',
    (regPath, sample) => {
      // Вызываем с сентинелем, чтобы выделить статический префикс шаблона (${...} отбрасывается).
      const prefix: string = sample.split('__A__')[0] ?? '';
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

// === Cross-tree parity: v1 (frontend/) vs v2 (frontend2/) =====================
// e2e_v2 использует v2-реестр, а CI-матрица гоняет сюит и против v1. Если значения
// разойдутся, v1-прогон будет искать v2-селекторы и молча падать — поэтому оба реестра
// обязаны содержать одинаковый набор ключей с одинаковыми значениями/шаблонами.
describe('TESTIDS cross-tree drift guard — frontend (v1) vs frontend2 (v2)', () => {
  const v1Leaves = collectLeaves(V1_TESTIDS);
  const v1Map = new Map(v1Leaves.map((l) => [l.path, l]));
  const v2Map = new Map(v2Leaves.map((l) => [l.path, l]));
  const v1Paths = new Set(v1Map.keys());
  const v2Paths = new Set(v2Map.keys());
  const onlyV1 = [...v1Paths].filter((p) => !v2Paths.has(p)).sort();
  const onlyV2 = [...v2Paths].filter((p) => !v1Paths.has(p)).sort();
  const commonPaths = [...v1Paths].filter((p) => v2Paths.has(p)).sort();

  it('оба реестра разворачиваются в непустой набор листьев (сканер не сломался)', () => {
    expect(v1Leaves.length, 'v1 TESTIDS пуст или сканер его не увидел').toBeGreaterThan(0);
    expect(v2Leaves.length, 'v2 TESTIDS пуст или сканер его не увидел').toBeGreaterThan(0);
  });

  it('набор ключей (путей) совпадает между v1 и v2', () => {
    const diverged = onlyV1.length + onlyV2.length;
    expect(
      diverged === 0,
      `Набор ключей TESTIDS расходится между frontend/ (v1) и frontend2/ (v2).\n` +
        (onlyV1.length ? `  только в v1: ${onlyV1.join(', ')}\n` : '') +
        (onlyV2.length ? `  только в v2: ${onlyV2.join(', ')}\n` : '') +
        `Синхронизируй ключ в обоих деревьях (frontend/src/testids.ts и ` +
        `frontend2/src/shared/testids/testids.ts), иначе v1-прогон сюита упадёт по ` +
        `отсутствию или лишнему селектору.`,
    ).toBe(true);
  });

  it.each(commonPaths.map((p) => [p, v1Map.get(p), v2Map.get(p)] as const))(
    'TESTIDS.%s — значение совпадает в v1 и v2',
    (_path, a, b) => {
      if (!a || !b) return; // защищено предыдущим кейсом; для tsc/noUncheckedIndexedAccess
      expect(
        a.kind === b.kind,
        `TESTIDS.${a.path}: тип листа расходится (v1=${a.kind}, v2=${b.kind}).`,
      ).toBe(true);
      if (a.kind === 'string' && b.kind === 'string') {
        expect(
          a.value === b.value,
          `TESTIDS.${a.path}: строковое значение расходится.\n` +
            `  v1: ${JSON.stringify(a.value)}\n  v2: ${JSON.stringify(b.value)}`,
        ).toBe(true);
      } else if (a.kind === 'function' && b.kind === 'function') {
        expect(
          a.sample === b.sample,
          `TESTIDS.${a.path}: шаблон функции расходится (вызов с сентинелями даёт разный результат).\n` +
            `  v1: ${JSON.stringify(a.sample)}\n  v2: ${JSON.stringify(b.sample)}`,
        ).toBe(true);
      }
    },
  );
});
