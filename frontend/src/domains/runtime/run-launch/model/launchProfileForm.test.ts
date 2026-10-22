import { describe, expect, it } from 'vitest';

import { applyLaunchProfileToForm } from './launchProfileForm';
import type { ProjectLaunchProfile } from '../api/launchProfilesApi';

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
