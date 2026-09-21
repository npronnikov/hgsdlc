import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NodeLogJumpControl } from './NodeLogJumpControl';

const label = 'Jump to end of log';
const props = { visible: true, scrollbarWidth: 14, label, onJump: vi.fn(), onFocusEditor: vi.fn() };
const button = () => screen.getByRole('button', { name: label });
const advance = async (ms: number) => { await act(async () => { await vi.advanceTimersByTimeAsync(ms); }); };

beforeEach(() => { vi.useFakeTimers(); vi.clearAllMocks(); });
afterEach(() => { vi.clearAllTimers(); vi.useRealTimers(); });

describe('NodeLogJumpControl', () => {
  it('waits two seconds and restarts the delay after leaving', async () => {
    render(<NodeLogJumpControl {...props} />);
    fireEvent.mouseEnter(button());
    await advance(1999);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(button());
    await advance(2000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseEnter(button());
    await advance(1999);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    await advance(1);
    expect(screen.getByRole('tooltip')).toHaveTextContent(label);
  });

  it('retains the element but excludes hidden controls from interaction and restores editor focus', () => {
    const view = render(<NodeLogJumpControl {...props} />);
    const target = button();
    target.focus();
    expect(target.tabIndex).toBe(0);
    view.rerender(<NodeLogJumpControl {...props} visible={false} />);
    expect(target).toBeInTheDocument();
    expect(target).toHaveAttribute('aria-hidden', 'true');
    expect(target).toHaveAttribute('aria-disabled', 'true');
    expect(target.tabIndex).toBe(-1);
    fireEvent.click(target);
    expect(props.onJump).not.toHaveBeenCalled();
    expect(props.onFocusEditor).toHaveBeenCalledOnce();
    view.rerender(<NodeLogJumpControl {...props} />);
    expect(button()).toBe(target);
    fireEvent.click(target);
    expect(props.onJump).toHaveBeenCalledOnce();
  });

  it.each(['hide', 'identity', 'unmount', 'activation'] as const)('cancels pending hover on %s', async boundary => {
    const view = render(<NodeLogJumpControl key="log-1" {...props} />);
    fireEvent.mouseEnter(button());
    await advance(1500);
    if (boundary === 'hide') {
      view.rerender(<NodeLogJumpControl key="log-1" {...props} visible={false} />);
      view.rerender(<NodeLogJumpControl key="log-1" {...props} />);
    } else if (boundary === 'identity') {
      view.rerender(<NodeLogJumpControl key="log-2" {...props} />);
    } else if (boundary === 'unmount') view.unmount();
    else fireEvent.click(button());
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    expect(props.onFocusEditor).not.toHaveBeenCalled();
  });

  it('keeps an open tooltip hoverable and Escape dismisses it until a new hover', async () => {
    render(<NodeLogJumpControl {...props} />);
    fireEvent.mouseEnter(button());
    await advance(2200);
    const tooltip = screen.getByRole('tooltip');
    fireEvent.mouseLeave(button());
    fireEvent.mouseEnter(tooltip);
    await advance(300);
    expect(screen.getByRole('tooltip')).toBeVisible();
    fireEvent.keyDown(document, { key: 'Escape' });
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(tooltip);
    fireEvent.mouseEnter(button());
    await advance(2200);
    await advance(1100);
    expect(screen.getByRole('tooltip')).toBeVisible();
    fireEvent.keyDown(document, { key: 'Escape' });
    // Escape while still over the button must not rearm a duplicate enter.
    fireEvent.mouseEnter(button());
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(button());
    fireEvent.mouseEnter(button());
    await advance(2200);
    await advance(1100); // Flush the tooltip's post-render alignment/motion work.
    expect(screen.getByRole('tooltip')).toBeVisible();
  });
});
