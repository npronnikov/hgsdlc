import {
  describe, it, expect, vi, beforeEach, afterEach,
} from 'vitest';
import {
  render, screen, waitFor, within,
} from '@testing-library/react';
import { fireEvent } from '@testing-library/dom';
import { MemoryRouter } from 'react-router-dom';
import { apiRequest } from '../api/request.js';
import Flows from './Flows.jsx';
import Rules from './Rules.jsx';
import Skills from './Skills.jsx';

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
}));
vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

function mountHeaderRoot() {
  const root = document.createElement('div');
  root.id = 'hg-header-actions-root';
  document.body.appendChild(root);
}

describe('catalog draft card menu', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    vi.useRealTimers();
    apiRequest.mockReset();
    mountHeaderRoot();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
  });

  afterEach(() => {
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('shows Remove action and confirmation for draft flow cards', async () => {
    apiRequest.mockImplementation((path, options) => {
      if (path === '/settings/runtime') {
        return Promise.resolve({ coding_agent: 'qwen' });
      }
      if (path.startsWith('/flows/query')) {
        return Promise.resolve({
          items: [{
            flow_id: 'draft-flow',
            title: 'Draft Flow',
            description: '',
            coding_agent: 'qwen',
            team_code: 'TEAM',
            scope: 'organization',
            platform_code: 'FRONT',
            tags: [],
            flow_kind: 'analysis',
            risk_level: 'low',
            lifecycle_status: 'active',
            node_count: 3,
            status: 'draft',
            version: '0.1',
            canonical_name: 'draft-flow@0.1',
          }],
          next_cursor: null,
          has_more: false,
        });
      }
      if (path === '/flows/draft-flow/versions/0.1/draft' && options?.method === 'DELETE') {
        return Promise.resolve({});
      }
      return Promise.resolve({});
    });

    const { container } = render(
      <MemoryRouter initialEntries={['/flows']}>
        <Flows />
      </MemoryRouter>,
    );

    // Ждём карточку по условию (findBy опрашивает до asyncUtilTimeout), а не фиксированным
    // sleep'ом на дебаунс — устойчиво к медленному/перегруженному CI-раннеру.
    await screen.findByText('Draft Flow');
    fireEvent.click(container.querySelector('.resource-card-menu'));
    fireEvent.click(await screen.findByText('Remove'));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getAllByText('Remove draft flow?').length).toBeGreaterThan(0);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/flows/draft-flow/versions/0.1/draft', { method: 'DELETE' });
    });
  });

  it('shows Remove action and confirmation for draft rule cards', async () => {
    apiRequest.mockImplementation((path, options) => {
      if (path === '/settings/runtime') {
        return Promise.resolve({ coding_agent: 'qwen' });
      }
      if (path.startsWith('/rules/query')) {
        return Promise.resolve({
          items: [{
            rule_id: 'draft-rule',
            title: 'Draft Rule',
            description: '',
            coding_agent: 'qwen',
            team_code: 'TEAM',
            scope: 'organization',
            platform_code: 'FRONT',
            tags: [],
            rule_kind: 'architecture',
            lifecycle_status: 'active',
            status: 'draft',
            version: '0.1',
            canonical_name: 'draft-rule@0.1',
          }],
          next_cursor: null,
          has_more: false,
        });
      }
      if (path === '/rules/draft-rule/versions/0.1/draft' && options?.method === 'DELETE') {
        return Promise.resolve({});
      }
      return Promise.resolve({});
    });

    const { container } = render(
      <MemoryRouter initialEntries={['/rules']}>
        <Rules />
      </MemoryRouter>,
    );

    await screen.findByText('Draft Rule');
    fireEvent.click(container.querySelector('.resource-card-menu'));
    fireEvent.click(await screen.findByText('Remove'));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getAllByText('Remove draft rule?').length).toBeGreaterThan(0);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/rules/draft-rule/versions/0.1/draft', { method: 'DELETE' });
    });
  });

  it('shows Remove action and confirmation for draft skill cards', async () => {
    apiRequest.mockImplementation((path, options) => {
      if (path === '/settings/runtime') {
        return Promise.resolve({ coding_agent: 'qwen' });
      }
      if (path.startsWith('/skills/query')) {
        return Promise.resolve({
          items: [{
            skill_id: 'draft-skill',
            name: 'Draft Skill',
            description: '',
            coding_agent: 'qwen',
            team_code: 'TEAM',
            scope: 'organization',
            platform_code: 'FRONT',
            tags: [],
            skill_kind: 'analysis',
            lifecycle_status: 'active',
            status: 'draft',
            version: '0.1',
            canonical_name: 'draft-skill@0.1',
          }],
          next_cursor: null,
          has_more: false,
        });
      }
      if (path === '/skills/draft-skill/versions/0.1/draft' && options?.method === 'DELETE') {
        return Promise.resolve({});
      }
      return Promise.resolve({});
    });

    const { container } = render(
      <MemoryRouter initialEntries={['/skills']}>
        <Skills />
      </MemoryRouter>,
    );

    await screen.findByText('Draft Skill');
    fireEvent.click(container.querySelector('.resource-card-menu'));
    fireEvent.click(await screen.findByText('Remove'));

    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getAllByText('Remove draft skill?').length).toBeGreaterThan(0);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/skills/draft-skill/versions/0.1/draft', { method: 'DELETE' });
    });
  });
});
