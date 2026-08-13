import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { NodeDetailPanel } from './NodeDetailPanel';

const mocks = vi.hoisted(() => ({
  messageSuccess: vi.fn(),
  messageErrorFrom: vi.fn(),
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: {
      ...actual.message,
      success: mocks.messageSuccess,
      errorFrom: mocks.messageErrorFrom,
    },
    useRunHooksPolling: () => ({ inboundHooks: [], outboundRecords: [], loading: false }),
    useThemeMode: () => ({ mode: 'light', isDark: false, setMode: vi.fn(), toggleMode: vi.fn() }),
  };
});

describe('NodeDetailPanel user request copy', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('falls back to execCommand when Clipboard API is unavailable', async () => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    const execCommand = vi.fn().mockReturnValue(true);
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });

    render(
      <NodeDetailPanel
        nodeModel={null}
        runId="run-1"
        run={{
          status: 'running',
          feature_request: 'Ship the fallback copy path',
        }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Copy full user request' }));

    await waitFor(
      () => expect(mocks.messageSuccess).toHaveBeenCalledWith('User request copied'),
      { timeout: 500 },
    );
    expect(execCommand).toHaveBeenCalledWith('copy');
    expect(mocks.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('errors when neither Clipboard API nor execCommand can copy', async () => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    const execCommand = vi.fn().mockReturnValue(false);
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });

    render(
      <NodeDetailPanel
        nodeModel={null}
        runId="run-1"
        run={{
          status: 'running',
          feature_request: 'Ship the fallback copy path',
        }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Copy full user request' }));

    await waitFor(
      () => expect(mocks.messageErrorFrom).toHaveBeenCalledWith(
        expect.objectContaining({ message: 'Clipboard API is unavailable' }),
        'Failed to copy user request',
      ),
      { timeout: 500 },
    );
    expect(mocks.messageSuccess).not.toHaveBeenCalled();
  });
});
