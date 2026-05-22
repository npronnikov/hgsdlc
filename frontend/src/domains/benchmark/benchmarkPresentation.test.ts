import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

import ru from '@shared/i18n/locales/ru.json';

const benchCss = readFileSync(
  resolve(process.cwd(), 'src/domains/benchmark/suites/ui/bench.css'),
  'utf8',
);

describe('benchmark presentation', () => {
  it('uses benchmark terminology throughout the Russian benchmark interface', () => {
    const benchmarkCopy = JSON.stringify({
      nav: ru.nav.benchmark,
      route: {
        benchmark: ru.route.benchmark,
        benchmarkWizard: ru.route.benchmarkWizard,
      },
      bench: ru.bench,
    });

    expect(benchmarkCopy).not.toMatch(/эксперимент/i);
    expect(ru.nav.benchmark).toBe('Бенчмарки');
    expect(ru.bench.suite.newSuite).toBe('＋ Новый бенчмарк');
  });

  it('does not override the application primary token inside benchmark pages', () => {
    const benchmarkTokenBlock = benchCss.match(
      /\.bench-page,\s*\.bench-wizard,\s*\.bench-drawer\s*\{([^}]*)\}/s,
    )?.[1];

    expect(benchmarkTokenBlock).toBeDefined();
    expect(benchmarkTokenBlock).not.toMatch(/--primary\s*:/);
    expect(benchmarkTokenBlock).toMatch(/--bench-primary\s*:/);
  });
});
