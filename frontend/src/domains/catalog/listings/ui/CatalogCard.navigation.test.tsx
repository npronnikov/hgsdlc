import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { CatalogCard } from './CatalogCard';
import type { CatalogItem, CatalogResourceKind } from '../model/types';
const item: CatalogItem = { id: 'resource', name: 'Resource', description: 'Description', codingAgent: null,
  teamCode: null, scope: 'organization', platformCode: null, tags: [], status: 'draft', lifecycleStatus: null, version: '1', canonical: null };
function Location() { const loc = useLocation(); return <output>{loc.pathname}</output>; }
afterEach(() => { cleanup(); vi.restoreAllMocks(); });
it.each<CatalogResourceKind>(['flows', 'skills', 'subagents'])('opens %s card background and provides a real resource link', (kind) => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  const { container } = render(<MemoryRouter><CatalogCard kind={kind} item={item}
    context={{ canManageCatalog: true, onDeprecate: vi.fn(), onRemoveDraft: vi.fn() }} /><Location /></MemoryRouter>);
  expect(screen.getByRole('link', { name: 'Resource' })).toHaveAttribute('href', `/${kind}/resource`);
  fireEvent.click(screen.getByText('Description'), { ctrlKey: true });
  expect(open).toHaveBeenCalledWith(`/${kind}/resource`, '_blank', 'noopener');
  expect(screen.getByRole('status').textContent).toBe('/');
  fireEvent.click(container.querySelector('.resource-card-menu')!, { ctrlKey: true });
  expect(open).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByText('Description'));
  expect(screen.getByRole('status').textContent).toBe(`/${kind}/resource`);
});
