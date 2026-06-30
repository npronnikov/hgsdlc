import {
  describe, it, expect, beforeEach, afterEach, vi,
} from 'vitest';
import { render, screen, act } from '@testing-library/react';
import NodeExecDuration from './NodeExecDuration.jsx';

describe('NodeExecDuration', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    // Зафиксируем «сейчас», чтобы длительность была детерминирована.
    vi.setSystemTime(new Date('2024-01-01T00:00:10Z'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('тикает раз в секунду, пока нода выполняется', async () => {
    const exec = { status: 'running', started_at: '2024-01-01T00:00:00Z', finished_at: null };
    render(<NodeExecDuration exec={exec} />);

    // started 10s назад
    expect(screen.getByText('0:10')).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(1000); // прошла ещё секунда
    });
    expect(screen.getByText('0:11')).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(2000);
    });
    expect(screen.getByText('0:13')).toBeInTheDocument();
  });

  it('НЕ заводит интервал для завершённой ноды (статичное значение)', async () => {
    const setIntervalSpy = vi.spyOn(window, 'setInterval');
    const exec = {
      status: 'succeeded',
      started_at: '2024-01-01T00:00:00Z',
      finished_at: '2024-01-01T00:00:05Z',
    };
    render(<NodeExecDuration exec={exec} />);

    expect(screen.getByText('0:05')).toBeInTheDocument(); // 5s длительность
    expect(setIntervalSpy).not.toHaveBeenCalled();

    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    // Значение не меняется — нет тикера.
    expect(screen.getByText('0:05')).toBeInTheDocument();
    setIntervalSpy.mockRestore();
  });

  it('не тикает для ноды без started_at', () => {
    const setIntervalSpy = vi.spyOn(window, 'setInterval');
    render(<NodeExecDuration exec={{ status: 'running', started_at: null }} />);
    expect(setIntervalSpy).not.toHaveBeenCalled();
    setIntervalSpy.mockRestore();
  });
});
