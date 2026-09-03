/**
 * useRunLaunchPrefill.composed — регрессионный тест порядка эффектов:
 * НАСТОЯЩИЙ useRunLaunchForm (сбрасывающие эффекты + префилл последним хуком)
 * + зарегистрированные Form.Item-ы. Проверяет сабмит-семантику:
 * validateFields() возвращает repository_aliases подмножеством исходника
 * и branch-оверрайды (панель открыта префиллом), значения не затёрты сбросами.
 */

import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { Form, Input, Select } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import type { PipelineFlow, PipelineProject } from '@domains/project/pipeline';
import {
  fetchFlowDetails,
  fetchFlows,
  fetchOutboundHooks,
  fetchProjects,
  fetchRunLaunchParams,
  fetchRuntimeSettings,
} from '../api';
import { ParamsSection } from '../ui/ParamsSection';
import type { UseRunLaunchResult } from '../hooks';
import { useRunLaunchForm } from './useRunLaunchForm';
import type { UseRunLaunchFormResult } from './useRunLaunchForm.types';
import type { RunLaunchParams } from '../model';

vi.mock('../api', () => ({
  fetchProjects: vi.fn(),
  fetchFlows: vi.fn(),
  fetchFlowDetails: vi.fn(),
  fetchRuntimeSettings: vi.fn(),
  fetchOutboundHooks: vi.fn(),
  fetchRunLaunchParams: vi.fn(),
  createRun: vi.fn(),
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    message: {
      info: vi.fn(),
      warning: vi.fn(),
      error: vi.fn(),
      errorFrom: vi.fn(),
    },
  };
});

import { message } from '@shared/index';

const PROJECT: PipelineProject = {
  id: 'project-1',
  name: 'Project One',
  status: 'active',
  scm_provider_id: 'provider-1',
  repositories: [
    { alias: 'main', repo_url: 'git://example/main', default_branch: 'main' },
    { alias: 'api', repo_url: 'git://example/api', default_branch: 'main' },
  ],
};

const FLOW: PipelineFlow = {
  flow_id: 'flow-1',
  canonical_name: 'flow-1@1.0',
  status: 'published',
  lifecycle_status: 'active',
};

const FLOW_DETAILS: PipelineFlow = {
  flow_id: 'flow-1',
  canonical_name: 'flow-1@1.0',
  multirepository: false,
  flow_yaml: 'start_node_id: n1\nmultirepository: false\nnodes:\n  - id: n1\n    kind: ai\n',
};

const LAUNCH_PARAMS: RunLaunchParams = {
  run_id: 'run-1',
  project_id: 'project-1',
  flow_canonical_name: 'flow-1@1.0',
  flow_id: 'flow-1',
  feature_request: 'Repeat me',
  ai_session_mode: 'shared_run_session',
  publish_mode: 'branch',
  gate_mode: 'require_all_gates',
  pr_commit_strategy: null,
  run_model: null,
  debug_mode: false,
  env: { TEAM: 'core' },
  outbound_hooks: ['hook-1'],
  repository_aliases: ['main'],
  flow_repository_alias: 'main',
  repository_branch_overrides: { main: 'develop' },
  repository_alias_mapping: null,
  user_files: ['.hgsdlc/user_ctx/notes.txt'],
};

interface VmHolder {
  current: UseRunLaunchFormResult | null;
}

function ComposedProbe({ holder }: { holder: VmHolder }): JSX.Element {
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [selectedFlowId, setSelectedFlowId] = useState<string | null>(null);
  const [, setSelectedFlowCanonical] = useState<string | null>(null);
  const vm = useRunLaunchForm({
    selectedProjectId,
    setSelectedProjectId,
    selectedFlowId,
    setSelectedFlowId,
    setSelectedFlowCanonical,
  });
  holder.current = vm;
  return (
    <Form form={vm.form} layout="vertical">
      <ParamsSection vm={vm as unknown as UseRunLaunchResult} />
      <Form.Item name="repository_aliases">
        <Select mode="multiple" options={vm.selectedProjectRepositoryOptions} />
      </Form.Item>
      <Form.Item name="flow_repository_alias" hidden>
        <Input />
      </Form.Item>
      {vm.branchOverridesOpen && (
        <Form.Item name={['repository_branch_overrides', 'main']}>
          <Input />
        </Form.Item>
      )}
    </Form>
  );
}

describe('useRunLaunchPrefill composed with useRunLaunchForm', () => {
  beforeEach(() => {
    vi.mocked(fetchProjects).mockResolvedValue([PROJECT]);
    vi.mocked(fetchFlows).mockResolvedValue([FLOW]);
    vi.mocked(fetchFlowDetails).mockResolvedValue(FLOW_DETAILS);
    vi.mocked(fetchRuntimeSettings).mockResolvedValue(null);
    vi.mocked(fetchOutboundHooks).mockResolvedValue([
      { id: 'hook-1', name: 'Deploy', event: 'RUN_COMPLETED' },
    ]);
    vi.mocked(fetchRunLaunchParams).mockResolvedValue(LAUNCH_PARAMS);
    // usePublishModes ходит напрямую через apiRequest → GET /settings/publish-modes
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(
          JSON.stringify({
            status: 'ok',
            data: {
              options: [
                { code: 'branch', label: 'branch', enabled: true },
                { code: 'direct_push', label: 'direct_push', enabled: true },
              ],
            },
          }),
          { status: 200, headers: { 'content-type': 'application/json' } },
        ),
      ),
    );
    vi.mocked(message.info).mockClear();
    vi.mocked(message.warning).mockClear();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  it('prefill survives form resets and reaches validateFields', async () => {
    const holder: VmHolder = { current: null };
    render(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <ComposedProbe holder={holder} />
      </MemoryRouter>,
    );

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    await waitFor(() => expect(holder.current?.branchOverridesOpen).toBe(true));

    const values = await holder.current!.form.validateFields();
    expect(values.repository_aliases).toEqual(['main']);
    expect(values.repository_branch_overrides).toEqual({ main: 'develop' });
    expect(values.flow_repository_alias).toBe('main');
    expect(values.feature_request).toBe('Repeat me');
    expect(holder.current!.form.getFieldValue('env')).toEqual({ TEAM: 'core' });
    expect(holder.current!.launchConfig.flow?.flow_id).toBe('flow-1');
    expect(message.warning).not.toHaveBeenCalled();
  });

  it('prefills prev_user_files as a hint and keeps the upload empty', async () => {
    const holder: VmHolder = { current: null };
    render(
      <MemoryRouter initialEntries={['/run-launch?retryRunId=run-1']}>
        <ComposedProbe holder={holder} />
      </MemoryRouter>,
    );

    await waitFor(() => expect(message.info).toHaveBeenCalled());
    expect(await screen.findByText(
      'Attached in the source run: notes.txt — re-attach the source files to include them in the new run',
    )).toBeInTheDocument();

    const values = await holder.current!.form.validateFields();
    expect(values.prev_user_files).toEqual(['.hgsdlc/user_ctx/notes.txt']);
    expect(values.user_files).toBeUndefined();
  });
});
