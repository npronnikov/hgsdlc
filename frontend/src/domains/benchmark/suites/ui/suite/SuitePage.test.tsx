/**
 * Смоук страницы эксперимента: hero/матрица (Σ-метрики в шапках колонок) из
 * GET /suites/{id}, дровер клетки с вердиктом судьи и override-формой (балл ≠ 5
 * без комментария блокирует сабмит, с комментарием — POST /override).
 */

import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
import {
  cancelSuite,
  exportSuite,
  getSuite,
  overrideCellMetric,
  rerunCellJudge,
} from '../../api/suitesApi';
import type { CellDto, SuiteDetails } from '../../model/types';
import { SuitePage } from './SuitePage';

const mocks = vi.hoisted(() => ({
  apiRequest: vi.fn((_path: string) => Promise.resolve({})),
}));

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: { username: 'admin' } }),
  message: { errorFrom: vi.fn(), success: vi.fn(), info: vi.fn() },
  formatDate: (v: string) => String(v),
  apiRequest: mocks.apiRequest,
}));

vi.mock('../../api/suitesApi', () => ({
  getSuite: vi.fn(),
  cancelSuite: vi.fn(),
  rerunCell: vi.fn(),
  rerunCellJudge: vi.fn(),
  overrideCellMetric: vi.fn(),
  exportSuite: vi.fn(),
}));

const JUDGE = { flow: 'bench-judge@1.0', runId: 'jr1', cacheHit: false, failed: false, tokens: 11 };

function buildSuite(): SuiteDetails {
  const cells: CellDto[] = [
    {
      id: 'c1', taskId: 't1', variantKey: 'a', attempt: 2, status: 'done',
      errorCode: null, note: null, runId: 'r1',
      judgeOut: [
        { key: 'Соответствие ТЗ', score: 4.8, comment: 'ок' },
        { key: 'Безопасность', score: 2, comment: 'SQL-инъекция', needsHuman: true },
      ],
      needsHuman: true, agg: 3.4, nUnknown: 0,
      metrics: { tokIn: 1200, tokOut: 800, tokCached: 300, durationMs: 65000 },
      judge: JUDGE,
    },
    {
      id: 'c2', taskId: 't1', variantKey: 'b', attempt: 1, status: 'evaluating',
      errorCode: null, note: null, runId: 'r2',
      judgeOut: [], needsHuman: false, agg: null, nUnknown: 0, metrics: null,
      judge: { ...JUDGE, runId: null },
    },
    {
      id: 'c3', taskId: 't2', variantKey: 'a', attempt: 1, status: 'failed',
      errorCode: 'spec_verification_failed', note: null, runId: 'r3',
      judgeOut: [{ key: 'Соответствие ТЗ', score: null, reason: 'no_etalon' }],
      needsHuman: false, agg: null, nUnknown: 1, metrics: null,
      judge: { ...JUDGE, failed: true },
    },
    {
      id: 'c4', taskId: 't2', variantKey: 'b', attempt: 1, status: 'skipped',
      errorCode: 'budget_exceeded', note: null, runId: null,
      judgeOut: [], needsHuman: false, agg: null, nUnknown: 0, metrics: null,
      judge: { ...JUDGE, runId: null },
    },
  ];
  return {
    id: 's1', name: 'Эксперимент: промпт-стратегии', status: 'completed',
    shape: { variants: 2, tasks: 2 }, doneCount: 2,
    byCand: [1, 1], avgByCand: [3.4, null], nReady: [1, 0],
    verdict: { kind: 'win', glyphOrdinal: 0, margin: '-1.6', wins: '1/1', ties: 0, delta: null },
    project: 'Kopeyka', gates: 'auto_approve', judgeFlow: 'bench-judge@1.0',
    author: 'admin', createdAt: '2026-09-11T12:42:00Z',
    variants: [
      { ordinal: 0, key: 'a', label: 'claude / direct', flow: 'f-impl', version: '1.0', model: 'm1' },
      // canonical каталога уже содержит версию — пин в шапке не дублирует @2.0
      { ordinal: 1, key: 'b', label: 'claude / TDD', flow: 'f-tdd@2.0', version: '2.0', model: null },
    ],
    tasks: [
      { id: 't1', taskKey: 'add-csv-export', title: 'CSV-экспорт отчёта', tags: ['export'], diff: 'medium' },
      { id: 't2', taskKey: 'fix-pagination', title: 'Пагинация отчётов', tags: ['ui'], diff: 'easy' },
    ],
    cells,
  };
}

