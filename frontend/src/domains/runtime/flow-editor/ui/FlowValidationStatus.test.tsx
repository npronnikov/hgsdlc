import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FlowValidationStatus } from './FlowValidationStatus';

const props = { loading: false, checking: false, hasResult: true, error: null,
  problemCount: 0, problemsVisible: false, onToggleProblems: vi.fn(), onRetry: vi.fn() };

describe('FlowValidationStatus', () => {
  beforeEach(() => { vi.useFakeTimers(); vi.clearAllMocks(); });
  afterEach(() => vi.useRealTimers());

  it('keeps one status element and hides the checking indicator for fast requests', async () => {
    const { rerender } = render(<FlowValidationStatus {...props} />);
    const status = screen.getByRole('status');
    expect(status).toHaveTextContent('Checked');
    rerender(<FlowValidationStatus {...props} loading checking />);
    await act(async () => { await vi.advanceTimersByTimeAsync(299); });
    expect(screen.queryByText('Checking…')).not.toBeInTheDocument();
    rerender(<FlowValidationStatus {...props} />);
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    expect(screen.getByRole('status')).toBe(status);
    expect(status).toHaveTextContent('Checked');
  });

  it('shows progress after 300 ms and replaces it with the completed result', async () => {
    const { rerender } = render(<FlowValidationStatus {...props} loading checking />);
    await act(async () => { await vi.advanceTimersByTimeAsync(300); });
    expect(screen.getByRole('status')).toHaveTextContent('Checking…');
    rerender(<FlowValidationStatus {...props} problemCount={3} />);
    expect(screen.getByRole('status')).toHaveTextContent('Errors: 3');
    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    expect(props.onToggleProblems).toHaveBeenCalledOnce();
  });

  it('shows the failure details and retry without adding a banner', () => {
    render(<FlowValidationStatus {...props} error="Network unavailable" />);
    fireEvent.click(screen.getByRole('button', { name: 'Validation unavailable' }));
    expect(screen.getByText('Network unavailable')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(props.onRetry).toHaveBeenCalledOnce();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
