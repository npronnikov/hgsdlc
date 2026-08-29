import { readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';

import BundledElk from 'elkjs/lib/elk.bundled';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';

import { layoutFlowGraphWithElk, setElkLayoutEngineFactory } from './flowElkLayout';
import { parseFlowYamlWithMeta } from './flowSerializer';
import { routeIntersectsNodes } from './workflow-layout';
import type { FlowGraphNode } from './types';

let restoreElkFactory: (() => void) | undefined;
beforeAll(() => { restoreElkFactory = setElkLayoutEngineFactory(() => new BundledElk()); });
afterAll(() => restoreElkFactory?.());

function flowFiles(directory: string): string[] {
  return readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const path = join(directory, entry.name);
    if (entry.isDirectory()) return flowFiles(path);
    return entry.name === 'FLOW.yaml' ? [path] : [];
  });
}

function expectedHandlePoint(node: FlowGraphNode, handleId: string | null | undefined): { x: number; y: number } | undefined {
  if (!handleId) return undefined;
  const width = node.width ?? 300;
  const height = node.height ?? 104;
  const isLeftRight = node.data.edgeDirection === 'LR';
  const points = isLeftRight
    ? {
        'main-source': { x: node.position.x + width, y: node.position.y + height / 2 },
        'main-target': { x: node.position.x, y: node.position.y + height / 2 },
        'rework-source': { x: node.position.x + width * 0.62, y: node.position.y + height },
        'rework-target': { x: node.position.x + width * 0.38, y: node.position.y + height },
        'loop-source': { x: node.position.x + width * 0.62, y: node.position.y },
        'loop-target': { x: node.position.x + width * 0.38, y: node.position.y },
      }
    : {
        'main-source': { x: node.position.x + width / 2, y: node.position.y + height },
        'main-target': { x: node.position.x + width / 2, y: node.position.y },
        'rework-source': { x: node.position.x, y: node.position.y + height * 0.62 },
        'rework-target': { x: node.position.x, y: node.position.y + height * 0.38 },
        'loop-source': { x: node.position.x + width, y: node.position.y + height * 0.62 },
        'loop-target': { x: node.position.x + width, y: node.position.y + height * 0.38 },
      };
  return points[handleId as keyof typeof points];
}

