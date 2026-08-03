import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';

/**
 * Перенос frontend/src/components/AppShell.version.test.jsx.
 *
 * В v1 тест монтировал <AppShell/>, открывал меню профиля, кликал "Version" и затем
 * проверял полный поток версии внутри AppShell. В v2 версия-модал вынесен в отдельный
 * компонент <VersionModal/> (app/shell/versionModal.tsx) и управляется через props
 * {open,onClose}. Это позволяет тестировать поток версии напрямую — без рендера всего
 * AppShell, antd Dropdown'а и роутера, что и быстрее, и устойчивее к рефакторингу.
 *
 * Тестируется v2-контракт:
 *   - при open=true грузит /system/version через apiRequest;
 *   - показывает Application version, Nightly=yes/no, Build commit (short), Release notes;
 *   - кнопка Copy commit hash вызывает navigator.clipboard.writeText(commit_sha).
 */

const apiRequestMock = vi.hoisted(() => vi.fn());

vi.mock('@shared/index', () => ({
  apiRequest: apiRequestMock,
  message: {
    success: vi.fn(),
    error: vi.fn(),
    errorFrom: vi.fn(),
  },
}));

import { VersionModal } from './versionModal';

const SAMPLE_VERSION = {
  version: '1.0.0',
  nightly: false,
  release_notes: '## Version 1.0\n\n- Added Role model',
  commit_sha: 'abcdef1234567890',
  commit_sha_short: 'abcdef1',
};

describe('AppShell version dialog (v2: VersionModal)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiRequestMock.mockResolvedValue(SAMPLE_VERSION);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: vi.fn().mockResolvedValue(undefined) },
    });
  });

  it('loads version on open and copies the build commit hash', async () => {
    render(<VersionModal open={true} onClose={vi.fn()} />);

    // antd Modal рендерится в документ, Modal с open=true становится видимым.
    expect(await screen.findByText('HG SDLC Version')).toBeInTheDocument();
    expect(apiRequestMock).toHaveBeenCalledWith('/system/version');

    // Summary fields
    expect(screen.getByText('1.0.0')).toBeInTheDocument();
    expect(screen.getByText('No')).toBeInTheDocument(); // nightly=false → 'No'
    expect(screen.getByText('abcdef1')).toBeInTheDocument(); // commit_sha_short

    // Release notes — рендерятся через ReactMarkdown: 'Version 1.0' (H2) + li 'Added Role model'.
    expect(screen.getByText('Version 1.0')).toBeInTheDocument();
    expect(screen.getByText('Added Role model')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /copy commit hash/i }));

    await waitFor(() => {
      expect(navigator.clipboard.writeText).toHaveBeenCalledWith('abcdef1234567890');
    });
  });
});
