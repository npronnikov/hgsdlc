import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { buildHumanInputExecutionContextSyncContracts } from './humanInputArtifacts.js';

// Сценарий смоук-флоу: command-нода производит 6 run-scoped артефактов, human_input-нода
// объявляет редактируемыми только опросник (required) и Sample (optional). Синк подтягивает
// ВСЕ 6 upstream-артефактов, но недекларированные должны прийти read-only/необязательными.
function buildSmokeNodes(gateExecutionContext) {
  return [
    {
      id: 'cmd',
      data: {
        type: 'command',
        onSuccess: 'gate',
        producedArtifacts: [
          { scope: 'run', path: 'input/questionnaire.json' },
          { scope: 'run', path: 'src/demo/Sample.java' },
          { scope: 'run', path: 'docs/demo/diagram.mmd' },
          { scope: 'run', path: 'docs/demo/logo.svg' },
          { scope: 'run', path: 'docs/demo/notes.md' },
          { scope: 'run', path: 'docs/demo/schema.dbml' },
        ],
      },
    },
    {
      id: 'gate',
      data: { type: 'human_input', executionContext: gateExecutionContext },
    },
  ];
}

function syncedByPath(gateExecutionContext) {
  const contracts = buildHumanInputExecutionContextSyncContracts(buildSmokeNodes(gateExecutionContext));
  const synced = contracts.get('gate').syncedExecutionContext;
  return new Map(synced.map((entry) => [entry.path, entry]));
}

describe('buildHumanInputExecutionContextSyncContracts — opt-in editability', () => {
  it('недекларированные upstream-артефакты приходят read-only и необязательными', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'src/demo/Sample.java', modifiable: true, required: false },
    ]);

    // Синк подтянул все 6 upstream-артефактов.
    assert.equal(byPath.size, 6);

    // Недекларированные (preview) — modifiable:false, required:false → без зелёного маркера.
    for (const path of ['docs/demo/diagram.mmd', 'docs/demo/logo.svg', 'docs/demo/notes.md', 'docs/demo/schema.dbml']) {
      assert.equal(byPath.get(path).modifiable, false, `${path} должен быть read-only`);
      assert.equal(byPath.get(path).required, false, `${path} не должен быть обязательным`);
    }
  });

  it('явно объявленные modifiable/required сохраняются', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'src/demo/Sample.java', modifiable: true, required: false },
    ]);

    assert.equal(byPath.get('input/questionnaire.json').modifiable, true);
    assert.equal(byPath.get('input/questionnaire.json').required, true);
    assert.equal(byPath.get('src/demo/Sample.java').modifiable, true);
    assert.equal(byPath.get('src/demo/Sample.java').required, false);
  });

  it('явный modifiable:false у объявленного артефакта не поднимается синком в true', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'docs/demo/diagram.mmd', modifiable: false, required: false },
    ]);

    assert.equal(byPath.get('docs/demo/diagram.mmd').modifiable, false);
    assert.equal(byPath.get('docs/demo/diagram.mmd').required, false);
  });
});
