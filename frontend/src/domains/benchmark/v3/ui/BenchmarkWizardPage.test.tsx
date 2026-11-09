import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { BenchmarkWizardPage } from './BenchmarkWizardPage';
import { getJudgeDefaults } from '../api/benchmarkApi';
import { fetchExternalGatePreflight, fetchFlowDetails, preflightRunModels } from '@domains/runtime/run-launch/api/runLaunchApi';
import { querySkills, querySubagents } from '@domains/runtime/flow-editor/api';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('@domains/project/projects/api/projectsApi', () => ({ listProjects: vi.fn().mockResolvedValue([]) }));
vi.mock('@domains/runtime/run-launch/api/runLaunchApi', () => ({
  fetchExternalGatePreflight: vi.fn().mockResolvedValue([]),
  fetchFlows: vi.fn().mockResolvedValue([{ flow_id: 'challenger', canonical_name: 'challenger',
    coding_agent: 'qwen', status: 'published' }]),
  fetchFlowDetails: vi.fn().mockResolvedValue({ flow_yaml: 'nodes:\n  - type: ai\n    instruction: "Use ${env.ticket_number}"\n' }),
  preflightRunModels: vi.fn().mockResolvedValue({ available_models: [
    { model_id: 'model', name: 'Model X' }, { model_id: 'other', name: 'Model Y' },
  ], selected_model: 'model', defaulted_node_ids: [], unavailable_model_nodes: [] }),
}));
vi.mock('@domains/runtime/flow-editor/api', () => ({
  querySkills: vi.fn().mockResolvedValue([{ canonical: 'review@1', name: 'Review', version: '1',
    codingAgent: 'qwen', status: 'published', lifecycleStatus: 'active' }]),
  querySubagents: vi.fn().mockResolvedValue([{ canonical: 'security@1', name: 'Security', version: '1',
    codingAgent: 'qwen', status: 'published', lifecycleStatus: 'active' }]),
}));
vi.mock('../api/benchmarkApi', () => ({ getJudgeDefaults: vi.fn().mockResolvedValue({
  language: 'ru', instruction: '# Судья', schemaJson: '{}',
}) }));

describe('BenchmarkWizardPage localization', () => {
  beforeEach(() => {
    localStorage.removeItem('hgsdlc.benchmark.v3.wizard');
    vi.mocked(getJudgeDefaults).mockClear();
    vi.mocked(fetchExternalGatePreflight).mockReset().mockResolvedValue([]);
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

  it('uses catalog selectors and keeps the base text in collapsed sections', async () => {
    await i18n.changeLanguage('ru');
    localStorage.setItem('hgsdlc.benchmark.v3.wizard', JSON.stringify({
      projectId: 'project', referenceFlow: 'reference', challengerFlow: 'challenger', aliases: ['code'],
      gateMode: 'AUTOMATIC', judgeName: 'Judge', judgeModel: 'model', skills: [], subagents: [],
      additionalInstruction: '', additionalSchemaJson: '',
    }));
    render(<MemoryRouter><BenchmarkWizardPage /></MemoryRouter>);
    expect(await screen.findByText('Сценарий 1 · эталон')).toBeInTheDocument();
    const envInput = await screen.findByLabelText('env.ticket_number');
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeDisabled();
    fireEvent.change(envInput, { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeEnabled();
    expect(fetchFlowDetails).toHaveBeenCalledWith('challenger');
    fireEvent.click(screen.getByRole('button', { name: /Итоговый судья/ }));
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
    localStorage.setItem('hgsdlc.benchmark.v3.wizard', JSON.stringify({
      projectId: 'project', referenceFlow: 'reference', challengerFlow: 'challenger', aliases: ['code'],
      gateMode: 'MANUAL', judgeName: 'Judge', judgeModel: 'model', skills: [], subagents: [],
      additionalInstruction: '', additionalSchemaJson: '',
    }));
    render(<MemoryRouter><BenchmarkWizardPage /></MemoryRouter>);
    fireEvent.change(await screen.findByLabelText('env.ticket_number'), { target: { value: 'TICKET-42' } });
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
    fireEvent.mouseDown(screen.getByText('Select adapter'));
    fireEvent.click(await screen.findByText('Adapter B'));
    expect(screen.getByRole('button', { name: 'Continue' })).toBeEnabled();
  });
});
