import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { buildBenchmarkChanges } from '@domains/assistant/model/benchmarkLiveState';
import { derivePageContext } from '@domains/assistant/model/pageContext';
import { BenchmarkWizardPage } from './BenchmarkWizardPage';
import { copyBasket, createBenchmark, getBenchmark, getJudgeDefaults, launchBenchmark, listSources,
  removeBasketCase, updateBenchmark,
  type BenchmarkDefinition } from '../api/benchmarkApi';
import { fetchExternalGatePreflight, preflightRunModels, preflightMcpRefs } from '@domains/runtime/run-launch/api/runLaunchApi';
import { listProjects } from '@domains/project/projects/api/projectsApi';
import { fetchFlowVersion, fetchVersions, querySkills, querySubagents } from '@domains/runtime/flow-editor/api';

vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@shared/ui/MonacoEditor', () => ({
  MonacoEditor: ({ value, onChange, language, options }: {
    value: string; onChange: (value: string) => void; language: string;
    options: { ariaLabel: string; placeholder: string };
  }) => <textarea aria-label={options.ariaLabel} data-language={language} placeholder={options.placeholder}
    value={value} onChange={(event) => onChange(event.target.value)} />,
}));
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('@domains/project/projects/api/projectsApi', () => ({ listProjects: vi.fn().mockResolvedValue([]) }));
vi.mock('@domains/runtime/run-launch/api/runLaunchApi', () => ({
  preflightMcpRefs: vi.fn().mockResolvedValue([]),
  fetchExternalGatePreflight: vi.fn().mockResolvedValue([]),
  fetchFlows: vi.fn().mockResolvedValue([{ flow_id: 'challenger', canonical_name: 'challenger',
    coding_agent: 'qwen', status: 'published' }]),
  preflightRunModels: vi.fn().mockResolvedValue({ available_models: [
    { model_id: 'model', name: 'Model X' }, { model_id: 'other', name: 'Model Y' },
  ], selected_model: 'model', defaulted_node_ids: [], unavailable_model_nodes: [] }),
}));
vi.mock('@domains/runtime/flow-editor/api', () => ({
  fetchVersions: vi.fn().mockResolvedValue([{ flow_id: 'challenger', version: '1',
    canonical_name: 'challenger', status: 'published' }]),
  fetchFlowVersion: vi.fn().mockResolvedValue({ flow_yaml: 'env_fields: [{key: ticket_number, title: Номер тикета, hint: "Например, PROJ-123"}]\nnodes:\n  - type: ai\n    instruction: "Use ${env.ticket_number}"\n' }),
  querySkills: vi.fn().mockResolvedValue([{ canonical: 'review@1', name: 'Review', version: '1',
    codingAgent: 'qwen', status: 'published', lifecycleStatus: 'active' }]),
  querySubagents: vi.fn().mockResolvedValue([{ canonical: 'security@1', name: 'Security', version: '1',
    codingAgent: 'qwen', status: 'published', lifecycleStatus: 'active' }]),
}));
vi.mock('../api/benchmarkApi', () => ({
  getJudgeDefaults: vi.fn().mockResolvedValue({ language: 'ru', instruction: '# Судья', schemaJson: '{}' }),
  getBenchmark: vi.fn(), listSources: vi.fn().mockResolvedValue([]), copyBasket: vi.fn(),
  removeBasketCase: vi.fn(),
  createBenchmark: vi.fn(), updateBenchmark: vi.fn(), launchBenchmark: vi.fn(),
}));

const definition: BenchmarkDefinition = {
  id: 'benchmark', projectId: 'project', resourceVersion: 0, envKeys: [],
  createdAt: '2026-11-09T09:00:00Z', updatedAt: '2026-11-09T09:00:00Z', runs: [],
  basket: { id: 'basket', projectId: 'project', referenceFlow: 'reference', aliases: ['code'],
    resourceVersion: 0, cases: [{ id: 'case', sourceRunId: 'source', featureRequest: 'Feature',
      healthStatus: 'HEALTHY', healthReason: null, checkedAt: '2026-11-09T09:00:00Z' }] },
  config: { basketId: 'basket', challengerFlow: 'challenger', gateMode: 'AUTOMATIC', judgeName: 'Judge',
    judgeModel: 'model', language: 'en', additionalInstruction: '', skills: [], subagents: [],
    env: {}, externalGateBindings: {} },
};

