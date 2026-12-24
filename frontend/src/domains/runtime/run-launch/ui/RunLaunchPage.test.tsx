import { RunViewContext } from '@shared/lib/runView';
/**
 * Видимые состояния поиска конфигураций в консоли запуска: ошибка обязана
 * отличаться от «нет совпадений» и не должна трогать заполненную форму, а
 * конфигурация применяется только явным выбором результата.
 *
 * Секции страницы и vm замаканы: проверяется именно поиск и его отображение,
 * а не чужие потоки запуска.
 */

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Form } from 'antd';
import type { FormInstance } from 'antd';
import i18next from 'i18next';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { RunLaunchPage } from './RunLaunchPage';
import { searchLaunchProfiles } from '../api/launchProfilesApi';
import type { ProjectLaunchProfile } from '../model/launchProfileTypes';
import type { UseRunLaunchResult } from '../hooks';

const PROJECT_ID = '11111111-1111-1111-1111-111111111111';
const FLOW_CANONICAL_NAME = 'payments@1.0';

const tr = (key: string): string => i18next.t(key) as string;

const hoisted = vi.hoisted(() => ({
  vm: null as unknown,
  form: null as FormInstance | null,
  search: vi.fn(),
  list: vi.fn(),
  preflight: { nodes: [], loading: false, error: null, resolvedFor: undefined as string | undefined },
}));

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element }) => children,
}));

vi.mock('../api/launchProfilesApi', async () => {
  const actual = await vi.importActual<typeof import('../api/launchProfilesApi')>('../api/launchProfilesApi');
  return { ...actual, searchLaunchProfiles: hoisted.search, fetchAccessibleLaunchProfiles: hoisted.list };
});

// useLaunchProfileSearch остаётся настоящим: проверяется связка хук → отображение
vi.mock('../hooks', async () => {
  const actual = await vi.importActual<typeof import('../hooks')>('../hooks');
  return {
    ...actual,
    useRunLaunch: () => hoisted.vm,
    useExternalGatePreflight: () => hoisted.preflight,
    fetchProjectLaunchProfiles: vi.fn(async () => []),
    saveProjectLaunchProfile: vi.fn(async () => ({})),
  };
});

// Фабрики vi.mock поднимаются выше импортов, поэтому заглушки секций — inline:
// хелпер из тела модуля в момент фабрики ещё не инициализирован.
vi.mock('./TaskSection', async () => ({
  ...(await vi.importActual('./TaskSection')), TaskSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./RepoSection', async () => ({
  ...(await vi.importActual('./RepoSection')), RepoSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./FlowSection', async () => ({
  ...(await vi.importActual('./FlowSection')), FlowSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./RunModelSection', async () => ({
  ...(await vi.importActual('./RunModelSection')), RunModelSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./ExternalGateSection', async () => ({
  ...(await vi.importActual('./ExternalGateSection')),
  ExternalGateSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./ParamsSection', async () => ({
  ...(await vi.importActual('./ParamsSection')), ParamsSection: () => <div data-testid="stub-section" />,
}));
vi.mock('./ReviewSection', async () => ({
  ...(await vi.importActual('./ReviewSection')), ReviewSection: () => <div data-testid="stub-section" />,
}));

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason: unknown) => void;
}

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function profile(overrides: Partial<ProjectLaunchProfile> = {}): ProjectLaunchProfile {
  return {
    id: 'p1',
    project_id: PROJECT_ID,
    project_name: 'Trio Project',
    name: 'Ночная сборка',
    flow_canonical_name: FLOW_CANONICAL_NAME,
    flow_repository_alias: null,
    publish_mode: 'branch',
    gate_mode: 'require_all_gates',
    external_gate_bindings: { 'gate-a': 'jenkins@ci' },
    flow_status: 'ok',
    repository_alias_status: 'unset',
    bindings_health: [],
    created_by: 'tester',
    created_at: '2026-10-20T10:00:00Z',
    updated_at: '2026-10-20T10:00:00Z',
    resource_version: 3,
    shared_with_product_owner: false,
    product_owner_repository_alias: null,
    ...overrides,
  };
}

