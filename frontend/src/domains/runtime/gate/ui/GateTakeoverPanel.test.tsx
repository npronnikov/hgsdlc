import { afterEach, describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { i18n } from '@shared/i18n/index';
import { GateTakeoverPanel, GateTakeoverEmptyDiff } from './GateTakeoverPanel';
import { TAKEOVER_PANEL_CONFIG } from '../model/gateUtils';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';

const base = {
  panelConfig: TAKEOVER_PANEL_CONFIG.start,
  payload: { takeover_mode: 'local' } as Record<string, unknown>,
  takeoverReview: { baseHeadSha: '', headSha: '' },
  comment: '', onCommentChange: vi.fn(),
  expectedRemoteHeadSha: '', onExpectedRemoteHeadShaChange: vi.fn(),
  submitting: null, onClose: vi.fn(), onSubmit: vi.fn(),
  takeoverMode: 'local',
  getContainer: document.body as unknown as false | HTMLElement,
};

afterEach(async () => {
  await i18n.changeLanguage('en');
});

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
  it('hides a body-mounted takeover drawer and keeps its owned comment on access restore', () => {
    const onSubmit = vi.fn();
    const props = { ...base, comment: 'Unsaved takeover comment', onSubmit };
    const { rerender } = render(<PermissionVisibilityContext.Provider value><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    const dialog = screen.getByRole('dialog');
    const start = screen.getByRole('button', { name: /Start takeover/i });
    rerender(<PermissionVisibilityContext.Provider value={false}><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    expect(dialog).not.toBeVisible();
    fireEvent.click(start);
    expect(onSubmit).not.toHaveBeenCalled();
    rerender(<PermissionVisibilityContext.Provider value><GateTakeoverPanel {...props} /></PermissionVisibilityContext.Provider>);
    expect(screen.getByRole('textbox', { name: 'Comment' })).toHaveValue('Unsaved takeover comment');
  });
  it('start-режим показывает Start takeover и зовёт onSubmit', async () => {
    const onSubmit = vi.fn().mockResolvedValue(true);
    render(<GateTakeoverPanel {...base} onSubmit={onSubmit} />);
    fireEvent.click(screen.getByRole('button', { name: /Start takeover/i }));
    await Promise.resolve();
    expect(onSubmit).toHaveBeenCalled();
  });

  it('gives the SHA input and comment textarea programmatic accessible names', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
      />,
    );

    expect(
      screen.getByRole('textbox', { name: 'Expected remote HEAD SHA' }),
    ).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Comment' })).toBeInTheDocument();
  });

  it('approve-and-continue показывает approval outcome до завершения takeover', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
      />,
    );
    expect(screen.getByText('End takeover and approve')).toBeInTheDocument();
    expect(
      screen.getByText(
        'Import the latest takeover changes and approve this gate. An approval commit will be created.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Flow will continue')).toHaveClass('ant-tag-success');
    expect(screen.getByRole('button', { name: 'End and approve' })).toBeInTheDocument();
  });

  it('return-to-gate показывает open-gate outcome до завершения takeover', () => {
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueReturn}
      />,
    );
    expect(screen.getByText('End takeover without approval')).toBeInTheDocument();
    expect(
      screen.getByText(
        'Import the latest takeover changes for review. The changes will remain unapproved.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Gate will remain open')).toHaveClass('ant-tag-warning');
    expect(screen.getByText('No approval commit will be created.')).toHaveClass(
      'human-gate-drawer-alert',
      'is-warning',
    );
    expect(screen.getByRole('button', { name: 'Return to review' })).toBeInTheDocument();
  });

  it('long takeover branch is truncated without widening the drawer', () => {
    const branch = 'takeover/feature-with-a-very-long-name-that-must-not-expand-the-drawer';
    render(
      <GateTakeoverPanel
        {...base}
        payload={{ takeover_mode: 'local', takeover_branch: branch }}
      />,
    );

    expect(screen.getByText(branch)).toHaveAttribute('title', branch);
    expect(screen.getByText(branch)).toHaveStyle({
      maxWidth: '100%',
      overflow: 'hidden',
      textOverflow: 'ellipsis',
    });
  });

  it('return-to-gate uses concise Russian gate glossary copy', async () => {
    await i18n.changeLanguage('ru');
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueReturn}
      />,
    );

    expect(
      screen.getByText('Изменения из перехвата будут импортированы и останутся без одобрения.'),
    ).toBeInTheDocument();
    expect(screen.getByText('Гейт останется открытым')).toBeInTheDocument();
    expect(screen.getByText('Коммит одобрения не будет создан.')).toBeInTheDocument();
  });

  it('approve-and-continue uses concise Russian flow glossary copy', async () => {
    await i18n.changeLanguage('ru');
    render(
      <GateTakeoverPanel
        {...base}
        panelConfig={TAKEOVER_PANEL_CONFIG.continueApprove}
      />,
    );

    expect(
      screen.getByText(
        'Изменения из перехвата будут импортированы и одобрены. Будет создан коммит одобрения.',
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('Сценарий продолжится')).toBeInTheDocument();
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