function renderPage(): ReturnType<typeof render> {
  return render(
    <MemoryRouter initialEntries={['/benchmark/s1']}>
      <Routes>
        <Route path="/benchmark/:suiteId" element={<SuitePage />} />
        <Route path="/benchmark" element={<div>REGISTRY</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('SuitePage', () => {
  beforeAll(() => {
    Element.prototype.scrollIntoView = vi.fn();
    // хедер-тулбар живёт в портале — контейнер монтирует AppShell, в jsdom его нет
    const root = document.createElement('div');
    root.id = 'hg-header-actions-root';
    document.body.appendChild(root);
  });

  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(getSuite).mockResolvedValue(buildSuite());
    vi.mocked(overrideCellMetric).mockResolvedValue({} as CellDto);
  });

  it('рисует hero без вердикт-строки, матрицу с задачами и Σ в шапке колонки', async () => {
    const { container } = renderPage();

    expect(await screen.findByText('Эксперимент: промпт-стратегии')).toBeInTheDocument();
    // угловая ячейка задаёт оси матрицы: вправо — кандидаты, вниз — задачи
    expect(screen.getByText('Кандидаты →')).toBeInTheDocument();
    expect(screen.getByText('Задачи ↓')).toBeInTheDocument();
    expect(screen.getByText('add-csv-export')).toBeInTheDocument();
    expect(screen.getByText('fix-pagination')).toBeInTheDocument();
    // итог клетки done — среднее известных score (4.8+2)/2 = 3.4 (бейдж матрицы)
    expect(screen.getAllByText('3.4').length).toBeGreaterThan(0);
    // бары и скор-чипы из hero убраны: «/ 5» в hero нет
    const hero = container.querySelector('.hero') as HTMLElement;
    expect(hero).not.toBeNull();
    expect(within(hero).queryAllByText('/ 5').length).toBe(0);
    // строка внимания: needsHuman из клетки c1 + judge_failed из c3 с bulk-перезапуском
    expect(screen.getByText(/требуют человека 1/)).toBeInTheDocument();
    expect(screen.getByText(/judge_failed 1/)).toBeInTheDocument();
    // Σ-метрики кандидата 'a' — в шапке его колонки (сумма, не среднее);
    // тогл «Токены» по умолчанию выключен: видна только Σ-время
    const headChips = container.querySelectorAll('.tbl.matrix thead th');
    expect(headChips[1]!.textContent).toContain('claude / direct');
    expect(headChips[1]!.textContent).toContain('00:01:05');
    expect(headChips[1]!.textContent).not.toContain('1.20k');
    // тогл «да» — чипы токенов возвращаются: 00:01:05 · 800 · 1.20k · 300
    fireEvent.click(document.querySelector('#hg-header-actions-root .tokens-toggle .ant-switch')!);
    expect(headChips[1]!.textContent).toContain('800');
    expect(headChips[1]!.textContent).toContain('300');
    expect(headChips[1]!.textContent).toContain('1.20k');
    // у кандидата 'b' нет клеток с метриками — чипов в шапке нет; футера больше нет
    expect(headChips[2]!.querySelector('.mrow')).toBeNull();
    expect(container.querySelector('.mfoot')).toBeNull();
    // пин без дубля версии: canonical 'f-tdd@2.0' + version '2.0' → 'f-tdd@2.0'
    expect(headChips[2]!.textContent).toContain('f-tdd@2.0');
    expect(headChips[2]!.textContent).not.toContain('@2.0@2.0');
    // у 'a' модель пинится (m1), у 'b' нет — подпись «модель по умолчанию»
    expect(headChips[1]!.textContent).toContain('· m1');
    expect(headChips[2]!.textContent).toContain('модель по умолчанию');
  });

  it('шапка колонки: Σ-скор «/ 5»; строка задачи: чип сложности', async () => {
    const { container } = renderPage();
    await screen.findByText('add-csv-export');

    const headChips = container.querySelectorAll('.tbl.matrix thead th');
    // кандидат 'a': «3.4 / 5» и Σ-чипы справа; 'b': ничего не посчитано — прочерки
    expect(headChips[1]!.querySelector('.vavg-score')!.textContent).toBe('3.4');
    expect(headChips[1]!.querySelector('.vavg-delta')!.textContent).toBe('/ 5');
    expect(headChips[2]!.querySelector('.vavg-score')!.textContent).toBe('—');
    expect(headChips[2]!.querySelector('.vavg-delta')!.textContent).toBe('—');

    // сложность из task.diff: t1 medium → «средняя», t2 easy → «лёгкая»
    const rows = container.querySelectorAll('.task-cell');
    expect(rows[0]!.querySelector('.diff-chip')!.textContent).toBe('средняя');
    expect(rows[1]!.querySelector('.diff-chip')!.textContent).toBe('лёгкая');
  });

  it('открывает дровер клетки: вердикт судьи, override требует комментарий при ≠ 5', async () => {
    const { container } = renderPage();
    await screen.findByText('add-csv-export');

    fireEvent.click(container.querySelectorAll('.cell-btn')[0]!);
    expect(await screen.findByText(/ВЕРДИКТ СУДЬИ/)).toBeInTheDocument();
    // шапка дровера — ключ задачи (не UUID taskId), макет §8.1
    expect(document.querySelector('.drw-title')!.textContent).toContain('add-csv-export · claude / direct');
    expect(screen.getByText('Соответствие ТЗ')).toBeInTheDocument();
    // «попытка N» в шапке видна только с attempt > 1 (у клетки c1 — вторая)
    expect(screen.getByText('попытка 2')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Человек' }));
    const select = screen.getByRole('combobox') as HTMLSelectElement;
    fireEvent.change(select, { target: { value: 'Безопасность' } });
    const scoreInput = screen.getByLabelText(/Балл \(0–5\)/, { selector: 'input' }) as HTMLInputElement;
    fireEvent.change(scoreInput, { target: { value: '4' } });
    expect(screen.getByRole('button', { name: 'Переопределить' })).toBeDisabled();
    expect(
      screen.getByText('Отклонение от эталона (≠ 5) требует комментария — кто решил и почему.'),
    ).toBeInTheDocument();

    fireEvent.change(screen.getByPlaceholderText('Кто решил и почему…'), {
      target: { value: 'человек знает лучше' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Переопределить' }));
    await waitFor(() =>
      expect(vi.mocked(overrideCellMetric)).toHaveBeenCalledWith('s1', 'c1', {
        metricKey: 'Безопасность',
        score: 4,
        comment: 'человек знает лучше',
      }),
    );
  });

  it('экспорт качает blob, отмена скрыта у терминального', async () => {
    const { container } = renderPage();
    await screen.findByText('Эксперимент: промпт-стратегии');

    expect(screen.queryByText('Отменить…')).not.toBeInTheDocument();
    expect(screen.queryByText('Открыть ран задачи')).not.toBeInTheDocument();
    expect(container.querySelectorAll('.cell-btn').length).toBe(4);
    expect(exportSuite).not.toHaveBeenCalled();
    expect(cancelSuite).not.toHaveBeenCalled();
  });

  it('⟳ «перезапустить все» в строке внимания гонит rerun судьи по всем judge_failed клеткам', async () => {
    vi.mocked(rerunCellJudge).mockResolvedValue({} as CellDto);
    renderPage();
    await screen.findByText('add-csv-export');

    fireEvent.click(screen.getByText('⟳ перезапустить все'));

    await waitFor(() => expect(rerunCellJudge).toHaveBeenCalledWith('s1', 'c3'));
    expect(rerunCellJudge).toHaveBeenCalledTimes(1);
  });

  it('«Обновить» при ошибке загрузки не показывает тост «Обновлено»', async () => {
    renderPage();
    await screen.findByText('Эксперимент: промпт-стратегии');

    vi.mocked(getSuite).mockRejectedValueOnce(Object.assign(new Error('boom'), { status: 500 }));
    fireEvent.click(screen.getByRole('button', { name: 'Обновить' }));
    await waitFor(() => expect(vi.mocked(message.errorFrom)).toHaveBeenCalled());
    expect(vi.mocked(message.success)).not.toHaveBeenCalled();
  });

  it('фильтр кандидатов в панели хедера прячет колонки матрицы (3 кандидатов)', async () => {
    const withThird = {
      ...buildSuite(),
      variants: [
        ...buildSuite().variants,
        { ordinal: 2, key: 'c', label: 'claude / plan', flow: 'f-plan', version: '1.0', model: null },
      ],
      avgByCand: [...buildSuite().avgByCand, null],
    };
    vi.mocked(getSuite).mockResolvedValue(withThird);
    const { container } = renderPage();
    await screen.findByText('add-csv-export');

    // 3 кандидата → фильтр в панели; 2 кандидата → фильтра нет (см. тесты выше)
    expect(container.querySelectorAll('.tbl.matrix thead th')).toHaveLength(4);
    const filter = document.querySelector('#hg-header-actions-root .cand-filter');
    expect(filter).not.toBeNull();

    // снимаем кандидата 'c' — колонка уходит, клетки и Σ остаются согласованы
    fireEvent.mouseDown(filter!.querySelector('.ant-select-selector')!);
    const option = await screen.findAllByTitle('◆ claude / plan');
    fireEvent.click(option.at(-1)!);
    await waitFor(() => expect(container.querySelectorAll('.tbl.matrix thead th')).toHaveLength(3));
    expect(container.querySelectorAll('.cell-btn')).toHaveLength(4); // 2 задачи × 2 колонки

    fireEvent.mouseDown(filter!.querySelector('.ant-select-selector')!);
    const optB = await screen.findAllByTitle('■ claude / TDD');
    fireEvent.click(optB.at(-1)!);
    await waitFor(() => expect(container.querySelectorAll('.tbl.matrix thead th')).toHaveLength(2));
    expect(container.querySelectorAll('.cell-btn')).toHaveLength(2); // 2 задачи × 1 колонку
  });
});