/** Форма создаётся в рендере харнесса: страница получает её из замаканного vm. */
function PageHarness({
  mcpUnavailable = false,
  retryAvailable = false,
}: { mcpUnavailable?: boolean; retryAvailable?: boolean }): JSX.Element {
  const [form] = Form.useForm();
  hoisted.form = form;
  hoisted.vm = {
    form,
    selectedProjectId: PROJECT_ID,
    selectedFlowId: 'flow-1',
    selectedFlowCanonical: FLOW_CANONICAL_NAME,
    flows: [{ flow_id: 'flow-1', canonical_name: FLOW_CANONICAL_NAME }],
    launchConfig: {
      loading: false, error: null, skills: [], subagents: [],
      projectId: PROJECT_ID, flowId: 'flow-1', flow: { canonical_name: FLOW_CANONICAL_NAME },
    },
    launching: false,
    retryAvailable,
    canLaunch: !mcpUnavailable,
    publishModes: { error: false, loading: false },
    cancelPrefill: vi.fn(),
    publishModeSelectOptions: [{ value: 'branch', disabled: false }],
    publishModeValue: 'branch',
    mcpPreflight: {
      issues: mcpUnavailable
        ? [{ node_id: 'implement', mcp_ref: 'demo-ticket', code: 'MCP_REF_NOT_FOUND' }]
        : [],
      loading: false, error: null, ready: !mcpUnavailable,
    },
    handleLaunch: vi.fn(),
    handleNewLaunch: vi.fn(),
    handleLaunchShortcut: vi.fn(),
    handleProjectChange: vi.fn(),
    handleFlowChange: vi.fn(),
  } as unknown as UseRunLaunchResult;
  return <RunViewContext.Provider value="classic"><RunLaunchPage /></RunViewContext.Provider>;
}

function searchInput(): HTMLElement {
  return screen.getByRole('combobox', { name: tr('runLaunch.launchProfileSearchPlaceholder') });
}

function typeSearch(value: string): void {
  if (searchInput().getAttribute('aria-expanded') !== 'true') {
    fireEvent.mouseDown(searchInput().closest('.ant-select-selector')!);
  }
  fireEvent.change(searchInput(), { target: { value } });
}

async function waitForSearchRequest(): Promise<void> {
  await waitFor(() => expect(searchLaunchProfiles).toHaveBeenCalled());
}

const draft = {
  feature_request: 'Задача пользователя',
  flow_repository_alias: 'artifacts',
  publish_mode: 'pr',
  gate_mode: 'require_all_gates',
};

