// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import type { PropsWithChildren } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { VersionModal } from './versionModal';
import { AppShell, buildNavItems } from './AppShell';
import i18n from '@shared/i18n/index';

// Канонический мок-харнесс '@shared/index': AppShell.tsx импортирует из барреля ~15
// символов (useAuth, canUse*, useThemeMode, setLocale, ...), поэтому голая фабрика
// {apiRequest, message} из version-сьюта голодала бы навигационный describe после
// слияния. Spread реала + точечные override с семантикой исходного version-сьюта.
const userPermissions = vi.hoisted(() => ({ benchmark: true, run_console: true, product_launch: false }));
const apiRequestMock = vi.hoisted(() => vi.fn());

const roles = vi.hoisted(() => [] as string[]);
vi.mock('@domains/assistant', () => ({
  AssistantOverlay: ({ children }: PropsWithChildren) => <div data-testid="assistant-overlay">{children}</div>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: apiRequestMock,
    message: { success: vi.fn(), error: vi.fn(), errorFrom: vi.fn() },
    useAuth: () => ({ user: { username: 'tester', roles, permissions: userPermissions },
      logout: vi.fn(), refreshUser: vi.fn(), permissionsLoading: false, permissionsError: null }),
    useThemeMode: () => ({ isDark: false, toggleMode: vi.fn() }),
  };
});

it('redirects auditors to the journal without mounting the assistant', async () => {
  roles.push('AUDITOR');
  try {
    render(<MemoryRouter initialEntries={['/overview']}>
      <Routes><Route element={<AppShell />}>
        <Route path="/overview" element={<div>Overview</div>} />
        <Route path="/user-activity" element={<div>Journal page</div>} />
      </Route></Routes>
    </MemoryRouter>);
    expect(await screen.findByText('Journal page')).toBeInTheDocument();
    expect(screen.queryByTestId('assistant-overlay')).not.toBeInTheDocument();
  } finally {
    roles.pop();
  }
});

it('shows benchmark, run, and case breadcrumbs with working parent links', async () => {
  await i18n.changeLanguage('en');
  window.matchMedia = vi.fn().mockReturnValue({ matches: true, addEventListener: vi.fn(), removeEventListener: vi.fn() });
  apiRequestMock.mockResolvedValue({ benchmarkId: '96e94d56-8502-476e-b15f-992c009476dd',
    cases: [{ id: '2f111025-84ad-4cd6-a329-e3e89a7864a8', ordinal: 1 }] });
  render(<MemoryRouter initialEntries={['/benchmark/runs/12519547-a8f2-4de3-866c-25bce05bc17e/cases/2f111025-84ad-4cd6-a329-e3e89a7864a8']}>
    <Routes><Route path="*" element={<AppShell />} /></Routes>
  </MemoryRouter>);

  expect(await screen.findByRole('link', { name: 'BM-96E94D56' })).toBeInTheDocument();
  expect(screen.getByTestId('assistant-overlay')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Benchmark Run BM-12519547' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Case 1' })).toHaveAttribute('href', '/benchmark/runs/12519547-a8f2-4de3-866c-25bce05bc17e/cases/2f111025-84ad-4cd6-a329-e3e89a7864a8');
  // jsdom cannot create browser tabs; preserve routing while suppressing its native navigation stub.
  document.addEventListener('click', (event) => event.preventDefault(), { once: true });
  fireEvent.click(screen.getByRole('link', { name: 'Benchmark Run BM-12519547' }), { ctrlKey: true });
  expect(screen.getByRole('link', { name: 'Case 1' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: 'Benchmark Run BM-12519547' }));
  expect(screen.queryByRole('link', { name: 'Case 1' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: 'BM-96E94D56' }));
  expect(screen.queryByRole('link', { name: 'Benchmark Run BM-12519547' })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'BM-96E94D56' })).toBeInTheDocument();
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
        user_activity_view: true,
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
        children: ['/run-launch', '/run-console', '/schedule', '/benchmark'],
      },
      {
        key: 'management',
        label: 'navGroups.management',
        children: ['/projects', '/analytics', '/user-activity'],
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
    expect(keys).not.toContain('/product-pipeline');
    expect(keys).toContain('/run-launch');
    expect(keys).not.toContain('/requests');
    expect(keys).not.toContain('/benchmark');
  });
  it('does not restore missing capabilities from familiar roles', () => {
    const groups = buildNavItems({ roles: ['ADMIN'] }, (key) => key);
    expect(groups.map((group) => group.key)).toEqual(['management']);
    expect(groups[0]?.children.map((item) => item.key)).toEqual(['/projects', '/analytics']);
  });
  it('hides the journal from a regular user: nothing audit-related is shown', () => {
    const groups = buildNavItems({ roles: ['DEV'], permissions: {} }, (key) => key);
    expect(groups.map((group) => group.key)).toEqual(['management']);
    expect(groups[0]?.children.map((item) => item.key)).toEqual(['/projects', '/analytics']);
  });
  it('shows the journal to an administrator', () => {
    const groups = buildNavItems({ roles: ['ADMIN'], permissions: { user_activity_view: true } }, (key) => key);
    expect(groups.flatMap((group) => group.children.map((item) => item.key))).toContain('/user-activity');
  });
  it('limits the auditor to the journal alone', () => {
    const groups = buildNavItems({ roles: ['AUDITOR'], permissions: { user_activity_view: true } }, (key) => key);
    expect(groups.map((group) => group.key)).toEqual(['management']);
    expect(groups[0]?.children.map((item) => item.key)).toEqual(['/user-activity']);
  });
});
});

it('places the target mode between language and logout, including when the sidebar is collapsed', async () => {
  await i18n.changeLanguage('en');
  render(<MemoryRouter><AppShell /></MemoryRouter>);
  const profile = screen.getByTestId('profile-menu');
  fireEvent.click(profile);
  const target = await screen.findByTestId('toggle-run-view');
  expect(target).toHaveTextContent('Classic Mode');
  const item = target.closest('li')!;
  expect(item.previousElementSibling).toHaveTextContent(i18n.t('language.menuLabel'));
  expect(item.nextElementSibling).toHaveTextContent(i18n.t('user.menu.logout'));
  expect(item.querySelector('.anticon-apartment')).toBeTruthy();
  fireEvent.click(target);
  fireEvent.click(profile);
  await waitFor(() => expect(screen.getByTestId('toggle-run-view')).toHaveTextContent('Simple Mode'));
  expect(item.querySelector('.anticon-align-left')).toBeTruthy();
  expect(i18n.language).toBe('en');
});

it('does not offer console mode for product-only users', async () => {
  userPermissions.run_console = false;
  userPermissions.product_launch = true;
  try {
    render(<MemoryRouter><AppShell /></MemoryRouter>);
    fireEvent.click(screen.getByTestId('profile-menu'));
    await screen.findByText(i18n.t('user.menu.logout'));
    expect(screen.queryByTestId('toggle-run-view')).not.toBeInTheDocument();
  } finally {
    userPermissions.run_console = true;
    userPermissions.product_launch = false;
  }
});
