// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { VersionModal } from './versionModal';
import { buildNavItems } from './AppShell';

// Канонический мок-харнесс '@shared/index': AppShell.tsx импортирует из барреля ~15
// символов (useAuth, canUse*, useThemeMode, setLocale, ...), поэтому голая фабрика
// {apiRequest, message} из version-сьюта голодала бы навигационный describe после
// слияния. Spread реала + точечные override с семантикой исходного version-сьюта.
const apiRequestMock = vi.hoisted(() => vi.fn());

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: apiRequestMock,
    message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
  };
});

describe('AppShell.version.test', () => {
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
});

describe('AppShell.navigation.test', () => {
describe('AppShell navigation', () => {
  it('orders groups and their items as requested', () => {
    const groups = buildNavItems({
      permissions: {
        run_console: true,
        run_list: true,
        product_launch: true,
        benchmark: true,
        catalog_view: true,
        publication_view: true,
      },
    }, (key) => key);

    expect(groups.map((group) => ({
      key: group.key,
      label: group.label,
      children: group.children.map((item) => item.key),
    }))).toEqual([
      {
        key: 'execution',
        label: 'navGroups.execution',
        children: ['/run-launch', '/run-console', '/product-pipeline', '/schedule', '/benchmark'],
      },
      {
        key: 'management',
        label: 'navGroups.management',
        children: ['/projects', '/analytics'],
      },
      {
        key: 'catalog',
        label: 'navGroups.catalog',
        children: ['/flows', '/skills', '/subagents', '/requests'],
      },
    ]);
  });

  it('uses server capabilities for a client-unknown role', () => {
    const groups = buildNavItems({ roles: ['NEW_SERVER_ROLE'], permissions: { catalog_view: true, product_launch: true, run_list: true } }, (key) => key);
    const keys = groups.flatMap((group) => group.children.map((item) => item.key));
    expect(groups.map((group) => group.key)).toEqual(['execution', 'management', 'catalog']);
    expect(keys).toContain('/flows');
    expect(keys).toContain('/run-console');
    expect(keys).toContain('/product-pipeline');
    expect(keys).not.toContain('/run-launch');
    expect(keys).not.toContain('/requests');
    expect(keys).not.toContain('/benchmark');
  });
  it('does not restore missing capabilities from familiar roles', () => {
    const groups = buildNavItems({ roles: ['ADMIN'] }, (key) => key);
    expect(groups.map((group) => group.key)).toEqual(['management']);
    expect(groups[0]?.children.map((item) => item.key)).toEqual(['/projects', '/analytics']);
  });
});
});
