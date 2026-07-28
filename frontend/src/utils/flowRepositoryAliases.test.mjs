import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from './flowRepositoryAliases.js';
import { buildRepositoryLaunchPayload, projectRepositories } from './repositoryLaunch.js';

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

    assert.deepEqual(extractFlowRepositoryAliases(flow), ['docs', 'backend', 'frontend']);
  });

  it('returns empty aliases for single repository flows', () => {
    const flow = {
      multirepository: false,
      nodes: [{
        expected_mutations: [{ scope: 'project', path: 'src/App.java' }],
      }],
    };

    assert.deepEqual(extractFlowRepositoryAliases(flow), []);
  });

  it('treats legacy single-repository projects as the main repository', () => {
    assert.deepEqual(projectRepositories({
      repo_url: 'git@example.com:org/roadmap.git',
      default_branch: 'develop',
    }), [{
      alias: 'main',
      repo_url: 'git@example.com:org/roadmap.git',
      default_branch: 'develop',
    }]);
  });

  it('builds identity mapping when flow and project aliases match', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['backend', 'frontend'],
    });

    assert.deepEqual(mapping, {
      backend: 'backend',
      frontend: 'frontend',
    });
  });

  it('builds positional mapping from flow aliases to selected project aliases', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['api', 'ui', 'docs'],
    });

    assert.deepEqual(mapping, {
      backend: 'api',
      frontend: 'ui',
    });
  });

  it('prefers same-named selected repository aliases before positional fallback', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['main'],
      selectedAliases: ['autotests', 'backend', 'frontend', 'main'],
    });

    assert.deepEqual(mapping, {
      main: 'main',
    });
  });

  it('marks selected repositories outside the flow mapping as context only', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend'],
      selectedAliases: ['main', 'backend', 'docs'],
      mapping: {},
    });

    assert.equal(state.launchable, true);
    assert.deepEqual(state.effectiveMapping, { backend: 'backend' });
    assert.deepEqual(state.contextOnlyAliases, ['main', 'docs']);
    assert.deepEqual(state.missingFlowAliases, []);
  });

  it('requires explicit mapping when selected aliases do not match flow aliases', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'api', 'ui'],
      mapping: {},
    });

    assert.equal(state.launchable, true);
    assert.deepEqual(state.effectiveMapping, { backend: 'main', frontend: 'api' });
    assert.deepEqual(state.missingFlowAliases, []);
    assert.deepEqual(state.contextOnlyAliases, ['ui']);
  });

  it('accepts explicit mapping and leaves unmapped selected repositories as context only', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend'],
      selectedAliases: ['main', 'api', 'docs'],
      mapping: { backend: 'api' },
    });

    assert.equal(state.launchable, true);
    assert.deepEqual(state.effectiveMapping, { backend: 'api' });
    assert.deepEqual(state.contextOnlyAliases, ['main', 'docs']);
    assert.deepEqual(state.missingFlowAliases, []);
  });

  it('rejects duplicate mapping targets', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'app'],
      mapping: { backend: 'app', frontend: 'app' },
    });

    assert.equal(state.launchable, false);
    assert.deepEqual(state.duplicateTargets, ['app']);
  });

  it('builds launch payload mapping only for flow aliases', () => {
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
      },
      project: {
        repositories: [
          { alias: 'main', repo_url: 'https://example.com/main.git', default_branch: 'main' },
          { alias: 'api', repo_url: 'https://example.com/api.git', default_branch: 'develop' },
        ],
      },
      aliases: ['main', 'api'],
    });

    assert.deepEqual(payload, {
      repository_aliases: ['main', 'api'],
      repository_alias_mapping: { api: 'api' },
    });
  });

  it('does not force main for multirepo launch payload', () => {
    const flow = {
      multirepository: true,
      nodes: [
        { id: 'ai', expected_mutations: [{ scope: 'project', path: 'api:src/App.java' }] },
      ],
    };
    const project = {
      repositories: [
        { alias: 'hgsdlc', repo_url: 'git@example.com:org/hgsdlc.git', default_branch: 'main' },
        { alias: 'api', repo_url: 'git@example.com:org/api.git', default_branch: 'main' },
      ],
    };

    const payload = buildRepositoryLaunchPayload({
      flow,
      project,
      aliases: ['api'],
      repositoryAliasMapping: { api: 'api' },
    });

    assert.deepEqual(payload.repository_aliases, ['api']);
    assert.deepEqual(payload.repository_alias_mapping, { api: 'api' });
  });

  it('builds single-flow launch payload with multiple checkout aliases and one flow repository alias', () => {
    const flow = {
      multirepository: false,
      nodes: [
        { id: 'ai', expected_mutations: [{ scope: 'project', path: 'src/App.java' }] },
      ],
    };
    const project = {
      repositories: [
        { alias: 'back', repo_url: 'git@example.com:org/back.git', default_branch: 'main' },
        { alias: 'front', repo_url: 'git@example.com:org/front.git', default_branch: 'main' },
      ],
    };

    const payload = buildRepositoryLaunchPayload({
      flow,
      project,
      aliases: ['back', 'front'],
      flowRepositoryAlias: 'front',
    });

    assert.deepEqual(payload, {
      repository_aliases: ['back', 'front'],
      flow_repository_alias: 'front',
    });
  });
});