describe('TB layout on documented workflows', () => {
  it('keeps every rank band free of node overlaps', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const collisions: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { nodes } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      for (let leftIndex = 0; leftIndex < nodes.length; leftIndex += 1) {
        for (let rightIndex = leftIndex + 1; rightIndex < nodes.length; rightIndex += 1) {
          const left = nodes[leftIndex]!;
          const right = nodes[rightIndex]!;
          const separated = left.position.x + (left.width ?? 300) <= right.position.x
            || right.position.x + (right.width ?? 300) <= left.position.x
            || left.position.y + (left.height ?? 104) <= right.position.y
            || right.position.y + (right.height ?? 104) <= left.position.y;
          if (!separated) {
            collisions.push(
              `${file}: ${left.id}[r${left.data.workflowRank}] overlaps `
              + `${right.id}[r${right.data.workflowRank}]`,
            );
          }
        }
      }
    }
    expect(collisions).toEqual([]);
  });

  it('precomputes geometry for every feedback edge with valid endpoints', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const missingGeometry: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { edges } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      edges.forEach((edge) => {
        if (
          (edge.data?.routingKind === 'feedback-local' || edge.data?.routingKind === 'feedback-global')
          && (!edge.data.geometry || edge.data.geometry.points.length < 2)
        ) {
          missingGeometry.push(`${file}: ${edge.id}`);
        }
      });
    }
    expect(missingGeometry).toEqual([]);
  });

  it('precomputes geometry for every documented workflow edge', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const missingGeometry: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { edges } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      edges.forEach((edge) => {
        if (!edge.data?.geometry || edge.data.geometry.points.length < 2) {
          missingGeometry.push(`${file}: ${edge.id}`);
        }
      });
    }
    expect(missingGeometry).toEqual([]);
  });

  it('keeps every documented route orthogonal and attached to its semantic handles', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const violations: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { nodes, edges } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      const nodesById = new Map(nodes.map((node) => [node.id, node]));
      edges.forEach((edge) => {
        const points = edge.data?.geometry?.points;
        const source = nodesById.get(edge.source);
        const target = nodesById.get(edge.target);
        if (!points || !source || !target) return;
        if (points.slice(1).some((point, index) => (
          point.x !== points[index]!.x && point.y !== points[index]!.y
        ))) {
          violations.push(`${file}: ${edge.id} contains a diagonal segment`);
        }
        const expectedSource = expectedHandlePoint(source, edge.sourceHandle);
        const expectedTarget = expectedHandlePoint(target, edge.targetHandle);
        if (!expectedSource || points[0]?.x !== expectedSource.x || points[0]?.y !== expectedSource.y) {
          violations.push(`${file}: ${edge.id} does not start at ${edge.sourceHandle ?? 'missing handle'}`);
        }
        const last = points.at(-1);
        if (!expectedTarget || last?.x !== expectedTarget.x || last?.y !== expectedTarget.y) {
          violations.push(`${file}: ${edge.id} does not end at ${edge.targetHandle ?? 'missing handle'}`);
        }
      });
    }
    expect(violations).toEqual([]);
  });

  it('keeps every documented workflow edge outside node interiors with non-endpoint clearance', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const intersections: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { nodes, edges } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      edges.forEach((edge) => {
        const points = edge.data?.geometry?.points;
        if (points && (
          routeIntersectsNodes(points, nodes, new Set([edge.source, edge.target]), 1)
          || routeIntersectsNodes(points, nodes, new Set(), 0)
        )) {
          intersections.push(`${file}: ${edge.id}`);
        }
      });
    }
    expect(intersections).toEqual([]);
  });

  it('keeps every routed edge label outside node bounds', async () => {
    const root = resolve(process.cwd(), '../docs/aidlc/flows');
    const collisions: string[] = [];
    for (const file of flowFiles(root).sort()) {
      const parsed = parseFlowYamlWithMeta(readFileSync(file, 'utf8'), 'TB');
      if (!parsed) continue;
      const { nodes, edges } = await layoutFlowGraphWithElk(parsed.nodes, 'TB');
      const labels: Array<{
        edgeId: string;
        left: number;
        right: number;
        top: number;
        bottom: number;
      }> = [];
      edges.forEach((edge) => {
        const position = edge.data?.geometry?.labelPosition;
        const label = String(edge.data?.label ?? edge.label ?? '');
        if (!position || !label) return;
        const width = Math.max(56, label.length * 7 + 16);
        const labelBounds = {
          edgeId: edge.id,
          left: position.x - width / 2,
          right: position.x + width / 2,
          top: position.y - 12,
          bottom: position.y + 12,
        };
        labels.push(labelBounds);
        nodes.forEach((node) => {
          const nodeBounds = {
            left: node.position.x,
            right: node.position.x + (node.width ?? 300),
            top: node.position.y,
            bottom: node.position.y + (node.height ?? 104),
          };
          const overlaps = labelBounds.left < nodeBounds.right
            && nodeBounds.left < labelBounds.right
            && labelBounds.top < nodeBounds.bottom
            && nodeBounds.top < labelBounds.bottom;
          if (overlaps) collisions.push(`${file}: ${edge.id} label overlaps ${node.id}`);
        });
      });
      for (let leftIndex = 0; leftIndex < labels.length; leftIndex += 1) {
        for (let rightIndex = leftIndex + 1; rightIndex < labels.length; rightIndex += 1) {
          const left = labels[leftIndex]!;
          const right = labels[rightIndex]!;
          const overlaps = left.left < right.right
            && right.left < left.right
            && left.top < right.bottom
            && right.top < left.bottom;
          if (overlaps) collisions.push(
            `${file}: ${left.edgeId} label overlaps ${right.edgeId} label`,
          );
        }
      }
    }
    expect(collisions).toEqual([]);
  });
});