describe('BenchmarkWizardPage localization', () => {
  beforeEach(() => {
    vi.mocked(getJudgeDefaults).mockClear();
    vi.mocked(listProjects).mockResolvedValue([]);
    vi.mocked(preflightMcpRefs).mockReset().mockResolvedValue([]);
    vi.mocked(preflightRunModels).mockReset().mockResolvedValue({ available_models: [
      { model_id: 'model', name: 'Model X' }, { model_id: 'other', name: 'Model Y' },
    ], selected_model: 'model', defaulted_node_ids: [], unavailable_model_nodes: [] });
    vi.mocked(getBenchmark).mockReset().mockResolvedValue(definition);
    vi.mocked(createBenchmark).mockReset();
    vi.mocked(updateBenchmark).mockReset().mockResolvedValue({ ...definition, resourceVersion: 1 });
    vi.mocked(launchBenchmark).mockReset();
    vi.mocked(listSources).mockReset().mockResolvedValue([]);
    vi.mocked(copyBasket).mockReset();
    vi.mocked(removeBasketCase).mockReset();
    vi.mocked(fetchExternalGatePreflight).mockReset().mockResolvedValue([]);
    vi.mocked(fetchVersions).mockReset().mockResolvedValue([{ flow_id: 'challenger', version: '1',
      canonical_name: 'challenger', status: 'published' }]);
    vi.mocked(fetchFlowVersion).mockReset().mockResolvedValue({ flow_yaml: 'env_fields: [{key: ticket_number, title: Номер тикета, hint: "Например, PROJ-123"}]\nnodes:\n  - type: ai\n    instruction: "Use ${env.ticket_number}"\n' });
  });

  it('copies saved cases before changing the basket in the editor', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(listSources).mockResolvedValue([{ runId: 'source', featureRequest: 'Feature',
      finishedAt: '2026-11-09T09:00:00Z', flow: 'reference', aliases: ['code'], protectedRun: true }]);
    vi.mocked(copyBasket).mockResolvedValue({ ...definition.basket, id: 'basket-copy',
      cases: [{ ...definition.basket.cases[0]!, id: 'case-copy' }] });
    vi.mocked(removeBasketCase).mockResolvedValue({ ...definition.basket, id: 'basket-copy', cases: [] });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    fireEvent.click(await screen.findByRole('checkbox'));

    await waitFor(() => expect(copyBasket).toHaveBeenCalledWith('basket'));
    expect(removeBasketCase).toHaveBeenCalledWith('basket-copy', 'case-copy');
  });

  it('saves benchmark configuration without creating a run', async () => {
    await i18n.changeLanguage('en');
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(updateBenchmark).toHaveBeenCalledOnce());
    expect(createBenchmark).not.toHaveBeenCalled();
    expect(launchBenchmark).not.toHaveBeenCalled();
  });

  it('updates form labels when the language changes', async () => {
    await i18n.changeLanguage('ru');
    render(<MemoryRouter><BenchmarkWizardPage /></MemoryRouter>);

    expect(await screen.findByText('Сценарий 1 · эталон')).toBeInTheDocument();
    expect(screen.getByText('Сценарий 2 · кандидат')).toBeInTheDocument();
    expect(screen.getByText('Репозитории')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeInTheDocument();

    await act(async () => { await i18n.changeLanguage('en'); });
    expect(screen.getByText('Flow 1 · Reference')).toBeInTheDocument();
    expect(screen.getByText('Flow 2 · Challenger')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Continue' })).toBeInTheDocument();
    expect(getJudgeDefaults).toHaveBeenCalledWith('en');
  });

  it('offers the latest published version and draft with a warning', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(fetchVersions).mockResolvedValue([
      { flow_id: 'challenger', version: '3', canonical_name: 'challenger@3', status: 'draft' },
      { flow_id: 'challenger', version: '2', canonical_name: 'challenger@2', status: 'published' },
      { flow_id: 'challenger', version: '1', canonical_name: 'challenger@1', status: 'published' },
    ]);
    vi.mocked(getBenchmark).mockResolvedValue({ ...definition,
      config: { ...definition.config, challengerFlow: 'challenger@3' } });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);

    const warning = i18n.t('benchRebuild.draftFlowWarning');
    const warningTrigger = await screen.findByLabelText(warning);
    fireEvent.mouseEnter(warningTrigger);
    expect(await screen.findByRole('tooltip')).toHaveTextContent(warning);
    expect(fetchFlowVersion).toHaveBeenCalledWith('challenger', '3');
    await waitFor(() => expect(fetchExternalGatePreflight).toHaveBeenCalledWith(
      'project', 'challenger@3', expect.any(AbortSignal), true));

    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Flow 2 · Challenger' }));
    expect(await screen.findByText('challenger · challenger@2')).toBeInTheDocument();
    expect(screen.getAllByText('challenger · challenger@3 (Draft)')).toHaveLength(2);
    expect(screen.queryByText('challenger · challenger@1')).not.toBeInTheDocument();
  });

  it('shows read-only base columns and editable additions with matching E2E examples', async () => {
    await i18n.changeLanguage('ru');
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    expect(await screen.findByText('Сценарий 1 · эталон')).toBeInTheDocument();
    const envInput = await screen.findByLabelText('Номер тикета');
    expect(envInput).toHaveAttribute('placeholder', 'Например, PROJ-123');
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeDisabled();
    fireEvent.change(envInput, { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeEnabled();
    expect(fetchFlowVersion).toHaveBeenCalledWith('challenger', '1');
    fireEvent.click(screen.getByRole('button', { name: /Судья/ }));
    expect(await screen.findByText('Model X (model)')).toBeInTheDocument();
    expect(preflightRunModels).toHaveBeenCalled();
    expect(querySkills).toHaveBeenCalled();
    expect(querySubagents).toHaveBeenCalled();
    fireEvent.mouseDown(screen.getByText('Выберите навыки из каталога'));
    expect(await screen.findByText('Review · 1')).toBeInTheDocument();
    fireEvent.mouseDown(screen.getByText('Выберите субагентов из каталога'));
    expect(await screen.findByText('Security · 1')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Базовые настройки' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByLabelText('Базовая инструкция')).toHaveValue('# Судья');
    expect(screen.getByLabelText('Базовая инструкция')).toHaveAttribute('readonly');
    expect(screen.getByLabelText('Базовая JSON-схема')).toHaveValue('{}');
    expect(screen.getByLabelText('Базовая JSON-схема')).toHaveAttribute('readonly');
    fireEvent.click(screen.getByRole('tab', { name: 'Дополнительные настройки' }));
    const instruction = screen.getByRole('textbox', { name: 'Дополнительная инструкция' });
    const schema = screen.getByRole('textbox', { name: 'Дополнительная JSON-схема' });
    expect(instruction).not.toHaveAttribute('readonly');
    expect(instruction).toHaveAttribute('data-language', 'plaintext');
    expect(schema).toHaveAttribute('data-language', 'json');
    expect(schema).not.toHaveAttribute('readonly');
    expect(instruction).toHaveAttribute('placeholder', expect.stringContaining('e2e_test_coverage'));
    const example = JSON.parse(schema.getAttribute('placeholder')!);
    expect(example.properties.e2e_test_coverage).toMatchObject({ type: 'integer', minimum: 0, maximum: 100 });
    expect(example.required).toEqual(['e2e_test_coverage']);
    fireEvent.change(instruction, { target: { value: instruction.getAttribute('placeholder') } });
    fireEvent.change(schema, { target: { value: schema.getAttribute('placeholder') } });
    const live = buildBenchmarkChanges(derivePageContext('/benchmark/new', '?benchmarkId=benchmark'))[0]?.benchmark;
    expect(live?.draft?.judge.additionalSchemaJson).toBe(schema.getAttribute('placeholder'));
    expect(live?.draft?.judge.additionalInstruction).toBe(instruction.getAttribute('placeholder'));
    expect(live?.draft?.envKeys).toContain('ticket_number');
    expect(JSON.stringify(live)).not.toContain('TICKET-42');
    expect(live?.step).toBe('judge');
    fireEvent.click(screen.getByRole('tab', { name: 'Базовые настройки' }));
    fireEvent.click(screen.getByRole('tab', { name: 'Дополнительные настройки' }));
    expect(instruction).toHaveValue(i18n.t('benchRebuild.additionalInstructionHint'));
    fireEvent.click(screen.getByRole('button', { name: /6.*Результаты/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Сохранить' }));
    await waitFor(() => expect(updateBenchmark).toHaveBeenCalledWith('benchmark', 0, expect.objectContaining({
      additionalInstruction: i18n.t('benchRebuild.additionalInstructionHint'),
      additionalSchemaJson: i18n.t('benchRebuild.additionalSchemaHint'),
    })));

  });

  it('keeps flow inputs without env_fields and does not add adapter inputs', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(fetchFlowVersion).mockResolvedValue({ flow_yaml: 'nodes: [{type: ai, instruction: "Use env.ticket_number"}]' });
    vi.mocked(fetchExternalGatePreflight).mockResolvedValue([{ node_id: 'approval', adapter_type: 'jenkins', status: 'ok',
      active_adapters: [{ id: 'jenkins', display_name: 'Jenkins CI', referenced_env_keys: ['KEY'] }] }]);
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('env.ticket_number'), { target: { value: 'TICKET-42' } });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    expect(screen.queryByLabelText('env.KEY')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Номер тикета')).not.toBeInTheDocument();
  });

  it('requires an external gate adapter when the flow has multiple choices', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(fetchExternalGatePreflight).mockResolvedValue([{ node_id: 'approval', adapter_type: 'webhook',
      status: 'choice_required', active_adapters: [
        { id: 'adapter-a', display_name: 'Adapter A' }, { id: 'adapter-b', display_name: 'Adapter B', referenced_env_keys: ['ticket_number', 'branch'] },
      ] }]);
    vi.mocked(getBenchmark).mockResolvedValue({ ...definition,
      config: { ...definition.config, gateMode: 'MANUAL' } });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
    fireEvent.mouseDown(screen.getByText('Select adapter'));
    fireEvent.click(await screen.findByText('Adapter B'));
    expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled();
    expect(screen.getAllByLabelText('Номер тикета')).toHaveLength(1);
    expect(screen.queryByLabelText('env.branch')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /6.*Results/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateBenchmark).toHaveBeenCalledWith('benchmark', 0, expect.objectContaining({
      externalGateBindings: { approval: 'adapter-b' }, env: { ticket_number: 'TICKET-42' },
    })));
  });

  it('shows candidate-only launch sections without manual check buttons and saves a single adapter', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(fetchExternalGatePreflight).mockResolvedValue([{ node_id: 'approval', adapter_type: 'jenkins', status: 'ok',
      active_adapters: [{ id: 'jenkins', display_name: 'Jenkins CI', referenced_env_keys: ['branch'] }] }]);
    vi.mocked(fetchFlowVersion).mockResolvedValue({ flow_yaml: 'env_fields: [{key: ticket_number, title: Номер тикета, hint: "Например, PROJ-123"}]\nnodes:\n  - id: implement\n    type: ai\n    mcp_refs: [docs]\n    instruction: "Use ${env.ticket_number}"\n' });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    const section = await screen.findByRole('region', { name: 'Launch parameters for Flow 2 · Challenger' });
    expect(within(section).queryByRole('button')).not.toBeInTheDocument();
    expect(within(section).getByRole('heading', { name: 'MCP references' })).toBeInTheDocument();
    expect(within(section).getByRole('heading', { name: 'Challenger models' })).toBeInTheDocument();
    expect(await within(section).findByText('docs')).toBeInTheDocument();
    fireEvent.change(await within(section).findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    expect(await within(section).findByText('Jenkins CI')).toBeInTheDocument();
    expect(within(section).queryByLabelText('env.branch')).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    expect(preflightMcpRefs).toHaveBeenCalledWith('project', 'challenger', expect.any(AbortSignal), false);
    expect(preflightRunModels).toHaveBeenCalledWith('project', 'challenger', undefined, expect.any(AbortSignal), false);
    fireEvent.click(screen.getByRole('button', { name: /6.*Results/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateBenchmark).toHaveBeenCalledWith('benchmark', 0, expect.objectContaining({
      externalGateBindings: { approval: 'jenkins' },
    })));
  });

  it('blocks progress for missing adapters without a manual retry button', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(getBenchmark).mockResolvedValue({ ...definition,
      config: { ...definition.config, externalGateBindings: { approval: 'deleted' } } });
    vi.mocked(fetchExternalGatePreflight).mockResolvedValue([{ node_id: 'approval', adapter_type: 'jenkins',
      status: 'missing', active_adapters: [] }]);
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    expect(await screen.findByRole('alert')).toHaveTextContent('approval');
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Check adapters' })).not.toBeInTheDocument();
  });

  it('blocks progress while MCP is pending and when candidate refs are unavailable', async () => {
    await i18n.changeLanguage('en');
    let resolveMcp!: (issues: Awaited<ReturnType<typeof preflightMcpRefs>>) => void;
    vi.mocked(preflightMcpRefs).mockImplementationOnce(() => new Promise(resolve => { resolveMcp = resolve; }));
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
    await act(async () => { resolveMcp([{ node_id: 'implement', mcp_ref: 'docs', code: 'MCP_REF_NOT_FOUND' }]); });
    expect(await screen.findByRole('alert')).toHaveTextContent('implement → docs');
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
  });

  it('blocks progress when the candidate model preflight fails', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(preflightRunModels).mockRejectedValueOnce(new Error('Model catalog unavailable'));
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    expect(await screen.findByRole('alert')).toHaveTextContent('Model catalog unavailable');
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
  });
  it('restores and saves the candidate model independently of the judge model', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(getBenchmark).mockResolvedValue({ ...definition, config: { ...definition.config, runModel: 'other' } });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('Номер тикета'), { target: { value: 'TICKET-42' } });
    const model = await screen.findByRole('combobox', { name: 'Challenger model' });
    expect(await screen.findByText('Model Y (other)')).toBeInTheDocument();
    fireEvent.mouseDown(model);
    fireEvent.click(await screen.findByText('Model X (model)'));
    fireEvent.mouseDown(model);
    fireEvent.click(screen.getAllByText('Model Y (other)').at(-1)!);
    fireEvent.click(screen.getByRole('button', { name: /4.*Judge/ }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    expect(screen.getByText('Model X (model)')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /6.*Results/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateBenchmark).toHaveBeenCalledWith('benchmark', 0,
      expect.objectContaining({ runModel: 'other', judgeModel: 'model' })));
  });

});
