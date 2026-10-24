// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, expect, it, afterEach, vi } from 'vitest';
import * as model from './roleModel';
import { StrictMode } from 'react';
import { Modal } from 'antd';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { PermissionModalProvider, usePermissionModal } from './PermissionModal';

describe('roleModel.test', () => {
describe('server capabilities', () => {
  it.each([
    ['canCreateProject', 'project_create'], ['canManageUsers', 'users_manage'],
    ['canUseBenchmark', 'benchmark'], ['canEditCatalog', 'catalog_edit'],
    ['canEditProjectSettings', 'project_settings_edit'], ['canEditSettings', 'settings_edit'],
    ['canUseProductLaunch', 'product_launch'], ['canUseRunConsole', 'run_console'],
    ['canUseRunList', 'run_list'], ['canViewCatalog', 'catalog_view'],
    ['canViewPublicationQueue', 'publication_view'], ['canEditMcpSettings', 'mcp_settings_edit'],
    ['canAssignProjectTeam', 'project_team_assign'], ['canViewCrossTeam', 'cross_team_view'],
    ['canDebugFlow', 'flow_debug'],
  ] as const)('%s follows %s independently of roles', (helper, key) => {
    expect(model[helper]({ roles: ['CLIENT_UNKNOWN_ROLE'], permissions: { [key]: true } })).toBe(true);
    expect(model[helper]({ roles: ['ADMIN'], permissions: { [key]: false } })).toBe(false);
    expect(model[helper]({ roles: ['ADMIN'] })).toBe(false);
  });
  it.each([undefined, null, [], 'true', true, 1, {}, { catalog_edit: 'true' }, { catalog_edit: 1 }, { catalog_edit: {} }])('fails closed for malformed metadata %j', (permissions) => {
    expect(model.hasPermission({ roles: ['ADMIN'], permissions }, 'catalog_edit')).toBe(false);
  });
  it('does not grant inherited permission values', () => {
    expect(model.hasPermission({ permissions: Object.create({ catalog_edit: true }) }, 'catalog_edit')).toBe(false);
  });
});
});

describe('PermissionModal.test', () => {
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
});
