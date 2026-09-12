/**
 * Смоук CellDrawer: id строк судьи строятся по индексу (axr-{i}), а не slug(key)
 * — ключи «Скорость» и «Скорость!» совпадают после slug и раньше давали дубли
 * id; клик по квадрату AxStrip подсвечивает свою строку. Второй сценарий —
 * блок «почему проиграл» против победителя строки.
 */

import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import type { CellDto, SuiteDetails } from '../../model/types';
import { CellDrawer } from './CellDrawer';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('@shared/index', () => ({
  useAuth: () => ({ user: { username: 'admin' } }),
}));

const SUITE: SuiteDetails = {
  id: 's1', name: 's', status: 'running',
  shape: { variants: 1, tasks: 1 }, doneCount: 0,
  byCand: [0], avgByCand: [null], nReady: [0],
  verdict: null, project: 'p', gates: 'auto_approve', judgeFlow: 'bench-judge@1.0',
  author: 'admin', createdAt: '2026-09-11T12:42:00Z',
  variants: [{ ordinal: 0, key: 'a', label: 'claude / direct', flow: 'f-impl', version: '1.0', model: null }],
  tasks: [{ id: 't1', taskKey: 'add-csv-export', title: 'CSV', tags: [], diff: 'easy' }],
  cells: [],
};

const CELL: CellDto = {
  id: 'c1', taskId: 't1', variantKey: 'a', attempt: 1, status: 'done',
  errorCode: null, note: null, runId: 'r1',
  judgeOut: [
    { key: 'Скорость', score: 5, comment: 'ок' },
    { key: 'Скорость!', score: 3, comment: null },
  ],
  needsHuman: false, agg: 4, nUnknown: 0,
  metrics: { tokIn: 1200, tokOut: 800, tokCached: 0, durationMs: 60000 },
  judge: { flow: 'bench-judge@1.0', runId: 'jr1', cacheHit: false, failed: false, tokens: 11 },
};

function renderDrawer(): ReturnType<typeof render> {
  return render(
    <MemoryRouter>
      <CellDrawer
        suite={SUITE}
        cell={CELL}
        winnerColor={null}
        onClose={vi.fn()}
        onOverride={vi.fn(() => Promise.resolve(null))}
        onRerun={vi.fn(() => Promise.resolve())}
        onRerunJudge={vi.fn(() => Promise.resolve())}
      />
    </MemoryRouter>,
  );
}

describe('CellDrawer', () => {
  beforeAll(() => {
    Element.prototype.scrollIntoView = vi.fn();
    // двойной rAF в onSquareClick — выполняем синхронно
    window.requestAnimationFrame = (cb: FrameRequestCallback) => {
      cb(0);
      return 0;
    };
  });

  it('slug-коллизии ключей не дают дублей id; клик по квадрату подсвечивает свою строку', async () => {
    renderDrawer();
    expect(await screen.findByText('Скорость!')).toBeInTheDocument();

    // дровер рисуется в портал document.body — селекторы через document
    const rows = document.querySelectorAll('.axis-tbl tbody tr');
    expect(rows[0]!.id).toBe('axr-0');
    expect(rows[1]!.id).toBe('axr-1');
    expect(rows[0]!.id).not.toBe(rows[1]!.id);

    const squares = document.querySelectorAll('.axm');
    expect(squares.length).toBe(2);
    fireEvent.click(squares[1]!);

    expect(document.getElementById('axr-1')!.classList.contains('flash')).toBe(true);
    expect(document.getElementById('axr-0')!.classList.contains('flash')).toBe(false);
  });

  it('«почему проиграл»: одноимённые метрики против победителя строки; у победителя блока нет', async () => {
    const WINNER: CellDto = {
      ...CELL, id: 'cw', variantKey: 'a', agg: 4.5,
      judgeOut: [
        { key: 'Тесты', score: 5, comment: 'ок' },
        { key: 'Стиль', score: 4, comment: null },
      ],
    };
    const LOSER: CellDto = {
      ...CELL, id: 'cl', variantKey: 'b', agg: 3,
      judgeOut: [
        { key: 'Тесты', score: 2, comment: null },
        { key: 'Стиль', score: 4, comment: null },
      ],
    };
    const suite: SuiteDetails = {
      ...SUITE,
      shape: { variants: 2, tasks: 1 },
      byCand: [1, 1],
      variants: [
        { ordinal: 0, key: 'a', label: 'claude / direct', flow: 'f-impl', version: '1.0', model: null },
        { ordinal: 1, key: 'b', label: 'claude / TDD', flow: 'f-tdd', version: '1.0', model: null },
      ],
      cells: [WINNER, LOSER],
    };
    const props = {
      suite,
      winnerColor: null,
      onClose: vi.fn(),
      onOverride: vi.fn(() => Promise.resolve(null)),
      onRerun: vi.fn(() => Promise.resolve()),
      onRerunJudge: vi.fn(() => Promise.resolve()),
    };

    const { unmount } = render(
      <MemoryRouter>
        <CellDrawer {...props} cell={LOSER} />
      </MemoryRouter>,
    );
    expect(await screen.findByText('Почему проиграл')).toBeInTheDocument();
    expect(screen.getByText('одноимённые метрики против победителя строки — claude / direct')).toBeInTheDocument();
    // сильнейший провал — первым; сойденные метрики без расхождения остаются
    expect(screen.getByText('Тесты: 2 vs 5 (−3)')).toBeInTheDocument();
    expect(screen.getByText('Стиль: 4 vs 4 (0)')).toBeInTheDocument();

    unmount();
    render(
      <MemoryRouter>
        <CellDrawer {...props} cell={WINNER} />
      </MemoryRouter>,
    );
    expect(await screen.findByText(/ВЕРДИКТ СУДЬИ/)).toBeInTheDocument();
    expect(screen.queryByText('Почему проиграл')).not.toBeInTheDocument();
  });
});
