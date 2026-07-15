// Дрифт-сторож: каждое значение из реестра TESTIDS (frontend/src/testids.ts) должно
// присутствовать в разметке как data-testid. Фронт НЕ импортирует реестр (пишет литералы),
// поэтому строка каждого testid авторизована дважды — в TESTIDS и в JSX/onRow-разметке —
// без связи на уровне компиляции. Этот тест — единственный страж: если кто-то переименует
// литерал в компоненте (или значение в реестре), не обновив второе, e2e молча покраснеет;
// здесь это ловится на этапе `npm test`.
//
// Контракт ОДНОНАПРАВЛЕННЫЙ: проверяем «каждое значение реестра есть в разметке» (защита e2e).
// Обратное («каждый data-testid разметки есть в реестре») НЕ проверяем намеренно — есть
// легаси/mock-testid'ы редакторов (editor, diff-editor, markdown-preview ...) и служебные
// (action-badge, dirty-badge в ChangedFilesList), которые e2e не касаются и в реестре не нужны.
//
// Почему «строка содержит data-testid И значение», а не точный парсинг атрибута:
// в кодбейсе четыре синтаксических формы (data-testid="x", data-testid={`x-${id}`},
// 'data-testid': 'x' в onRow/components AntD Table, data-testid={'x'}). Все они держат
// значение на одной строке с токеном data-testid; требования «на этой же строке» достаточно,
// чтобы отсечь совпадения по CSS-классам (rowClassName) и комментариям.
import { describe, expect, it, beforeAll } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { TESTIDS } from './testids';

// vitest держит cwd = корень с vitest.config.js (frontend/), поэтому src/ резолвится надёжно.
// (import.meta.url под трансформом vitest отдаёт не file:-схему — fileURLToPath падает.)
const SRC_DIR = path.resolve(process.cwd(), 'src');

// Собрать все продакшн-исходники под src/, исключая сам реестр и любые тесты (*.test.*).
function collectSourceFiles(dir, acc = []) {
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    if (ent.name === 'node_modules' || ent.name === 'dist') continue;
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      collectSourceFiles(full, acc);
    } else if (/\.(jsx|js|mjs|tsx|ts)$/.test(ent.name)) {
      if (/\.test\./.test(ent.name)) continue; // тесты — не разметка
      if (/(^|[/\\])testids\.ts$/.test(full)) continue; // реестр — валидируется, не сканируется
      acc.push(full);
    }
  }
  return acc;
}

// Статические значения и keyed-функции реестра, с точкой-путём для читаемого имени кейса.
function collectRegistry(obj, prefix = '', statics = [], keyed = []) {
  for (const [k, v] of Object.entries(obj)) {
    const p = prefix ? `${prefix}.${k}` : k;
    if (typeof v === 'function') keyed.push({ path: p, fn: v });
    else if (typeof v === 'string') statics.push({ path: p, value: v });
    else if (v && typeof v === 'object') collectRegistry(v, p, statics, keyed);
  }
  return { statics, keyed };
}

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
// Значение как целый токен: не окружено word-символом или дефисом (иначе 'editor' матчится
// внутри 'diff-editor', а 'gate-action-drawer' — внутри более длинного testid).
const asToken = (v) => new RegExp(`(?<![\\w-])${escapeRe(v)}(?![\\w-])`);

let dataTestidLines = [];
const { statics, keyed } = collectRegistry(TESTIDS);

beforeAll(() => {
  const files = collectSourceFiles(SRC_DIR);
  const lines = files.flatMap((f) => fs.readFileSync(f, 'utf8').split('\n'));
  dataTestidLines = lines.filter((l) => l.includes('data-testid'));
  // Санитарная проверка: если сканер вдруг ничего не нашёл, тесты ниже прошли бы вакуумно.
  expect(dataTestidLines.length, 'scan found zero data-testid lines — scanner is broken').toBeGreaterThan(0);
});

describe('TESTIDS drift guard — каждое значение реестра рендерится в разметке', () => {
  it.each(statics.map(({ path, value }) => [path, value]))(
    'static  TESTIDS.%s = "%s"  есть в data-testid-разметке',
    (regPath, value) => {
      const found = dataTestidLines.some((line) => asToken(value).test(line));
      expect(
        found,
        `TESTIDS.${regPath} = "${value}" не найден как data-testid ни в одном продакшн-исходнике под src/.\n` +
          `Дрифт реестра и разметки: приведи литерал в компоненте (или значение в TESTIDS) в соответствие.`,
      ).toBe(true);
    },
  );

  it.each(keyed.map(({ path, fn }) => [path, fn]))(
    'keyed   TESTIDS.%s(...)  префикс шаблона есть в data-testid-разметке',
    (regPath, fn) => {
      // Вызываем с сентинелем, чтобы выделить статический префикс шаблона (${...} отбрасывается).
      const sample = String(fn('__DRIFT_SENTINEL__'));
      const prefix = sample.split('__DRIFT_SENTINEL__')[0];
      expect(prefix.length, `не удалось выделить префикс для TESTIDS.${regPath}`).toBeGreaterThan(0);
      const found = dataTestidLines.some((line) => line.includes('data-testid') && line.includes(prefix));
      expect(
        found,
        `TESTIDS.${regPath}(...) → префикс шаблона "${prefix}" не найден в data-testid-разметке.\n` +
          `Если шаблон в компоненте переименован, обнови TESTIDS.${regPath} (или наоборот).`,
      ).toBe(true);
    },
  );
});
