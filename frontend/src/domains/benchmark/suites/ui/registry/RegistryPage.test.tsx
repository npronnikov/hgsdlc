/**
 * RegistryPage: «Обновить» показывает тост «Обновлено» только когда reload
 * действительно прошёл (находка #20 — reload глотает ошибки и возвращает false);
 * редизайн реестра — KPI-плитки, поиск, клик по строке, muted.
 */

import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { message } from 'antd';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSuites } from '../../hooks/useSuites';
import type { SuiteRow } from '../../model/types';
import { RegistryPage } from './RegistryPage';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>();
  return { ...actual, message: { success: vi.fn(), errorFrom: vi.fn(), info: vi.fn() } };
});

vi.mock('@shared/index', () => ({
  formatDate: (v: string) => String(v),
}));

vi.mock('../../hooks/useSuites', () => ({ useSuites: vi.fn() }));

const reload = vi.fn();

function makeSuite(partial: Partial<SuiteRow> & Pick<SuiteRow, 'id' | 'name' | 'status'>): SuiteRow {
  return {
    shape: { variants: 2, tasks: 2 },
    doneCount: 4,
    byCand: [2, 2],
    avgByCand: [4.8, 3.2],
    nReady: [2, 2],
    verdict: null,
    project: 'Kopeyka',
    gates: 'auto_approve',
    judgeFlow: 'bench-ai-judge@0.1',
    author: 'admin',
    createdAt: '2026-09-11T20:00:00Z',
    ...partial,
  };
}

const FIXTURES: SuiteRow[] = [
  makeSuite({
    id: 'id-live',
    name: 'Живой прогон',
    status: 'running',
    doneCount: 1,
    byCand: [1, 0],
    avgByCand: [4.5, null],
    nReady: [1, 0],
    createdAt: '2026-09-12T10:00:00Z',
  }),
  makeSuite({
    id: 'id-win',
    name: 'Прогон с победителем',
    status: 'completed',
    verdict: { kind: 'win', glyphOrdinal: 0, margin: '−0.2', wins: '8/12', ties: 2, delta: null },
  }),
  makeSuite({
    id: 'id-tie',
    name: 'Полная ничья',
    status: 'completed',
    avgByCand: [4.2, 4.2],
    verdict: { kind: 'tie', glyphOrdinal: null, margin: null, wins: null, ties: null, delta: '0.0' },
  }),
  makeSuite({
    id: 'id-fail',
    name: 'Провальный прогон',
    status: 'failed',
    verdict: { kind: 'none', glyphOrdinal: null, margin: null, wins: null, ties: null, delta: null },
    project: null,
  }),
];

function renderPage(suites: SuiteRow[] = []): ReturnType<typeof render> {
  vi.mocked(useSuites).mockReturnValue({
    suites,
    projects: [],
    loading: false,
    loadFailed: false,
    filters: { status: null, projectId: null },
    applyFilters: vi.fn(),
    reload,
  });
  return render(
    <MemoryRouter initialEntries={['/benchmark']}>
      <Routes>
        <Route path="/benchmark" element={<RegistryPage />} />
        <Route path="/benchmark/:suiteId" element={<div>DETAIL</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function kpiValue(label: string): string {
  const card = screen.getByText(label).closest('.bench-summary-card');
  expect(card).toBeTruthy();
  return within(card as HTMLElement).getByText(/^\d+$/).textContent ?? '';
}

describe('RegistryPage', () => {
  beforeAll(() => {
    // хедер-тулбар живёт в портале — контейнер монтирует AppShell, в jsdom его нет
    const root = document.createElement('div');
    root.id = 'hg-header-actions-root';
    document.body.appendChild(root);
  });

  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(useSuites).mockReturnValue({
      suites: [],
      projects: [],
      loading: false,
      loadFailed: false,
      filters: { status: null, projectId: null },
      applyFilters: vi.fn(),
      reload,
    });
  });

  it('тост «Обновлено» только при успешном reload', async () => {
    renderPage();

    reload.mockResolvedValueOnce(false);
    fireEvent.click(screen.getByRole('button', { name: /Обновить/ }));
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
    expect(vi.mocked(message.success)).not.toHaveBeenCalled();

    reload.mockResolvedValueOnce(true);
    fireEvent.click(screen.getByRole('button', { name: /Обновить/ }));
    await waitFor(() =>
      expect(vi.mocked(message.success)).toHaveBeenCalledWith('Обновлено'),
    );
  });

  it('KPI-плитки считают сьюты из ответа', () => {
    renderPage(FIXTURES);

    expect(kpiValue('Всего бенчмарков')).toBe('4');
    expect(kpiValue('Идут сейчас')).toBe('1');
    expect(kpiValue('Завершены')).toBe('2');
    expect(kpiValue('Провалены')).toBe('1');
  });

  it('клик по строке открывает сюит', () => {
    renderPage(FIXTURES);

    const row = screen.getByText('Прогон с победителем').closest('tr');
    expect(row).toBeTruthy();
    fireEvent.click(row as HTMLElement);
    expect(screen.getByText('DETAIL')).toBeTruthy();
  });

  it('провальный сюит приглушён (tr.muted)', () => {
    renderPage(FIXTURES);

    const row = screen.getByText('Провальный прогон').closest('tr');
    expect(row?.className).toContain('muted');
  });

  it('поиск с дебаунсом сужает таблицу', async () => {
    renderPage(FIXTURES);

    const input = screen.getByPlaceholderText('Поиск по названию, автору, проекту');
    fireEvent.change(input, { target: { value: 'ничья' } });

    await waitFor(() => {
      expect(screen.queryByText('Прогон с победителем')).toBeNull();
      expect(screen.getByText('Полная ничья')).toBeTruthy();
    });
  });

  it('первый запуск без данных — empty с CTA, фильтр-промах — Empty', async () => {
    const { unmount } = renderPage([]);
    expect(screen.getByText('Бенчмарков пока нет')).toBeTruthy();
    unmount();

    renderPage(FIXTURES);
    fireEvent.change(screen.getByPlaceholderText('Поиск по названию, автору, проекту'), {
      target: { value: 'нет такого' },
    });
    await waitFor(() => expect(screen.getByText('Под фильтры ничего не подошло')).toBeTruthy());
  });
});
