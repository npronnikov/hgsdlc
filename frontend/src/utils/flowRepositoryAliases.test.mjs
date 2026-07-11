import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildRepositoryAliasMapping,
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
