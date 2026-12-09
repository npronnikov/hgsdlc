// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createRun, fileToBase64 } from './api/runLaunchApi';
import type { ProjectLaunchProfile } from './api/launchProfilesApi';
import { applyLaunchProfileToForm } from './model/launchProfileForm';
import type { RunLaunchFormValues } from './model';

const mocks = vi.hoisted(() => ({ postRun: vi.fn() }));

vi.mock('@domains/runtime/lib', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/runtime/lib')>();
  return { ...actual, postRun: mocks.postRun };
});

describe('runLaunchApi.test', () => {
function decodeBase64(value: string): string {
  return atob(value);
}

describe('fileToBase64', () => {
  it('round-trips a real File through base64 without the data-URL prefix', async () => {
    const file = new File(['hello attachments'], 'spec.md');

    const encoded = await fileToBase64(file);

    expect(encoded).not.toContain(',');
    expect(decodeBase64(encoded)).toBe('hello attachments');
  });

  it('encodes UTF-8 bytes for non-ASCII content', async () => {
    const file = new File(['привет'], 'notes.txt');

    const encoded = await fileToBase64(file);

    expect(new TextDecoder().decode(Uint8Array.from(decodeBase64(encoded), (c) => c.charCodeAt(0))))
      .toBe('привет');
  });
});

describe('createRun user_files payload', () => {
  let capturedBody: Record<string, unknown> | undefined;

  beforeEach(() => {
    vi.clearAllMocks();
    capturedBody = undefined;
    mocks.postRun.mockImplementation((body: Record<string, unknown>) => {
      capturedBody = body;
      return Promise.resolve({ run_id: 'run-1' });
    });
  });

  it('launches without a per-run webhook selection', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Do work' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody).not.toHaveProperty('outbound_hooks');
  });

  it('sends the versioned model confirmation only when preflight supplied one', async () => {
    const args = {
      values: { project_id: 'project-1', feature_request: 'Do work' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    };
    const catalog = { schema_version: 1, profile_key: 'v1:' + 'a'.repeat(64), catalog_revision: 3 } as const;

    await createRun({ ...args, modelCatalogConfirmation: catalog });
    expect(capturedBody).toHaveProperty('model_catalog_confirmation', catalog);

    await createRun(args);
    expect(capturedBody).not.toHaveProperty('model_catalog_confirmation');
  });

  it('preserves local publication mode in the launch request', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Analyze sources', publish_mode: 'local' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.publish_mode).toBe('local');
  });

  it('sends PR publication without a commit strategy', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Do work', publish_mode: 'pr' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.publish_mode).toBe('pr');
    expect(capturedBody).not.toHaveProperty('pr_commit_strategy');
  });

  it('sends name and non-empty base64 content per file', async () => {
    const values = {
      project_id: 'project-1',
      feature_request: 'Do work',
      user_files: [{ uid: 'u1', name: 'spec.md', originFileObj: new File(['file body'], 'spec.md') }],
    } as RunLaunchFormValues;

    await createRun({
      values,
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(mocks.postRun).toHaveBeenCalledTimes(1);
    const userFiles = (capturedBody?.user_files ?? []) as {
      name: string;
      content_base64: string;
    }[];
    expect(userFiles).toHaveLength(1);
    expect(userFiles[0]?.name).toBe('spec.md');
    expect(userFiles[0]?.content_base64).toMatch(/^[A-Za-z0-9+/]+={0,2}$/);
    expect(decodeBase64(userFiles[0]?.content_base64 ?? '')).toBe('file body');
  });

  it('replays the bytes and idempotency key of the first launch after a lost response', async () => {
    const values = {
      project_id: 'project-1',
      feature_request: 'Original request',
      user_files: [{ uid: 'u1', name: 'spec.md', originFileObj: new File(['first'], 'spec.md') }],
    } as RunLaunchFormValues;
    const args = { values, selectedFlowCanonical: 'flow@1.0', launchFlow: null, project: null, aliasMapping: {} };
    const submission = { requestKey: 'first-submission' };
    mocks.postRun.mockRejectedValueOnce(new TypeError('Fetch failed'));
    await expect(createRun(args, submission)).rejects.toThrow('Fetch failed');
    values.feature_request = 'Edited request';
    values.user_files = [{ uid: 'u2', name: 'spec.md', originFileObj: new File(['second'], 'spec.md') }] as RunLaunchFormValues['user_files'];

    await createRun(args, submission);

    const [firstBody, firstKey] = mocks.postRun.mock.calls[0] ?? [];
    const [secondBody, secondKey] = mocks.postRun.mock.calls[1] ?? [];
    expect(firstKey).toBe('first-submission');
    expect(secondKey).toBe(firstKey);
    expect(secondBody).toBe(firstBody);
    const payload = JSON.parse(firstBody);
    expect(payload.feature_request).toBe('Original request');
    expect(decodeBase64(payload.user_files[0].content_base64)).toBe('first');
  });

  it('sends an empty user_files list when the form carries no files', async () => {
    const values = {
      project_id: 'project-1',
      feature_request: 'Do work',
    } as RunLaunchFormValues;

    await createRun({
      values,
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.user_files).toEqual([]);
  });
});
});

describe('launchProfileForm.test', () => {
const profile = {
  id: 'p1',
  project_id: 'proj',
  project_name: 'Trio Project',
  name: 'Ночная сборка',
  flow_canonical_name: 'flow@1.0',
  flow_repository_alias: 'artifacts',
  publish_mode: 'pr',
  gate_mode: 'require_all_gates',
  external_gate_bindings: { 'gate-a': 'jenkins@ci' },
  flow_status: 'ok',
  repository_alias_status: 'ok',
  bindings_health: [],
  created_by: 'tester',
  created_at: '2026-10-20T10:00:00Z',
  updated_at: '2026-10-20T10:00:00Z',
  resource_version: 3,
  shared_with_product_owner: false,
  product_owner_repository_alias: null,
} as ProjectLaunchProfile;

describe('applyLaunchProfileToForm', () => {
  it('explicit selection replaces launch fields, including manual choices', () => {
    const patches: Record<string, unknown>[] = [];
    const form = {
      setFieldsValue: (patch: Record<string, unknown>) => patches.push(patch),
    } as unknown as Parameters<typeof applyLaunchProfileToForm>[0];

    const applied = applyLaunchProfileToForm(form, profile);

    expect(applied).toEqual(
      expect.arrayContaining(['publish_mode', 'gate_mode', 'flow_repository_alias', 'external_gate_bindings']),
    );
    const patch = patches[0]!;
    expect(patch.publish_mode).toBe('pr');
    expect(patch.gate_mode).toBe('require_all_gates');
    expect(patch.flow_repository_alias).toBe('artifacts');
    expect(patch.external_gate_bindings).toEqual({ 'gate-a': 'jenkins@ci' });
  });

  it('profile without artifacts repo does not touch flow_repository_alias or task fields', () => {
    const patches: Record<string, unknown>[] = [];
    const form = {
      setFieldsValue: (patch: Record<string, unknown>) => patches.push(patch),
    } as unknown as Parameters<typeof applyLaunchProfileToForm>[0];

    applyLaunchProfileToForm(form, { ...profile, flow_repository_alias: null });

    expect(patches[0]).not.toHaveProperty('flow_repository_alias');
    // задача — не часть конфигурации: ни описание, ни файлы не подставляются
    expect(patches[0]).not.toHaveProperty('feature_request');
    expect(patches[0]).not.toHaveProperty('user_files');
  });
});
});
