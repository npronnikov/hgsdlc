import {
  describe, it, expect, vi, beforeEach, afterEach,
} from 'vitest';
import { render, screen, act } from '@testing-library/react';
import { fireEvent } from '@testing-library/dom';
import { MemoryRouter } from 'react-router-dom';
import { apiRequest } from '../api/request.js';
import Flows from './Flows.jsx';

// Изолируем Flows от auth и сети (vi.mock поднимается vitest-ом выше импортов).
vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
}));
vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));

function renderFlows() {
  // Тулбар с полем поиска рендерится через HeaderActionsPortal в этот корень.
  const root = document.createElement('div');
  root.id = 'hg-header-actions-root';
  document.body.appendChild(root);
  return render(
    <MemoryRouter initialEntries={['/flows?codingAgent=qwen']}>
      <Flows />
    </MemoryRouter>,
  );
}

describe('Flows search race (AbortController)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    apiRequest.mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
    document.body.innerHTML = '';
  });

  it('aborts the in-flight list query when the search term changes', async () => {
    const querySignals = [];
    apiRequest.mockImplementation((path, options) => {
      if (path.startsWith('/settings/runtime')) {
        return Promise.resolve({ coding_agent: 'qwen' });
      }
      if (path.startsWith('/flows/query')) {
        querySignals.push(options?.signal);
        return new Promise(() => {}); // остаётся «в полёте»
      }
      return Promise.resolve({});
    });

    renderFlows();

    // debounce 250ms -> первый запрос списка
    await act(async () => {
      vi.advanceTimersByTime(300);
    });
    expect(querySignals.length).toBeGreaterThanOrEqual(1);
    const firstSignal = querySignals[querySignals.length - 1];
    expect(firstSignal).toBeInstanceOf(AbortSignal);
    expect(firstSignal.aborted).toBe(false);

    // меняем строку поиска -> cleanup эффекта обязан отменить предыдущий запрос
    const input = screen.getByPlaceholderText('Search flows');
    await act(async () => {
      fireEvent.change(input, { target: { value: 'abc' } });
    });
    expect(firstSignal.aborted).toBe(true);

    // новый debounce -> свежий запрос с новым (не отменённым) сигналом
    await act(async () => {
      vi.advanceTimersByTime(300);
    });
    const latestSignal = querySignals[querySignals.length - 1];
    expect(latestSignal).not.toBe(firstSignal);
    expect(latestSignal.aborted).toBe(false);
  });
});
