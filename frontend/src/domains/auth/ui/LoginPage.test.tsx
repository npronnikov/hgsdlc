import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { i18n } from '@shared/i18n';
import { ApiRequestError } from '@shared/api/request';
import { LoginPage } from './LoginPage';

// LoginPage в SSO-режиме сама запускает beginOidcLogin. Гард
// isOidcRedirectInFlight: после клика Logout страница уже уходит на
// end_session (logoutOidc назначил location.href), а SPA между делом
// ре-рендерится на /login — авто-редирект не должен перехватывать этот
// переход: гонка auth против end_session даёт на callback
// invalid_grant «Code not valid».

const authMock = vi.hoisted(() => ({
  oidc: { enabled: false, loading: false } as { enabled: boolean; loading: boolean },
  login: vi.fn(),
}));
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

/** Форма входа заполнена и отправлена; поля логина и пароля названы одним заполнителем. */
function submitCredentials(): void {
  const [username, password] = screen.getAllByPlaceholderText('admin') as [HTMLInputElement, HTMLInputElement];
  fireEvent.change(username, { target: { value: 'alice' } });
  fireEvent.change(password, { target: { value: 'secret' } });
  fireEvent.submit(username.closest('form') as HTMLFormElement);
}

beforeEach(() => {
  authMock.login.mockReset();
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

describe('LoginPage refused sign-in', () => {
  it('names the refusal of the activity journal in the language of the interface, not with the server text', async () => {
    // AuthService: вход без записи в журнал не выполняется — ответ 503 GlobalExceptionHandler.handleJournalUnavailable
    authMock.login.mockRejectedValue(new ApiRequestError(
      'audit_journal_unavailable: The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.',
      'audit_journal_unavailable', [], 503,
    ));
    const previousLanguage = i18n.language;
    try {
      await i18n.changeLanguage('ru');
      renderLogin();
      submitCredentials();

      expect(await screen.findByText('Журнал действий недоступен, поэтому операция не выполнена. Повторите попытку позже.'))
        .toBeInTheDocument();
      // английского текста сервера и технического кода на русском экране нет
      expect(screen.queryByText(/audit_journal_unavailable|The operation is rejected/)).toBeNull();
      expect(authMock.login).toHaveBeenCalledWith('alice', 'secret');
    } finally {
      await i18n.changeLanguage(previousLanguage);
    }
  });

  it('keeps the text of a refusal it has no phrase for', async () => {
    await i18n.changeLanguage('en');
    authMock.login.mockRejectedValue(new Error('invalid_credentials: Wrong password or account disabled'));
    renderLogin();
    submitCredentials();

    expect(await screen.findByText('invalid_credentials: Wrong password or account disabled')).toBeInTheDocument();
  });
});