describe('RunLaunchPage launch profile search', () => {
  beforeEach(async () => {
    await i18next.changeLanguage('en');
    hoisted.search.mockReset();
    hoisted.list.mockReset().mockResolvedValue([]);
    hoisted.preflight.resolvedFor = undefined;
  });

  afterEach(async () => {
    await i18next.changeLanguage('en');
  });

  it('loads configurations only when the dropdown opens and applies a selected option', async () => {
    hoisted.list.mockResolvedValue([profile()]);
    render(<PageHarness />);
    hoisted.form!.setFieldsValue(draft);

    expect(hoisted.list).not.toHaveBeenCalled();
    fireEvent.mouseDown(searchInput().closest('.ant-select-selector')!);
    const option = await screen.findByText('Ночная сборка');
    expect(hoisted.list).toHaveBeenCalledTimes(1);
    expect(hoisted.search).not.toHaveBeenCalled();
    expect(hoisted.form!.getFieldsValue(true)).toMatchObject(draft);

    fireEvent.click(option);

    await waitFor(() => expect(hoisted.form!.getFieldValue('publish_mode')).toBe('branch'));
    expect(document.querySelector('.run-launch-profile-search .ant-select-selection-item')).toHaveTextContent('Ночная сборка');
    expect(searchInput()).toHaveAttribute('aria-expanded', 'false');
    expect(hoisted.form!.getFieldValue('feature_request')).toBe(draft.feature_request);
  });

  it('blocks the launch shortcut while external gate preflight is not current', () => {
    render(<PageHarness />);

    fireEvent.keyDown(document.querySelector('.run-launch-form-card form')!, {
      key: 'Enter', ctrlKey: true,
    });

    expect((hoisted.vm as UseRunLaunchResult).handleLaunchShortcut).not.toHaveBeenCalled();
  });

  it('shows missing MCP refs beside the flow and blocks launch', () => {
    hoisted.preflight.resolvedFor = `${PROJECT_ID}\u0000${FLOW_CANONICAL_NAME}`;
    render(<PageHarness mcpUnavailable />);

    expect(screen.getByRole('alert')).toHaveTextContent('implement → demo-ticket');
    fireEvent.keyDown(document.querySelector('.run-launch-form-card form')!, {
      key: 'Enter', ctrlKey: true,
    });
    expect((hoisted.vm as UseRunLaunchResult).handleLaunchShortcut).not.toHaveBeenCalled();
  });

  it('allows the previous submission to be retried while the edited form cannot launch a new Run', () => {
    render(<PageHarness mcpUnavailable retryAvailable />);

    const retry = screen.getByRole('button', { name: 'Retry submission' });
    expect(retry).toBeEnabled();
    fireEvent.click(retry);
    expect((hoisted.vm as UseRunLaunchResult).handleLaunch).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: 'New Run' })).toBeDisabled();
    expect((hoisted.vm as UseRunLaunchResult).handleNewLaunch).not.toHaveBeenCalled();
  });

  it('passes the launch shortcut to the form when external gate preflight is current', () => {
    hoisted.preflight.resolvedFor = `${PROJECT_ID}\u0000${FLOW_CANONICAL_NAME}`;
    render(<PageHarness />);

    fireEvent.keyDown(document.querySelector('.run-launch-form-card form')!, {
      key: 'Enter', ctrlKey: true,
    });

    expect((hoisted.vm as UseRunLaunchResult).handleLaunchShortcut).toHaveBeenCalledTimes(1);
  });

  it('shows an error when loading the dropdown fails and retries on reopening', async () => {
    hoisted.list.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce([profile()]);
    render(<PageHarness />);

    fireEvent.mouseDown(searchInput().closest('.ant-select-selector')!);
    expect(await screen.findByRole('alert')).toHaveTextContent('Failed to load launch configurations');
    fireEvent.keyDown(searchInput(), { key: 'Escape', code: 'Escape', keyCode: 27, which: 27 });
    fireEvent.mouseDown(searchInput().closest('.ant-select-selector')!);

    await waitFor(() => expect(screen.getByText('Ночная сборка')).toBeVisible());
    expect(hoisted.list).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('shows a loading hint and no false empty message while pending', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    hoisted.search.mockReturnValue(request.promise);
    render(<PageHarness />);

    typeSearch('ночн');

    expect(await screen.findByText(tr('common.loading'))).toBeInTheDocument();
    expect(screen.queryByText(tr('runLaunch.launchProfileNoneFound'))).not.toBeInTheDocument();
    expect(screen.queryByText(tr('runLaunch.launchProfileSearchError'))).not.toBeInTheDocument();
    request.resolve([]);
  });

  it('reports a successful empty search without an error message', async () => {
    hoisted.search.mockResolvedValue([]);
    render(<PageHarness />);

    typeSearch('нет-такого');

    expect(await screen.findByText(tr('runLaunch.launchProfileNoneFound'))).toBeInTheDocument();
    expect(screen.queryByText(tr('runLaunch.launchProfileSearchError'))).not.toBeInTheDocument();
    expect(screen.queryByText(tr('common.loading'))).not.toBeInTheDocument();
  });

  it('shows the russian error message next to the field and keeps the draft', async () => {
    await i18next.changeLanguage('ru');
    const request = deferred<ProjectLaunchProfile[]>();
    hoisted.search.mockReturnValue(request.promise);
    render(<PageHarness />);
    hoisted.form!.setFieldsValue(draft);

    typeSearch('ночн');
    await waitForSearchRequest();
    request.reject(new Error('network down'));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Не удалось загрузить конфигурации запуска');
    // ошибка — не «нет совпадений»
    expect(screen.queryByText('Нет сохранённых конфигураций')).not.toBeInTheDocument();
    expect(hoisted.form!.getFieldsValue(true)).toMatchObject(draft);
  });

  it('shows the english error message next to the field', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    hoisted.search.mockReturnValue(request.promise);
    render(<PageHarness />);

    typeSearch('noch');
    await waitForSearchRequest();
    request.reject(new Error('network down'));

    expect(await screen.findByRole('alert')).toHaveTextContent('Failed to load launch configurations');
    expect(screen.queryByText(tr('runLaunch.launchProfileNoneFound'))).not.toBeInTheDocument();
  });

  it('recovers from the error on the next input', async () => {
    const failed = deferred<ProjectLaunchProfile[]>();
    const retried = deferred<ProjectLaunchProfile[]>();
    hoisted.search.mockReturnValueOnce(failed.promise).mockReturnValueOnce(retried.promise);
    render(<PageHarness />);

    typeSearch('ночн');
    await waitForSearchRequest();
    failed.reject(new Error('network down'));
    await screen.findByRole('alert');

    typeSearch('ночная');
    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
    retried.resolve([profile()]);

    expect(await screen.findByText('Ночная сборка')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('offers matches, changes nothing on input and applies only an explicit choice', async () => {
    const request = deferred<ProjectLaunchProfile[]>();
    hoisted.search.mockReturnValue(request.promise);
    render(<PageHarness />);
    hoisted.form!.setFieldsValue(draft);

    typeSearch('ночн');
    await waitForSearchRequest();
    // сам ввод не трогает параметры запуска
    expect(hoisted.form!.getFieldsValue(true)).toMatchObject(draft);

    request.resolve([profile()]);
    const option = await screen.findByText('Ночная сборка');
    expect(option).toBeInTheDocument();
    expect(hoisted.form!.getFieldsValue(true)).toMatchObject(draft);

    fireEvent.click(option);

    await waitFor(() => expect(hoisted.form!.getFieldValue('publish_mode')).toBe('branch'));
    expect(hoisted.form!.getFieldValue('gate_mode')).toBe('require_all_gates');
    expect(hoisted.form!.getFieldValue('external_gate_bindings')).toEqual({ 'gate-a': 'jenkins@ci' });
    // задача не часть конфигурации, а репозиторий артефактов в конфигурации null
    expect(hoisted.form!.getFieldValue('feature_request')).toBe('Задача пользователя');
    expect(hoisted.form!.getFieldValue('flow_repository_alias')).toBe('artifacts');
  });
});
