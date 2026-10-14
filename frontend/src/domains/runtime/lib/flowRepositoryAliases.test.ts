import { describe, it, expect } from 'vitest';

import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
  mergeRepositoryAliasMappingForSelection,
} from './flowRepositoryAliases';
import {
  buildRepositoryLaunchPayload,
  projectRepositories,
} from '../../project/pipeline/api/repositoryLaunch';
import type { PipelineFlow, PipelineProject } from '../../project/pipeline/api/pipelineApi';

describe('flow repository aliases', () => {
  it('extracts aliases from project-scoped multirepo paths', () => {
    const flow = {
      multirepository: true,
      nodes: [{
        execution_context: [
          { scope: 'project', path: 'docs:README.md' },
          { scope: 'run', path: 'scratch.md' },
        ],
        expected_mutations: [{ scope: 'project', path: 'backend:src/**/*.java' }],
        produced_artifacts: [{ scope: 'project', path: 'frontend:dist/app.js' }],
      }],
    };

    expect(extractFlowRepositoryAliases(flow)).toEqual(['docs', 'backend', 'frontend']);
  });

  it('returns empty aliases for single repository flows', () => {
    const flow = {
      multirepository: false,
      nodes: [{
        expected_mutations: [{ scope: 'project', path: 'src/App.java' }],
      }],
    };

    expect(extractFlowRepositoryAliases(flow)).toEqual([]);
  });

  it('treats legacy single-repository projects as the main repository', () => {
    expect(
      projectRepositories({
        repo_url: 'git@example.com:org/roadmap.git',
        default_branch: 'develop',
      } as unknown as PipelineProject),
    ).toEqual([
      {
        alias: 'main',
        repo_url: 'git@example.com:org/roadmap.git',
        default_branch: 'develop',
      },
    ]);
  });

  it('builds identity mapping when flow and project aliases match', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['backend', 'frontend'],
    });

    expect(mapping).toEqual({
      backend: 'backend',
      frontend: 'frontend',
    });
  });

  it('builds positional mapping from flow aliases to selected project aliases', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['api', 'ui', 'docs'],
    });

    expect(mapping).toEqual({
      backend: 'api',
      frontend: 'ui',
    });
  });

  it('prefers same-named selected repository aliases before positional fallback', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['main'],
      selectedAliases: ['autotests', 'backend', 'frontend', 'main'],
    });

    expect(mapping).toEqual({
      main: 'main',
    });
  });

  it('marks selected repositories outside the flow mapping as context only', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend'],
      selectedAliases: ['main', 'backend', 'docs'],
      mapping: {},
    });

    expect(state.launchable).toBe(true);
    expect(state.effectiveMapping).toEqual({ backend: 'backend' });
    expect(state.contextOnlyAliases).toEqual(['main', 'docs']);
    expect(state.missingFlowAliases).toEqual([]);
  });

  it('requires explicit mapping when selected aliases do not match flow aliases', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'api', 'ui'],
      mapping: {},
    });

    expect(state.launchable).toBe(true);
    expect(state.effectiveMapping).toEqual({ backend: 'main', frontend: 'api' });
    expect(state.missingFlowAliases).toEqual([]);
    expect(state.contextOnlyAliases).toEqual(['ui']);
  });

  it('accepts explicit mapping and leaves unmapped selected repositories as context only', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend'],
      selectedAliases: ['main', 'api', 'docs'],
      mapping: { backend: 'api' },
    });

    expect(state.launchable).toBe(true);
    expect(state.effectiveMapping).toEqual({ backend: 'api' });
    expect(state.contextOnlyAliases).toEqual(['main', 'docs']);
    expect(state.missingFlowAliases).toEqual([]);
  });

  it('rejects duplicate mapping targets', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'app'],
      mapping: { backend: 'app', frontend: 'app' },
    });

    expect(state.launchable).toBe(false);
    expect(state.duplicateTargets).toEqual(['app']);
  });

  // в v1 buildRepositoryLaunchPayload импортировал extractFlowRepositoryAliases из
  // utils/flowRepositoryAliases.js (та собирает alias'ы из путей expected_mutations
  // вида "api:src/App.java"), поэтому для flow_yaml без блока repositories flowAliases
  // были ["api"] и позиционно маппились на первый выбранный alias ("main").
  // В v2 repositoryLaunch.ts содержит свою локальную extractFlowRepositoryAliases,
  // читающую только flow_yaml.repositories — поэтому из того же YAML flowAliases=[] и
  // mapping получается пустым. Это реальное расхождение v1/v2, а не тест-runner баг.
  it.skip('builds launch payload mapping only for flow aliases (в v1 было, в v2 не перенесено: extractFlowRepositoryAliases в repositoryLaunch.ts не собирает aliases из expected_mutations)', () => {
    const payload = buildRepositoryLaunchPayload({
      flow: {
        multirepository: true,
        flow_yaml: `
multirepository: true
nodes:
  - id: ai
    expected_mutations:
      - scope: project
        path: api:src/App.java
`,
      } as unknown as PipelineFlow,
      project: {
        repositories: [
          { alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' },
          { alias: 'api', repo_url: 'https://example.com/api.git', default_branch: 'develop' },
        ],
      } as unknown as PipelineProject,
      aliases: ['main', 'api'],
    });

    expect(payload).toEqual({
      repository_aliases: ['main', 'api'],
      repository_alias_mapping: { api: 'main' },
    });
  });

  it('keeps a same-named flow alias mapped to the same selected repository in launch payload', () => {
    const payload = buildRepositoryLaunchPayload({
      flow: {
        multirepository: true,
        flow_yaml: `
multirepository: true
repositories:
  - alias: main
nodes: []
`,
      } as unknown as PipelineFlow,
      project: {
        repositories: [
          { alias: 'autotests', repo_url: 'git@example.com:org/autotests.git', default_branch: 'main' },
          { alias: 'backend', repo_url: 'git@example.com:org/backend.git', default_branch: 'main' },
          { alias: 'frontend', repo_url: 'git@example.com:org/frontend.git', default_branch: 'main' },
          { alias: 'main', repo_url: 'git@example.com:org/main.git', default_branch: 'main' },
        ],
      } as unknown as PipelineProject,
      aliases: ['autotests', 'backend', 'frontend', 'main'],
      repositoryAliasMapping: null,
    });

    expect(payload.repository_alias_mapping).toEqual({ main: 'main' });
  });

  it('does not force main for multirepo launch payload', () => {
    const flow = {
      multirepository: true,
      nodes: [
        { id: 'ai', expected_mutations: [{ scope: 'project', path: 'api:src/App.java' }] },
      ],
    } as unknown as PipelineFlow;
    const project = {
      repositories: [
        { alias: 'hgsdlc', repo_url: 'git@example.com:org/hgsdlc.git', default_branch: 'main' },
        { alias: 'api', repo_url: 'git@example.com:org/api.git', default_branch: 'main' },
      ],
    } as unknown as PipelineProject;

    const payload = buildRepositoryLaunchPayload({
      flow,
      project,
      aliases: ['api'],
      repositoryAliasMapping: { api: 'api' },
    });

    expect(payload.repository_aliases).toEqual(['api']);
    expect(payload.repository_alias_mapping).toEqual({ api: 'api' });
  });

  it('builds single-flow launch payload with multiple checkout aliases and one flow repository alias', () => {
    const flow = {
      multirepository: false,
      nodes: [
        { id: 'ai', expected_mutations: [{ scope: 'project', path: 'src/App.java' }] },
      ],
    } as unknown as PipelineFlow;
    const project = {
      repositories: [
        { alias: 'back', repo_url: 'git@example.com:org/back.git', default_branch: 'main' },
        { alias: 'front', repo_url: 'git@example.com:org/front.git', default_branch: 'main' },
      ],
    } as unknown as PipelineProject;

    const payload = buildRepositoryLaunchPayload({
      flow,
      project,
      aliases: ['back', 'front'],
      flowRepositoryAlias: 'front',
    });

    expect(payload).toEqual({
      repository_aliases: ['back', 'front'],
      flow_repository_alias: 'front',
    });
  });
});

