import { renderHook, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, formatErrorMessage, i18n, message } from '@shared/index';
import { useUsersApi } from './useUsers';

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  usePermissionModal: () => ({ confirm: vi.fn() }),
  message: { success: vi.fn(), errorFrom: vi.fn() },
}));
vi.mock('../api', async () => ({
  ...await vi.importActual<typeof import('../api')>('../api'),
  updateUser: vi.fn().mockResolvedValue({ id: 'user-1', username: 'alice' }),
}));

/** Ответ 503 GlobalExceptionHandler.handleJournalUnavailable: блокировка без записи в журнал не выполняется. */
function journalRefusal(): ApiRequestError {
  return new ApiRequestError(
    'audit_journal_unavailable: The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.',
    'audit_journal_unavailable', [], 503,
  );
}

afterEach(async () => {
  await i18n.changeLanguage('en');
});

describe('useUsersApi.submit', () => {
  it('sends the block reason only when the account is being disabled', async () => {
    const { updateUser } = await import('../api');
    const reload = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useUsersApi(reload));
    const values = { display_name: 'Alice', team_role: 'DEV', team_id: 'team-1' };

    await result.current.submit('user-1', { ...values, enabled: false, reason: '  Left the project  ' });
    expect(updateUser).toHaveBeenLastCalledWith('user-1',
      expect.objectContaining({ enabled: false, reason: 'Left the project' }));

    // пустая причина, блокировка без причины и прочие изменения поля не несут
    await result.current.submit('user-1', { ...values, enabled: false, reason: '   ' });
    expect(updateUser).toHaveBeenLastCalledWith('user-1', { ...values, enabled: false });
    await result.current.submit('user-1', { ...values, enabled: true, reason: 'Left the project' });
    expect(updateUser).toHaveBeenLastCalledWith('user-1', { ...values, enabled: true });

    await waitFor(() => expect(reload).toHaveBeenCalledTimes(3));
  });

  it('reports a refused block by the code of the server in the language of the interface and keeps the form open', async () => {
    const { updateUser } = await import('../api');
    vi.mocked(updateUser).mockRejectedValueOnce(journalRefusal());
    await i18n.changeLanguage('ru');
    const reload = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useUsersApi(reload));

    // ошибка пробрасывается: страница не закрывает модал с введённой причиной
    await expect(result.current.submit('user-1', { enabled: false, reason: 'Уволен' } as never))
      .rejects.toMatchObject({ code: 'audit_journal_unavailable' });

    const [error, fallback] = vi.mocked(message.errorFrom).mock.calls[0] as [unknown, string];
    expect(fallback).toBe('Не удалось сохранить пользователя');
    expect(formatErrorMessage(fallback, error)).toBe(
      'Не удалось сохранить пользователя: Журнал действий недоступен, поэтому операция не выполнена. Повторите попытку позже.',
    );
    expect(reload).not.toHaveBeenCalled();
  });
});
