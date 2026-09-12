/**
 * RegistryPage: «Обновить» показывает тост «Обновлено» только когда reload
 * действительно прошёл (находка #20 — reload глотает ошибки и возвращает false).
 */

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { message } from 'antd';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSuites } from '../../hooks/useSuites';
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

function renderPage(): ReturnType<typeof render> {
  return render(
    <MemoryRouter initialEntries={['/benchmark']}>
      <Routes>
        <Route path="/benchmark" element={<RegistryPage />} />
      </Routes>
    </MemoryRouter>,
  );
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
    fireEvent.click(screen.getByRole('button', { name: 'Обновить' }));
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
    expect(vi.mocked(message.success)).not.toHaveBeenCalled();

    reload.mockResolvedValueOnce(true);
    fireEvent.click(screen.getByRole('button', { name: 'Обновить' }));
    await waitFor(() =>
      expect(vi.mocked(message.success)).toHaveBeenCalledWith('Обновлено'),
    );
  });
});
