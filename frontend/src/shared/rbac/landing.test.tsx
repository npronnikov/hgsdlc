import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import { LandingRedirect } from './guards';

vi.mock('@shared/auth/AuthContext', async () => {
  const actual = await vi.importActual<typeof import('@shared/auth/AuthContext')>('@shared/auth/AuthContext');
  return { ...actual, useAuth: () => ({ user: currentUser }) };
});

let currentUser: { roles: string[] } | null = null;

function landing(): HTMLElement {
  render(
    <MemoryRouter initialEntries={['/']}>
      <Routes>
        <Route path="/" element={<LandingRedirect />} />
        <Route path="/overview" element={<div>overview page</div>} />
        <Route path="/user-activity" element={<div>journal page</div>} />
      </Routes>
    </MemoryRouter>,
  );
  const found = screen.getByText(/page$/);
  return found;
}

describe('LandingRedirect', () => {
  it('sends an administrator to the overview', () => {
    currentUser = { roles: ['ADMIN'] };
    expect(landing()).toHaveTextContent('overview page');
  });

  it('sends a regular user to the overview', () => {
    currentUser = { roles: ['DEV'] };
    expect(landing()).toHaveTextContent('overview page');
  });

  it('sends the auditor to the journal, the only page open to the role', () => {
    currentUser = { roles: ['AUDITOR'] };
    expect(landing()).toHaveTextContent('journal page');
  });
});
