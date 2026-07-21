import { describe, it, expect } from 'vitest';

import { buildHumanInputExecutionContextSyncContracts } from './humanInputArtifacts';
import type { ExecutionContextEntry, FlowGraphNode, FlowNodeData } from './types';

// Сценарий смоук-флоу: command-нода производит 6 run-scoped артефактов, human_input-нода
// объявляет редактируемыми только опросник (required) и Sample (optional). Синк подтягивает
// ВСЕ 6 upstream-артефактов, но недекларированные должны прийти read-only/необязательными.
function buildSmokeNodes(gateExecutionContext: ExecutionContextEntry[]): FlowGraphNode[] {
  const cmdData: FlowNodeData = {
    type: 'command' as never,
    onSuccess: 'gate',
    producedArtifacts: [
      { scope: 'run', path: 'input/questionnaire.json' },
      { scope: 'run', path: 'src/demo/Sample.java' },
      { scope: 'run', path: 'docs/demo/diagram.mmd' },
      { scope: 'run', path: 'docs/demo/logo.svg' },
      { scope: 'run', path: 'docs/demo/notes.md' },
      { scope: 'run', path: 'docs/demo/schema.dbml' },
    ],
  };
  const gateData: FlowNodeData = {
    type: 'human_input' as never,
    executionContext: gateExecutionContext,
  };
  return [
    { id: 'cmd', data: cmdData } as FlowGraphNode,
    { id: 'gate', data: gateData } as FlowGraphNode,
  ];
}

function syncedByPath(
  gateExecutionContext: ExecutionContextEntry[],
): Map<string, ExecutionContextEntry> {
  const contracts = buildHumanInputExecutionContextSyncContracts(buildSmokeNodes(gateExecutionContext));
  const synced = contracts.get('gate')?.syncedExecutionContext ?? [];
  return new Map(synced.map((entry) => [entry.path ?? '', entry]));
}

describe('buildHumanInputExecutionContextSyncContracts — opt-in editability', () => {
  it('недекларированные upstream-артефакты приходят read-only и необязательными', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'src/demo/Sample.java', modifiable: true, required: false },
    ]);

    // Синк подтянул все 6 upstream-артефактов.
    expect(byPath.size).toBe(6);

    // Недекларированные (preview) — modifiable:false, required:false → без зелёного маркера.
    for (const path of [
      'docs/demo/diagram.mmd',
      'docs/demo/logo.svg',
      'docs/demo/notes.md',
      'docs/demo/schema.dbml',
    ]) {
      expect(byPath.get(path)?.modifiable, `${path} должен быть read-only`).toBe(false);
      expect(byPath.get(path)?.required, `${path} не должен быть обязательным`).toBe(false);
    }
  });

  it('явно объявленные modifiable/required сохраняются', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'src/demo/Sample.java', modifiable: true, required: false },
    ]);

    expect(byPath.get('input/questionnaire.json')?.modifiable).toBe(true);
    expect(byPath.get('input/questionnaire.json')?.required).toBe(true);
    expect(byPath.get('src/demo/Sample.java')?.modifiable).toBe(true);
    expect(byPath.get('src/demo/Sample.java')?.required).toBe(false);
  });

  it('явный modifiable:false у объявленного артефакта не поднимается синком в true', () => {
    const byPath = syncedByPath([
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'input/questionnaire.json', modifiable: true, required: true },
      { type: 'artifact_ref', node_id: 'cmd', scope: 'run', path: 'docs/demo/diagram.mmd', modifiable: false, required: false },
    ]);

    expect(byPath.get('docs/demo/diagram.mmd')?.modifiable).toBe(false);
    expect(byPath.get('docs/demo/diagram.mmd')?.required).toBe(false);
  });
});
