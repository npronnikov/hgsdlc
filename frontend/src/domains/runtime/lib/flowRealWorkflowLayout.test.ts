import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

import BundledElk from 'elkjs/lib/elk.bundled';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';

import {
  buildElkLayoutEdges,
  layoutFlowGraphWithElk,
  setElkLayoutEngineFactory,
} from './flowElkLayout';
import { parseFlowYamlWithMeta } from './flowSerializer';
import { routeIntersectsNodes } from './workflow-layout';

const REAL_WORKFLOW_PATH = resolve(
  process.cwd(),
  '../docs/aidlc/flows/aidlc-full-process-flow/1.0/FLOW.yaml',
);

let restoreElkFactory: (() => void) | undefined;
beforeAll(() => { restoreElkFactory = setElkLayoutEngineFactory(() => new BundledElk()); });
afterAll(() => restoreElkFactory?.());

describe('hybrid layout on the real AIDLC full workflow', () => {
  it('keeps the 29-node main process stable and routes all 14 reworks outside nodes', async () => {
    const parsed = parseFlowYamlWithMeta(readFileSync(REAL_WORKFLOW_PATH, 'utf8'), 'TB');
    expect(parsed).not.toBeNull();
    const seedNodes = parsed!.nodes;
    expect(seedNodes).toHaveLength(29);

    const withFeedback = await layoutFlowGraphWithElk(seedNodes, 'TB');
    const repeated = await layoutFlowGraphWithElk(structuredClone(seedNodes), 'TB');
    const withoutFeedbackSeed = seedNodes.map((node) => ({
      ...node,
      data: { ...node.data, onRework: undefined },
    }));
    const withoutFeedback = await layoutFlowGraphWithElk(withoutFeedbackSeed, 'TB');

    expect(withFeedback.nodes.map((node) => ({ id: node.id, position: node.position })))
      .toEqual(withoutFeedback.nodes.map((node) => ({ id: node.id, position: node.position })));
    expect(repeated.nodes.map((node) => ({ id: node.id, position: node.position })))
      .toEqual(withFeedback.nodes.map((node) => ({ id: node.id, position: node.position })));

    const rankBands = new Map<number, Set<number>>();
    withFeedback.nodes.forEach((node) => {
      const rank = Number(node.data.workflowRank ?? -1);
      const values = rankBands.get(rank) ?? new Set<number>();
      values.add(node.position.y);
      rankBands.set(rank, values);
    });
    expect([...rankBands.values()].every((values) => values.size === 1)).toBe(true);
    for (let leftIndex = 0; leftIndex < withFeedback.nodes.length; leftIndex += 1) {
      for (let rightIndex = leftIndex + 1; rightIndex < withFeedback.nodes.length; rightIndex += 1) {
        const left = withFeedback.nodes[leftIndex]!;
        const right = withFeedback.nodes[rightIndex]!;
        expect(
          left.position.x + (left.width ?? 300) <= right.position.x
          || right.position.x + (right.width ?? 300) <= left.position.x
          || left.position.y + (left.height ?? 104) <= right.position.y
          || right.position.y + (right.height ?? 104) <= left.position.y,
          `${left.id} overlaps ${right.id}`,
        ).toBe(true);
      }
    }

    const feedbackEdges = withFeedback.edges.filter((edge) => edge.data?.layoutKind === 'feedback');
    expect(feedbackEdges).toHaveLength(14);
    expect(new Set(feedbackEdges.map((edge) => edge.data?.feedbackSide)).size).toBeGreaterThan(1);
    expect(feedbackEdges.every((edge) => (edge.data?.geometry?.points.length ?? 0) >= 4)).toBe(true);
    feedbackEdges.forEach((edge) => {
      expect(routeIntersectsNodes(
        edge.data!.geometry!.points,
        withFeedback.nodes,
        new Set([edge.source, edge.target]),
        12,
      )).toBe(false);
      expect(routeIntersectsNodes(
        edge.data!.geometry!.points,
        withFeedback.nodes,
        new Set(),
        0,
      )).toBe(false);
    });

    const forwardEdges = withFeedback.edges.filter((edge) => edge.data?.layoutKind === 'forward');
    expect(buildElkLayoutEdges(seedNodes)).toHaveLength(forwardEdges.length);
    expect(buildElkLayoutEdges(seedNodes).every((edge) => edge.data?.layoutKind === 'forward')).toBe(true);
    expect(repeated.edges.map((edge) => edge.data?.geometry)).toEqual(
      withFeedback.edges.map((edge) => edge.data?.geometry),
    );
    const nodesById = new Map(withFeedback.nodes.map((node) => [node.id, node]));
    expect(forwardEdges.every((edge) => (
      (nodesById.get(edge.source)?.position.y ?? 0) < (nodesById.get(edge.target)?.position.y ?? 0)
    ))).toBe(true);

  });
});
