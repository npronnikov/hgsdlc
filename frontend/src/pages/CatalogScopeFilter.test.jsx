import {
  describe, it, expect, vi, beforeEach, afterEach,
} from 'vitest';
import {
  render, waitFor, within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { apiRequest } from '../api/request.js';
import Flows from './Flows.jsx';
import Skills from './Skills.jsx';
import Subagents from './Subagents.jsx';

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
}));
vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

const pages = [
  { name: 'skills', Component: Skills, route: '/skills', endpoint: '/skills/query' },
  { name: 'flows', Component: Flows, route: '/flows', endpoint: '/flows/query' },
  { name: 'subagents', Component: Subagents, route: '/subagents', endpoint: '/subagents/query' },
];

function catalogQueryCalls(endpoint) {
  return apiRequest.mock.calls
    .map(([path]) => path)
    .filter((path) => path.startsWith(endpoint));
}

function latestCatalogQuery(endpoint) {
  const calls = catalogQueryCalls(endpoint);
  return calls[calls.length - 1];
}

function queryParams(path) {
  return new URLSearchParams(path.split('?')[1] || '');
}

function renderPage(Component, initialEntry) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Component />
    </MemoryRouter>,
  );
}

describe('catalog scope navbar filter', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation((path) => {
      if (path === '/settings/runtime') {
        return Promise.resolve({ coding_agent: null });
      }
      if (path.includes('/query')) {
        return Promise.resolve({ items: [], next_cursor: null, has_more: false });
      }
      return Promise.resolve({});
    });
  });

  afterEach(() => {
    document.body.innerHTML = '';
  });

  it.each(pages)('defaults $name to both team and organization scope without status filtering', async ({
    Component,
    route,
    endpoint,
  }) => {
    renderPage(Component, route);

    await waitFor(() => {
      expect(catalogQueryCalls(endpoint).length).toBeGreaterThan(0);
    });

    const toolbar = document.querySelector('.catalog-toolbar');
    expect(within(toolbar).queryByText('Status')).not.toBeInTheDocument();
    expect(within(toolbar).getByText('Team')).toBeInTheDocument();
    expect(within(toolbar).getByText('Organization')).toBeInTheDocument();

    const params = queryParams(latestCatalogQuery(endpoint));
    expect(params.get('scope')).toBeNull();
    expect(params.get('status')).toBeNull();
  });

  it.each(pages)('uses $name URL scope as a single selected scope and ignores legacy status', async ({
    Component,
    route,
    endpoint,
  }) => {
    renderPage(Component, `${route}?scope=team&status=draft`);

    await waitFor(() => {
      const latest = latestCatalogQuery(endpoint);
      expect(latest).toBeTruthy();
      expect(queryParams(latest).get('scope')).toBe('team');
    });

    const toolbar = document.querySelector('.catalog-toolbar');
    expect(within(toolbar).getByText('Team')).toBeInTheDocument();
    expect(within(toolbar).queryByText('Organization')).not.toBeInTheDocument();

    const params = queryParams(latestCatalogQuery(endpoint));
    expect(params.get('status')).toBeNull();
  });
});
