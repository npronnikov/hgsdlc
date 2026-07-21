import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { GateTakeoverPanel, GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { TAKEOVER_PANEL_CONFIG } from '../model/gateUtils';

const base = {
  mode: 'start' as const,
  config: TAKEOVER_PANEL_CONFIG.start,
  payload: { takeover_mode: 'local' } as Record<string, unknown>,
  takeoverReview: { baseHeadSha: '', headSha: '' },
  comment: '', onCommentChange: vi.fn(),
  expectedRemoteHeadSha: '', onExpectedRemoteHeadShaChange: vi.fn(),
  submitting: null, onClose: vi.fn(), onSubmit: vi.fn(),
  takeoverMode: 'local',
  getContainer: document.body as unknown as false | HTMLElement,
};

describe('GateTakeoverEmptyDiff', () => {
  it('показывает кликабельную подсказку про Code-вкладку и зовёт onOpenCodeTab', () => {
    const onOpenCodeTab = vi.fn();
    render(<GateTakeoverEmptyDiff onOpenCodeTab={onOpenCodeTab} takeoverMode="local" />);
    expect(screen.getByText('Diff is empty for now')).toBeInTheDocument();
    const codeLink = screen.getByRole('button', { name: /Code tab/i });
    fireEvent.click(codeLink);
    expect(onOpenCodeTab).toHaveBeenCalledTimes(1);
  });

  it('без onOpenCodeTab не падает (подсказка про Code остаётся текстом)', () => {
    render(<GateTakeoverEmptyDiff takeoverMode="local" />);
    expect(screen.getByText('Diff is empty for now')).toBeInTheDocument();
    expect(screen.getByText(/Code tab/i)).toBeInTheDocument();
  });
});

describe('GateTakeoverPanel', () => {
  it('start-режим показывает Start takeover и зовёт onSubmit', async () => {
    const onSubmit = vi.fn().mockResolvedValue(true);
    render(<GateTakeoverPanel {...base} onSubmit={onSubmit} />);
    fireEvent.click(screen.getByRole('button', { name: /Start takeover/i }));
    await Promise.resolve();
    expect(onSubmit).toHaveBeenCalled();
  });

  it('continue-режим показывает поле expected remote HEAD SHA', () => {
    render(<GateTakeoverPanel {...base} mode="continue" config={TAKEOVER_PANEL_CONFIG.continue} />);
    expect(screen.getByText(/Expected remote HEAD SHA/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /End Takeover/i })).toBeInTheDocument();
  });

  it('start-режим НЕ показывает expected remote HEAD SHA', () => {
    render(<GateTakeoverPanel {...base} />);
    expect(screen.queryByText(/Expected remote HEAD SHA/i)).toBeNull();
  });

  it('показывает текущий takeover mode', () => {
    render(<GateTakeoverPanel {...base} />);
    expect(screen.getAllByText(/Browser Editor/i).some((node) => node.textContent === 'Browser Editor')).toBe(true);
  });

  it('GateTakeoverEmptyDiff рендерит подсказку про Pull Diff', () => {
    render(<GateTakeoverEmptyDiff takeoverMode="ide" />);
    expect(screen.getByText(/Pull Diff/i)).toBeInTheDocument();
  });
});
