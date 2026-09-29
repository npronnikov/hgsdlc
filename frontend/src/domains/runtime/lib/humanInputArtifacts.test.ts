import { describe, it, expect } from 'vitest';

import {
  buildHumanInputArtifactContracts,
  buildHumanInputExecutionContextSyncContracts,
  syncHumanInputManagedOutputs,
} from './humanInputArtifacts';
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

// Регрессия: ИИ-нода ведёт в human_input своим маршрутом (on_clarify), а не on_success.
// Раньше predecessor-поиск видел только стандартные переходы → sync при открытии
// сценария молча стирал execution_context у human_input, после чего валидатор
// блокировал сохранение («требует записей execution_context типа artifact_ref»).
function buildCustomRouteNodes(): FlowGraphNode[] {
  const aiData: FlowNodeData = {
    type: 'ai',
    routingType: 'dynamic',
    onSuccess: 'done',
    customHandlers: [{ name: 'on_clarify', transition: 'clarify', maxLoopCount: null, sessionPolicy: '' }],
    producedArtifacts: [{ scope: 'run', path: 'input/clarify.md', required: true }],
  };
  const clarifyData: FlowNodeData = {
    type: 'human_input',
    executionContext: [
      { type: 'artifact_ref', node_id: 'ai', scope: 'run', path: 'input/clarify.md', required: true, modifiable: true },
    ],
    producedArtifacts: [{ scope: 'run', path: 'input/clarify.md', required: true }],
  };
  return [
    { id: 'ai', data: aiData } as FlowGraphNode,
    { id: 'clarify', data: clarifyData } as FlowGraphNode,
    { id: 'done', data: { type: 'terminal' } as FlowNodeData } as FlowGraphNode,
  ];
}

describe('predecessors через кастомные маршруты ИИ-ноды', () => {
  it('sync сохраняет artifact_ref, пришедший по on_clarify, а не стирает его', () => {
    const contracts = buildHumanInputExecutionContextSyncContracts(buildCustomRouteNodes());
    const contract = contracts.get('clarify');

    expect(contract?.predecessorIds).toEqual(['ai']);
    expect(contract?.syncedExecutionContext).toHaveLength(1);
    const entry = contract?.syncedExecutionContext[0];
    expect(entry?.node_id).toBe('ai');
    expect(entry?.path).toBe('input/clarify.md');
    expect(entry?.modifiable).toBe(true);
    expect(entry?.required).toBe(true);
  });

  it('syncHumanInputManagedOutputs не переписывает ноду, когда всё уже согласовано', () => {
    const nodes = buildCustomRouteNodes();
    expect(syncHumanInputManagedOutputs(nodes)).toEqual(nodes);
  });

  it('контракт валидатора признаёт источник, достижимый кастомным маршрутом', () => {
    const contracts = buildHumanInputArtifactContracts(buildCustomRouteNodes());
    const contract = contracts.get('clarify');

    expect(contract?.predecessorIds).toEqual(['ai']);
    expect(contract?.expectedKeys.has('run::input/clarify.md')).toBe(true);
  });

  it('пустые transition у кастомных хендлеров не создают лишних predecessors', () => {
    const nodes = buildCustomRouteNodes().map((node) => {
      if (node.id !== 'ai') return node;
      return {
        ...node,
        data: {
          ...node.data,
          customHandlers: [{ name: 'on_clarify', transition: '', maxLoopCount: null, sessionPolicy: '' }],
        },
      } as FlowGraphNode;
    });
    const contracts = buildHumanInputExecutionContextSyncContracts(nodes);

    expect(contracts.get('clarify')?.predecessorIds).toEqual([]);
  });

  it('два хендлера из одной ноды в одну цель дают predecessor один раз', () => {
    const nodes = buildCustomRouteNodes().map((node) => {
      if (node.id !== 'ai') return node;
      return { ...node, data: { ...node.data, onSuccess: 'clarify' } } as FlowGraphNode;
    });
    const contracts = buildHumanInputExecutionContextSyncContracts(nodes);

    expect(contracts.get('clarify')?.predecessorIds).toEqual(['ai']);
  });
});