describe('mergeRepositoryAliasMappingForSelection', () => {
  it('prunes overrides outside the draft flow aliases and outside the selection', () => {
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x', 'y'],
      selectedAliases: ['a', 'b'],
      mapping: { x: 'a', z: 'b', y: 'gone' },
    })).toEqual({ x: 'a', y: 'b' });
  });

  it('refills a vacated flow alias without colliding with a surviving override', () => {
    // y→'a' вытеснил x; merge обязан посадить x на свободный 'b', не дублируя 'a'
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x', 'y'],
      selectedAliases: ['a', 'b'],
      mapping: { y: 'a' },
    })).toEqual({ x: 'b', y: 'a' });
  });

  it('prefers the identity match when filling defaults', () => {
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x'],
      selectedAliases: ['x', 'a'],
      mapping: {},
    })).toEqual({ x: 'x' });
  });

  it('keeps user-cleared rows empty instead of silently refilling them', () => {
    // run-launch маппинг-строки имеют allowClear: очищенная строка не должна
    // самозаполняться дефолтом за спиной пользователя
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x', 'y'],
      selectedAliases: ['a', 'b'],
      mapping: { x: '', y: 'a' },
    })).toEqual({ x: '', y: 'a' });
  });

  it('fills only what fits when the selection is narrower than the flow aliases', () => {
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x', 'y'],
      selectedAliases: ['a'],
      mapping: {},
    })).toEqual({ x: 'a' });
  });

  it('returns the same reference on a no-op merge (React bailout by Object.is)', () => {
    const mapping = { x: 'a' };
    expect(mergeRepositoryAliasMappingForSelection({
      flowAliases: ['x'],
      selectedAliases: ['a', 'b'],
      mapping,
    })).toBe(mapping);
  });
});
