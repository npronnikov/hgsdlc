import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from './flowRepositoryAliases.js';
import { buildRepositoryLaunchPayload } from './repositoryLaunch.js';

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

    assert.deepEqual(extractFlowRepositoryAliases(flow), ['backend', 'docs', 'frontend']);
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

  it('builds identity mapping when flow and project aliases match', () => {
    const mapping = buildRepositoryAliasMapping({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'backend', 'frontend'],
    });

    assert.deepEqual(mapping, {
      backend: 'backend',
      frontend: 'frontend',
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
    assert.deepEqual(state.contextOnlyAliases, ['docs']);
    assert.deepEqual(state.missingFlowAliases, []);
  });

  it('requires explicit mapping when selected aliases do not match flow aliases', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend', 'frontend'],
      selectedAliases: ['main', 'api', 'ui'],
      mapping: {},
    });

    assert.equal(state.launchable, false);
    assert.deepEqual(state.effectiveMapping, {});
    assert.deepEqual(state.missingFlowAliases, ['backend', 'frontend']);
    assert.deepEqual(state.contextOnlyAliases, ['api', 'ui']);
  });

  it('accepts explicit mapping and leaves unmapped selected repositories as context only', () => {
    const state = buildRepositoryMappingState({
      flowAliases: ['backend'],
      selectedAliases: ['main', 'api', 'docs'],
      mapping: { backend: 'api' },
    });

    assert.equal(state.launchable, true);
    assert.deepEqual(state.effectiveMapping, { backend: 'api' });
    assert.deepEqual(state.contextOnlyAliases, ['docs']);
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
});
