import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { LoginPage } from './LoginPage';

// LoginPage в SSO-режиме сама запускает beginOidcLogin. Гард
// isOidcRedirectInFlight: после клика Logout страница уже уходит на
// end_session (logoutOidc назначил location.href), а SPA между делом
// ре-рендерится на /login — авто-редирект не должен перехватывать этот
// переход: гонка auth против end_session даёт на callback
// invalid_grant «Code not valid».

const authMock = vi.hoisted(() => ({ oidc: { enabled: false, loading: false } as { enabled: boolean; loading: boolean } }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => authMock }));

const oidcMock = vi.hoisted(() => ({ begin: vi.fn(), inFlight: false }));
vi.mock('@shared/auth/oidc', () => ({
  beginOidcLogin: (...args: unknown[]) => oidcMock.begin(...args),
  isOidcRedirectInFlight: () => oidcMock.inFlight,
}));

vi.mock('@shared/lib/loginTransition', () => ({ markJustLoggedIn: vi.fn() }));

function renderLogin(): void {
  render(
    <MemoryRouter>
      <LoginPage />
    </MemoryRouter>,
  );
}

beforeEach(() => {
  oidcMock.begin.mockReset().mockResolvedValue(undefined);
  oidcMock.inFlight = false;
  authMock.oidc = { enabled: false, loading: false };
});

describe('LoginPage SSO auto-redirect', () => {
  it('starts the OIDC redirect when SSO is enabled and no redirect is in flight', async () => {
    authMock.oidc = { enabled: true, loading: false };

    renderLogin();

    await waitFor(() => expect(oidcMock.begin).toHaveBeenCalledTimes(1));
  });

  it('does not hijack a pending end_session redirect after logout', async () => {
    authMock.oidc = { enabled: true, loading: false };
    oidcMock.inFlight = true;

    renderLogin();

    // Эффекты отработали, авто-редирект не стартовал: страница уходит на end_session.
    await new Promise((resolve) => setTimeout(resolve, 50));
    expect(oidcMock.begin).not.toHaveBeenCalled();
  });
});
