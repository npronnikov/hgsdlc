import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { BenchmarkWizardPage } from './BenchmarkWizardPage';
import { copyBasket, createBenchmark, getBenchmark, getJudgeDefaults, launchBenchmark, listSources,
  removeBasketCase, updateBenchmark,
  type BenchmarkDefinition } from '../api/benchmarkApi';
import { fetchExternalGatePreflight, preflightRunModels } from '@domains/runtime/run-launch/api/runLaunchApi';
import { fetchFlowVersion, fetchVersions, querySkills, querySubagents } from '@domains/runtime/flow-editor/api';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('@domains/project/projects/api/projectsApi', () => ({ listProjects: vi.fn().mockResolvedValue([]) }));
vi.mock('@domains/runtime/run-launch/api/runLaunchApi', () => ({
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
  fetchFlowVersion: vi.fn().mockResolvedValue({ flow_yaml: 'nodes:\n  - type: ai\n    instruction: "Use ${env.ticket_number}"\n' }),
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
    vi.mocked(fetchFlowVersion).mockReset().mockResolvedValue({ flow_yaml: 'nodes:\n  - type: ai\n    instruction: "Use ${env.ticket_number}"\n' });
  });

  it('copies saved cases before changing the basket in the editor', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(listSources).mockResolvedValue([{ runId: 'source', featureRequest: 'Feature',
      finishedAt: '2026-11-09T09:00:00Z', flow: 'reference', aliases: ['code'], protectedRun: true }]);
    vi.mocked(copyBasket).mockResolvedValue({ ...definition.basket, id: 'basket-copy',
      cases: [{ ...definition.basket.cases[0]!, id: 'case-copy' }] });
    vi.mocked(removeBasketCase).mockResolvedValue({ ...definition.basket, id: 'basket-copy', cases: [] });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('env.ticket_number'), { target: { value: 'TICKET-42' } });
    await waitFor(() => expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    fireEvent.click(await screen.findByRole('checkbox'));

    await waitFor(() => expect(copyBasket).toHaveBeenCalledWith('basket'));
    expect(removeBasketCase).toHaveBeenCalledWith('basket-copy', 'case-copy');
  });

  it('saves benchmark configuration without creating a run', async () => {
    await i18n.changeLanguage('en');
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('env.ticket_number'), { target: { value: 'TICKET-42' } });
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

    fireEvent.mouseDown(screen.getAllByRole('combobox')[2]!);
    expect(await screen.findByText('challenger · challenger@2')).toBeInTheDocument();
    expect(screen.getAllByText('challenger · challenger@3 (Draft)')).toHaveLength(2);
    expect(screen.queryByText('challenger · challenger@1')).not.toBeInTheDocument();
  });

  it('uses catalog selectors and keeps the base text in collapsed sections', async () => {
    await i18n.changeLanguage('ru');
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    expect(await screen.findByText('Сценарий 1 · эталон')).toBeInTheDocument();
    const envInput = await screen.findByLabelText('env.ticket_number');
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
    expect(screen.queryByText('# Судья')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('Базовая инструкция'));
    expect(screen.getByText('# Судья')).toBeInTheDocument();
    expect(screen.queryByText('{}')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('Базовая JSON-схема'));
    expect(screen.getByText('{}')).toBeInTheDocument();
  });

  it('requires an external gate adapter when the flow has multiple choices', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(fetchExternalGatePreflight).mockResolvedValue([{ node_id: 'approval', adapter_type: 'webhook',
      status: 'choice_required', active_adapters: [
        { id: 'adapter-a', display_name: 'Adapter A' }, { id: 'adapter-b', display_name: 'Adapter B' },
      ] }]);
    vi.mocked(getBenchmark).mockResolvedValue({ ...definition,
      config: { ...definition.config, gateMode: 'MANUAL' } });
    render(<MemoryRouter initialEntries={['/benchmark/new?benchmarkId=benchmark']}><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('env.ticket_number'), { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
    fireEvent.mouseDown(screen.getByText('Select adapter'));
    fireEvent.click(await screen.findByText('Adapter B'));
    expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled();
  });
});
