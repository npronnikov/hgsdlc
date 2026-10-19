import { StrictMode } from 'react';
import { Modal } from 'antd';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { PermissionModalProvider, usePermissionModal } from './PermissionModal';
afterEach(() => Modal.destroyAll());

it('opens the first authorized confirmation after StrictMode effect replay', async () => {
  function Consumer() { const modal = usePermissionModal(); return <button onClick={() => modal.confirm({ title: 'Confirm first action' })}>Open first</button>; }
  render(<StrictMode><PermissionModalProvider><Consumer /></PermissionModalProvider></StrictMode>);
  fireEvent.click(screen.getByRole('button', { name: 'Open first' }));
  expect(await screen.findByRole('dialog')).toHaveTextContent('Confirm first action');
});

it.each(['automatic', 'explicit'] as const)('dismisses a denied %s-close static fallback without invoking its action', async (closeMode) => {
  const action = vi.fn();
  function Consumer({ allowed }: { allowed: boolean }) {
    const modal = usePermissionModal(allowed);
    const onOk = closeMode === 'explicit' ? (close: () => void) => { action(); close(); } : () => { action(); };
    return <button onClick={() => modal.confirm({ title: 'Fallback confirmation', okText: 'Fallback action', onOk })}>Open fallback</button>;
  }
  const { rerender } = render(<Consumer allowed />);
  fireEvent.click(screen.getByRole('button', { name: 'Open fallback' }));
  await screen.findByRole('dialog');
  rerender(<Consumer allowed={false} />);
  fireEvent.click(screen.getByRole('button', { name: 'Fallback action' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(action).not.toHaveBeenCalled();
});

it.each(['close button', 'Escape'] as const)('safely closes a denied scoped confirmation through %s without invoking cancel', async (closeAction) => {
  const cancel = vi.fn();
  function Consumer({ allowed }: { allowed: boolean }) {
    const modal = usePermissionModal(allowed);
    const onCancel = closeAction === 'Escape' ? (close: () => void) => { cancel(); close(); } : () => { cancel(); };
    return <button onClick={() => modal.confirm({ title: 'Closable guarded action', closable: true, keyboard: true, onCancel })}>Open closable</button>;
  }
  const { rerender } = render(<PermissionModalProvider><Consumer allowed /></PermissionModalProvider>);
  fireEvent.click(screen.getByRole('button', { name: 'Open closable' }));
  const dialog = await screen.findByRole('dialog');
  rerender(<PermissionModalProvider><Consumer allowed={false} /></PermissionModalProvider>);
  if (closeAction === 'close button') fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  else fireEvent.keyDown(dialog.closest('.ant-modal-wrap')!, { key: 'Escape', keyCode: 27 });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(cancel).not.toHaveBeenCalled();
});

it('preserves an explicit close callback and checks current allowed state before invoking a retained action', async () => {
  const action = vi.fn();
  function Consumer({ allowed }: { allowed: boolean }) {
    const modal = usePermissionModal(allowed);
    return <button onClick={() => modal.confirm({ title: 'Confirm guarded action', okText: 'Perform action', onOk: (close: () => void) => { action(); close(); } })}>Open action</button>;
  }
  const { rerender } = render(<PermissionModalProvider><Consumer allowed /></PermissionModalProvider>);
  fireEvent.click(screen.getByRole('button', { name: 'Open action' }));
  await screen.findByRole('dialog');
  rerender(<PermissionModalProvider><Consumer allowed={false} /></PermissionModalProvider>);
  fireEvent.click(screen.getByRole('button', { name: 'Perform action' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Perform action' })).not.toHaveAttribute('disabled'));
  expect(action).not.toHaveBeenCalled();
  rerender(<PermissionModalProvider><Consumer allowed /></PermissionModalProvider>);
  fireEvent.click(screen.getByRole('button', { name: 'Perform action' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(action).toHaveBeenCalledOnce();
});
