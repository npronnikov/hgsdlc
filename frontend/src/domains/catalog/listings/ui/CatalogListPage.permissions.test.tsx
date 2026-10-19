import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Modal } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { RequirePermission } from '@shared/rbac/guards';
import { CatalogListPage } from './CatalogListPage';

const auth = vi.hoisted(() => ({ token: 'session', user: { username: 'alice', roles: [], permissions: { catalog_view: true, catalog_edit: true } as Record<string, boolean> }, refreshUser: vi.fn() }));
const removeDraft = vi.hoisted(() => vi.fn().mockResolvedValue(true));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => auth }));
vi.mock('../hooks/useCatalogList', () => ({ useCatalogList: () => ({
  items: [{ id: 'draft', name: 'Draft flow', description: '', codingAgent: null, teamCode: null, scope: null, platformCode: null, tags: [], status: 'draft', lifecycleStatus: null, version: '1', canonical: null }],
  loading: false, loadingMore: false, hasMore: false, filters: { search: '', codingAgent: null, scopes: [] }, setFilters: vi.fn(), codingAgents: [], loadMore: vi.fn(), deprecate: vi.fn(), removeDraft,
}) }));
afterEach(() => Modal.destroyAll());
const View = () => <MemoryRouter><RequirePermission permission="catalog_view"><CatalogListPage kind="flows" /></RequirePermission></MemoryRouter>;
beforeEach(() => { auth.user.permissions = { catalog_view: true, catalog_edit: true }; removeDraft.mockClear(); });

it('hides an already opened remove confirmation when page permission is revoked and prevents deletion', async () => {
  const { rerender, container } = render(<View />);
  fireEvent.click(container.querySelector('.resource-card-menu')!);
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Remove' }));
  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(dialog).toBeVisible());
  const confirm = screen.getByRole('button', { name: 'Remove' });
  auth.user.permissions = {};
  rerender(<View />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(confirm);
  await act(async () => {});
  expect(removeDraft).not.toHaveBeenCalled();
  auth.user.permissions = { catalog_view: true, catalog_edit: true };
  rerender(<View />);
  fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
  await waitFor(() => expect(removeDraft).toHaveBeenCalledWith({ id: 'draft', version: '1' }));
});

it('checks current mutation permission in an already opened confirmation callback', async () => {
  const { rerender, container } = render(<View />);
  fireEvent.click(container.querySelector('.resource-card-menu')!);
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Remove' }));
  await screen.findByRole('dialog');
  auth.user.permissions = { catalog_view: true, catalog_edit: false };
  rerender(<View />);
  fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
  await act(async () => {});
  expect(removeDraft).not.toHaveBeenCalled();
});
