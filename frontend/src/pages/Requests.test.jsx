import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import Requests from './Requests.jsx';
import { apiRequest } from '../api/request.js';

const authState = {
  user: { roles: ['ADMIN'] },
};

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => authState,
}));

vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/requests']}>
      <Requests />
    </MemoryRouter>,
  );
}

describe('Requests page', () => {
  const originalGetComputedStyle = window.getComputedStyle;

  beforeEach(() => {
    authState.user = { roles: ['ADMIN'] };
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
    apiRequest.mockImplementation(async (path) => {
      if (path === '/publications/requests?status=pending_approval') {
        return [];
      }
      if (path === '/publications/jobs') {
        return [];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.clearAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('allows admin users to open the publication requests page', async () => {
    renderPage();

    expect(await screen.findByText('Need Approval')).toBeInTheDocument();
    expect(screen.queryByText('Access denied')).not.toBeInTheDocument();
  });
});
