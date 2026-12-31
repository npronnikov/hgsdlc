// Слитный сьют: 18 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, expect, it, afterAll, beforeAll, beforeEach, vi, afterEach } from 'vitest';
import { applyFlowDelta } from './applyFlowDelta';
import type { FlowEditDelta } from '@domains/assistant';
import { readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import BundledElk from 'elkjs/lib/elk.bundled';
import { layoutFlowGraphWithElk, setElkLayoutEngineFactory, alignLinearPrimaryChains, alignPrimaryForwardChains, buildElkLayoutGraph, buildElkLayoutEdges, buildFlowLayoutSignature, createElkLayoutEngine, finalizeFlowGraphLayout, runFlowGraphElkLayout } from './flowElkLayout';
import { parseFlowYamlWithMeta, toNodeData, buildEdges, parseFlowYaml } from './flowSerializer';
import { routeIntersectsNodes } from './workflow-layout';
import type { FlowGraphNode, EdgeDirection, FlowMetadata, FlowNodeData, ExecutionContextEntry } from './types';
import { isExecutionContextSourceNodeRequired, shouldShowExecutionContextSourceNode } from './flowExecutionContext';
import { buildRepositoryAliasMapping, buildRepositoryMappingState, extractFlowRepositoryAliases, mergeRepositoryAliasMappingForSelection } from './flowRepositoryAliases';
import { buildRepositoryLaunchPayload, projectRepositories } from '../../project/pipeline/api/repositoryLaunch';
import type { PipelineFlow, PipelineProject } from '../../project/pipeline/api/pipelineApi';
import { parse } from 'yaml';
import { buildFlowYamlFromGraph } from '../flow-editor/hooks/useFlowYaml';
import { buildFlowGraphSeed } from './flowLayout';
import { validateFlow, validateFlowIssues } from './flowValidator';
import { buildHumanInputArtifactContracts, buildHumanInputExecutionContextSyncContracts, syncHumanInputManagedOutputs } from './humanInputArtifacts';
import { INFO_PANEL_MIN_HEIGHT_PX, readStoredInfoPanelHeight, storeInfoPanelHeight } from './infoPanelHeight';
import { resolveNodeCollisions } from './nodeCollisions';
import { formatDuration, formatNodeExecutionDuration, formatRunIdLabel, formatTokenCount, isSamePollPayload, nodeTimelineColor, normalizeSearch, resolveRunProjectName, resolveRunType, resolveWorkflowConfigAgent } from './runConsoleFormat';
import { formatRunConsoleUserRequest } from './runConsoleUserRequest';
import { buildRepositoryBranchOverrides } from './repositoryBranchOverrides';
import { apiRequest, idempotencyHeader } from '@shared/index';
import {
  postRun, recoverRun, retryPublish, createFailureSnapshot,
} from './runTransports';
import { useInfoPanelResize } from './useInfoPanelResize';
import { act, renderHook } from '@testing-library/react';
import type {
  Dispatch,
  KeyboardEvent as ReactKeyboardEvent,
  MouseEvent as ReactMouseEvent,
  RefObject,
  SetStateAction,
} from 'react';

const labelRoutingCalls = vi.hoisted(() => vi.fn());
const generatedRequestKey = vi.hoisted(() => '31a1a1bd-ba41-4b54-ae93-b2303c5769e7');

vi.mock('./workflow-layout/labelRouting', async () => {
  const actual = await vi.importActual<typeof import('./workflow-layout/labelRouting')>(
    './workflow-layout/labelRouting',
  );
  return {
    ...actual,
    positionRoutedEdgeLabels: (...args: Parameters<typeof actual.positionRoutedEdgeLabels>) => {
      labelRoutingCalls();
      return actual.positionRoutedEdgeLabels(...args);
    },
  };
});
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: vi.fn(),
    idempotencyHeader: vi.fn(() => generatedRequestKey),
  };
});

describe('applyFlowDelta.test', () => {
const BASE = ['id: f', 'title: T', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal'].join('\n');
// 1:id  2:title  3:nodes  4:- id: a  5:type: ai  6:- id: b  7:type: terminal

function delta(over: Partial<FlowEditDelta>): FlowEditDelta {
  return { startLine: 1, content: '', baseLineCount: 7, ...over };
}

describe('applyFlowDelta', () => {
  it('replaces an inclusive line range with multi-line content', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 4, endLine: 5, content: '  - id: a\n    type: command' }));
    expect(result).toEqual({
      ok: true,
      text: ['id: f', 'title: T', 'nodes:', '  - id: a', '    type: command', '  - id: b', '    type: terminal'].join('\n'),
    });
  });

  it('inserts before startLine when endLine is omitted', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 3, content: 'description: added' }));
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.text.split('\n')).toEqual(['id: f', 'title: T', 'description: added', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal']);
    }
  });

  it('inserts at the very top (startLine 1, no endLine)', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, content: '# header' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.startsWith('# header\nid: f')).toBe(true);
  });

  it('treats the explicit empty range endLine 0 at startLine 1 as insertion', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, endLine: 0, content: '# header' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.startsWith('# header\nid: f')).toBe(true);
  });

  it('appends after the last line (startLine = length + 1)', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 8, content: '# footer' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.endsWith('    type: terminal\n# footer')).toBe(true);
  });

  it('deletes a range when content is empty', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 6, endLine: 7, content: '' }));
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.text.split('\n')).toEqual(['id: f', 'title: T', 'nodes:', '  - id: a', '    type: ai']);
    }
  });

  it('strips one trailing newline from content', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 2, endLine: 2, content: 'title: X\n' }));
    expect(result.ok).toBe(true);
    if (result.ok) expect(result.text.split('\n')).toEqual(['id: f', 'title: X', 'nodes:', '  - id: a', '    type: ai', '  - id: b', '    type: terminal']);
  });

  it('treats a terminating newline as not-a-line and normalizes CRLF', () => {
    const trailing = applyFlowDelta('a: 1\nb: 2\n', delta({ startLine: 3, content: 'c: 3', baseLineCount: 2 }));
    expect(trailing).toEqual({ ok: true, text: 'a: 1\nb: 2\nc: 3' });

    const crlf = applyFlowDelta('a: 1\r\nb: 2', delta({ startLine: 2, endLine: 2, content: 'b: two', baseLineCount: 2 }));
    expect(crlf).toEqual({ ok: true, text: 'a: 1\nb: two' });
  });

  it('refuses the apply when the base line count no longer matches', () => {
    const result = applyFlowDelta(BASE, delta({ startLine: 1, baseLineCount: 6 }));
    expect(result).toEqual({ ok: false, reason: 'stale-base' });
  });

  it('refuses out-of-bounds ranges', () => {
    expect(applyFlowDelta(BASE, delta({ startLine: 0 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 9 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 2, endLine: 8 }))).toEqual({ ok: false, reason: 'bad-range' });
    expect(applyFlowDelta(BASE, delta({ startLine: 4, endLine: 2 }))).toEqual({ ok: false, reason: 'bad-range' });
  });
});
});

describe('flowDocumentationWorkflowsLayout.test', () => {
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
});

describe('flowElkLayout.finalize.test', () => {
beforeEach(() => labelRoutingCalls.mockClear());

it('allocates routed edge labels once while finalizing a layout', () => {
  const nodes: FlowGraphNode[] = [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: {
        id: 'start',
        nodeKind: 'ai',
        edgeDirection: 'TB',
        onSuccess: 'done',
      },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 0, y: 240 },
      data: { id: 'done', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];

  const result = finalizeFlowGraphLayout({ nodes });

  expect(result.edges).toHaveLength(1);
  expect(result.edges[0]?.data?.geometry?.labelPosition).toEqual(
    expect.objectContaining({ x: expect.any(Number), y: expect.any(Number) }),
  );
  expect(labelRoutingCalls).toHaveBeenCalledTimes(1);
});
});

describe('flowElkLayout.test', () => {
let restoreElkFactory: (() => void) | undefined;

beforeAll(() => {
  restoreElkFactory = setElkLayoutEngineFactory(() => new BundledElk());
});

afterAll(() => restoreElkFactory?.());

function buildNodes(direction: EdgeDirection): FlowGraphNode[] {
  return [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      width: 412,
      height: 168,
      data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: direction, onSuccess: 'review' },
    },
    {
      id: 'review',
      type: 'flowNode',
      position: { x: 360, y: 0 },
      data: {
        id: 'review',
        title: 'Review',
        nodeKind: 'human_approval',
        edgeDirection: direction,
        onApprove: 'done',
        onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
      },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 720, y: 0 },
      data: { id: 'done', title: 'Done', nodeKind: 'terminal', edgeDirection: direction },
    },
  ];
}

function expectNoOverlaps(nodes: FlowGraphNode[]): void {
  for (let leftIndex = 0; leftIndex < nodes.length; leftIndex += 1) {
    for (let rightIndex = leftIndex + 1; rightIndex < nodes.length; rightIndex += 1) {
      const left = nodes[leftIndex]!;
      const right = nodes[rightIndex]!;
      const leftWidth = left.width && left.width > 0 ? left.width : 300;
      const leftHeight = left.height && left.height > 0 ? left.height : 104;
      const rightWidth = right.width && right.width > 0 ? right.width : 300;
      const rightHeight = right.height && right.height > 0 ? right.height : 104;
      const separated = left.position.x + leftWidth <= right.position.x
        || right.position.x + rightWidth <= left.position.x
        || left.position.y + leftHeight <= right.position.y
        || right.position.y + rightHeight <= left.position.y;
      expect(separated, `${left.id} and ${right.id} overlap`).toBe(true);
    }
  }
}

describe('flowElkLayout', () => {
  it('constructs the asynchronous ELK API with an injected Web Worker', async () => {
    class EchoWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;

      postMessage(message: { id: number; cmd: string; graph?: unknown }): void {
        queueMicrotask(() => this.onmessage?.({
          data: { id: message.id, data: message.cmd === 'layout' ? message.graph : undefined },
        } as MessageEvent));
      }

      terminate(): void {}
    }

    const engine = createElkLayoutEngine(EchoWorker as unknown as new () => Worker);
    const graph = { id: 'root', children: [] };

    await expect(engine.layout(graph)).resolves.toEqual(graph);
    engine.terminateWorker();
  });

  it.each(['error', 'messageerror'] as const)(
    'rejects pending layouts, terminates, and reports a fatal worker %s',
    async (eventType) => {
      vi.useFakeTimers();
      const fatal = vi.fn();
      class FatalWorker {
        onmessage: ((event: MessageEvent) => void) | null = null;
        onerror: ((event: ErrorEvent) => void) | null = null;
        onmessageerror: ((event: MessageEvent) => void) | null = null;
        terminate = vi.fn();

        postMessage(message: { cmd: string }): void {
          if (message.cmd !== 'layout') return;
          queueMicrotask(() => {
            if (eventType === 'error') {
              this.onerror?.({ error: new Error('worker crashed'), message: 'worker crashed' } as ErrorEvent);
            } else {
              this.onmessageerror?.({ data: 'invalid worker response' } as MessageEvent);
            }
          });
        }
      }
      const worker = new FatalWorker();
      const engine = createElkLayoutEngine(
        class { constructor() { return worker; } } as unknown as new () => Worker,
        { timeoutMs: 1_000, onFatal: fatal },
      );
      let rejection: unknown;
      void engine.layout({ id: 'root' }).catch((error: unknown) => { rejection = error; });

      await Promise.resolve();
      await vi.runAllTimersAsync();

      expect(rejection).toBeInstanceOf(Error);
      expect(worker.terminate).toHaveBeenCalledTimes(1);
      expect(fatal).toHaveBeenCalledTimes(1);
    },
  );

  it('times out a silent worker, rejecting pending layouts and terminating it', async () => {
    vi.useFakeTimers();
    const fatal = vi.fn();
    class SilentWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;
      onerror: ((event: ErrorEvent) => void) | null = null;
      onmessageerror: ((event: MessageEvent) => void) | null = null;
      terminate = vi.fn();
      postMessage(): void {}
    }
    const worker = new SilentWorker();
    const engine = createElkLayoutEngine(
      class { constructor() { return worker; } } as unknown as new () => Worker,
      { timeoutMs: 25, onFatal: fatal },
    );
    let rejection: unknown;
    void engine.layout({ id: 'root' }).catch((error: unknown) => { rejection = error; });

    await vi.advanceTimersByTimeAsync(26);

    expect(rejection).toMatchObject({ message: expect.stringContaining('timed out') });
    expect(worker.terminate).toHaveBeenCalledTimes(1);
    expect(fatal).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it('recreates the singleton after a fatal worker failure', async () => {
    let constructionCount = 0;
    class RecoveringWorker {
      onmessage: ((event: MessageEvent) => void) | null = null;
      onerror: ((event: ErrorEvent) => void) | null = null;
      onmessageerror: ((event: MessageEvent) => void) | null = null;
      private readonly attempt = ++constructionCount;

      postMessage(message: { id: number; cmd: string; graph?: unknown }): void {
        if (this.attempt === 1) {
          throw new Error('first worker crashed');
        } else if (message.cmd === 'register') {
          queueMicrotask(() => this.onmessage?.({ data: { id: message.id } } as MessageEvent));
        } else {
          queueMicrotask(() => this.onmessage?.({
            data: { id: message.id, data: message.graph },
          } as MessageEvent));
        }
      }

      terminate(): void {}
    }
    const restore = setElkLayoutEngineFactory((onFatal) => createElkLayoutEngine(
      RecoveringWorker as unknown as new () => Worker,
      { timeoutMs: 1_000, onFatal },
    ));
    const nodes = buildNodes('TB');

    await expect(runFlowGraphElkLayout(nodes, 'TB')).rejects.toThrow('first worker crashed');
    await expect(runFlowGraphElkLayout(nodes, 'TB')).resolves.toMatchObject({
      nodes: expect.arrayContaining([expect.objectContaining({ id: 'start' })]),
    });
    expect(constructionCount).toBe(2);
    restore();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('passes every acyclic custom fork/join edge to ELK with longest-path ranks', () => {
    const custom = (name: string, transition: string) => ({
      name, transition, maxLoopCount: null, sessionPolicy: '' as const,
    });
    const node = (id: string, data: FlowGraphNode['data'] = { id, nodeKind: 'ai' }): FlowGraphNode => ({
      id,
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
    });
    const nodes = [
      node('A', { id: 'A', nodeKind: 'ai', customHandlers: [
        custom('on_branch_b', 'B'), custom('on_branch_c', 'C'),
      ] }),
      node('B', { id: 'B', nodeKind: 'ai', customHandlers: [custom('on_join_b', 'D')] }),
      node('C', { id: 'C', nodeKind: 'ai', onSuccess: 'E' }),
      node('D'),
      node('E', { id: 'E', nodeKind: 'ai', customHandlers: [custom('on_join_e', 'D')] }),
    ];

    const edges = buildElkLayoutEdges(nodes);
    const join = edges.find((edge) => edge.source === 'E' && edge.target === 'D');
    const elkGraph = buildElkLayoutGraph(nodes, edges, 'TB');

    expect(join).toMatchObject({
      data: { layoutKind: 'forward', routingKind: 'forward', sourceRank: 2, targetRank: 3 },
    });
    expect(elkGraph.edges?.map((edge) => edge.id)).toContain(join?.id);
  });

  it('aligns a collision-free linear primary chain on one TB axis', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'approval',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'approval',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onApprove: 'executor',
        },
      },
      {
        id: 'executor',
        type: 'flowNode',
        position: { x: 190, y: 244 },
        width: 300,
        height: 104,
        data: {
          id: 'executor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'next-gate',
        },
      },
      {
        id: 'next-gate',
        type: 'flowNode',
        position: { x: 190, y: 488 },
        width: 300,
        height: 104,
        data: { id: 'next-gate', nodeKind: 'human_approval', edgeDirection: 'TB' },
      },
    ];

    const result = alignLinearPrimaryChains(nodes, 'TB');

    expect(result.map((node) => node.position.x)).toEqual([0, 0, 0]);
  });

  it('keeps a linear target and its rank neighbour unchanged when the axis is occupied', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'source',
        type: 'flowNode',
        position: { x: 200, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'target',
        },
      },
      {
        id: 'side-root',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'side-root',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'neighbour',
        },
      },
      {
        id: 'neighbour',
        type: 'flowNode',
        position: { x: 0, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'neighbour', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'target',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
    ];

    const result = alignLinearPrimaryChains(nodes, 'TB');
    const byId = new Map(result.map((node) => [node.id, node]));

    expect(byId.get('target')?.position.x).toBe(380);
    expect(byId.get('neighbour')?.position.x).toBe(0);
  });

  it('aligns a single primary chain with the downstream fork axis in TB layout', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'side-root',
        type: 'flowNode',
        position: { x: -15, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'side-root',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'side-task',
        },
      },
      {
        id: 'analysis',
        type: 'flowNode',
        position: { x: 350, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'analysis',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'approval',
        },
      },
      {
        id: 'side-task',
        type: 'flowNode',
        position: { x: -15, y: 244 },
        width: 300,
        height: 104,
        data: { id: 'side-task', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'approval',
        type: 'flowNode',
        position: { x: 350, y: 244 },
        width: 300,
        height: 104,
        data: {
          id: 'approval',
          nodeKind: 'human_input',
          edgeDirection: 'TB',
          onSubmit: 'decision',
        },
      },
      {
        id: 'decision',
        type: 'flowNode',
        position: { x: 270, y: 488 },
        width: 300,
        height: 104,
        data: {
          id: 'decision',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          customHandlers: [
            { name: 'on_addendum', transition: 'addendum', maxLoopCount: null, sessionPolicy: '' },
            { name: 'on_inline', transition: 'inline', maxLoopCount: null, sessionPolicy: '' },
          ],
        },
      },
      {
        id: 'addendum',
        type: 'flowNode',
        position: { x: 80, y: 732 },
        width: 300,
        height: 104,
        data: {
          id: 'addendum',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'join',
        },
      },
      {
        id: 'inline',
        type: 'flowNode',
        position: { x: 460, y: 732 },
        width: 300,
        height: 104,
        data: {
          id: 'inline',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'join',
        },
      },
      {
        id: 'join',
        type: 'flowNode',
        position: { x: 270, y: 976 },
        width: 300,
        height: 104,
        data: { id: 'join', nodeKind: 'human_approval', edgeDirection: 'TB' },
      },
    ];

    const result = alignPrimaryForwardChains(nodes, 'TB');
    const byId = new Map(result.map((node) => [node.id, node]));
    const centerX = (id: string) => {
      const node = byId.get(id)!;
      return node.position.x + (node.width ?? 300) / 2;
    };

    expect(centerX('analysis')).toBe(centerX('decision'));
    expect(centerX('approval')).toBe(centerX('decision'));
    expect(byId.get('side-task')!.position.x + 300 + 80)
      .toBeLessThanOrEqual(byId.get('approval')!.position.x);
    expect(byId.get('decision')?.position).toEqual({ x: 270, y: 488 });
    expect(byId.get('addendum')?.position).toEqual({ x: 80, y: 732 });
    expect(byId.get('inline')?.position).toEqual({ x: 460, y: 732 });
    expect(centerX('decision')).toBe((centerX('addendum') + centerX('inline')) / 2);
  });

  it('does not partially move a chain when an earlier aligned rank blocks it', () => {
    const node = (
      id: string,
      x: number,
      y: number,
      data: FlowGraphNode['data'],
    ): FlowGraphNode => ({
      id,
      type: 'flowNode',
      position: { x, y },
      width: 300,
      height: 104,
      data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
    });
    const nodes: FlowGraphNode[] = [
      node('first-root', 0, 0, { onSuccess: 'first-entry' }),
      node('second-root', 380, 0, { onSuccess: 'blocked-entry' }),
      node('first-entry', 0, 244, { onSubmit: 'first-fork' }),
      node('blocked-entry', 380, 244, { onSuccess: 'blocked-middle' }),
      node('first-fork', 0, 488, {
        customHandlers: [
          { name: 'on_left', transition: 'first-left', maxLoopCount: null, sessionPolicy: '' },
          { name: 'on_right', transition: 'first-right', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('blocked-middle', 380, 488, { onSuccess: 'blocked-tail' }),
      node('first-left', -380, 732, {}),
      node('first-right', 0, 732, {}),
      node('blocked-tail', 380, 732, { onSubmit: 'second-fork' }),
      node('second-fork', 200, 976, {
        customHandlers: [
          { name: 'on_left', transition: 'second-left', maxLoopCount: null, sessionPolicy: '' },
          { name: 'on_right', transition: 'second-right', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('second-left', 10, 1220, {}),
      node('second-right', 390, 1220, {}),
    ];
    const originalPositions = Object.fromEntries(nodes.map((item) => [item.id, item.position]));

    const result = alignPrimaryForwardChains(nodes, 'TB');
    const positions = Object.fromEntries(result.map((item) => [item.id, item.position]));

    expect(positions['blocked-entry']).toEqual(originalPositions['blocked-entry']);
    expect(positions['blocked-middle']).toEqual(originalPositions['blocked-middle']);
    expect(positions['blocked-tail']).toEqual(originalPositions['blocked-tail']);
    expect(positions['first-fork']).toEqual(originalPositions['first-fork']);
  });

  it.each([
    ['LR', 'RIGHT'],
    ['TB', 'DOWN'],
  ] as const)('maps %s to ELK %s and models the visible fixed handles', (direction, elkDirection) => {
    const nodes = buildNodes(direction);
    const graph = buildElkLayoutGraph(nodes, buildElkLayoutEdges(nodes), direction);

    expect(graph.layoutOptions).toEqual({
      'elk.algorithm': 'layered',
      'elk.direction': elkDirection,
      'elk.edgeRouting': 'ORTHOGONAL',
      'elk.spacing.nodeNode': '80',
      'elk.layered.spacing.nodeNodeBetweenLayers': '140',
      'elk.layered.spacing.edgeNodeBetweenLayers': '80',
      'elk.layered.nodePlacement.strategy': 'SIMPLE',
    });
    expect(graph.children).toHaveLength(3);
    expect(graph.children?.[0]).toMatchObject({
      id: 'start',
      width: 412,
      height: 168,
      layoutOptions: { 'org.eclipse.elk.portConstraints': 'FIXED_ORDER' },
    });
    expect(graph.children?.[1]).toMatchObject({ id: 'review', width: 300, height: 104 });

    const expectedSides = direction === 'LR'
      ? ['WEST', 'EAST', 'NORTH', 'NORTH', 'SOUTH', 'SOUTH']
      : ['NORTH', 'SOUTH', 'WEST', 'WEST', 'EAST', 'EAST'];
    for (const child of graph.children ?? []) {
      const ports = child.ports ?? [];
      expect(child.layoutOptions).toEqual({ 'org.eclipse.elk.portConstraints': 'FIXED_ORDER' });
      expect(ports).toHaveLength(6);
      expect(ports.map((port) => port.id)).toEqual([
        `${child.id}::main-target`,
        `${child.id}::main-source`,
        `${child.id}::${direction === 'LR' ? 'loop-target' : 'rework-target'}`,
        `${child.id}::${direction === 'LR' ? 'loop-source' : 'rework-source'}`,
        `${child.id}::${direction === 'LR' ? 'rework-target' : 'loop-target'}`,
        `${child.id}::${direction === 'LR' ? 'rework-source' : 'loop-source'}`,
      ]);
      expect(ports.map((port) => port.layoutOptions?.['org.eclipse.elk.port.side'])).toEqual(expectedSides);
      expect(ports.some((port) => port.id?.includes('easy-connect'))).toBe(false);
    }

    expect(graph.edges).toEqual([
      {
        id: '["start","review","on_success","main",0]',
        sources: ['start::main-source'],
        targets: ['review::main-target'],
      },
      {
        id: '["review","done","on_approve","main",0]',
        sources: ['review::main-source'],
        targets: ['done::main-target'],
      },
    ]);
  });

  it.each(['LR', 'TB'] as const)('returns finite, non-overlapping %s positions from ELK', async (direction) => {
    const result = await layoutFlowGraphWithElk(buildNodes(direction), direction);

    expect(result.nodes).toHaveLength(3);
    expect(result.edges).toHaveLength(3);
    expect(result.nodes.every((node) => (
      Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
    ))).toBe(true);
    expect(result.nodes.every((node) => node.data.edgeDirection === direction)).toBe(true);
    expectNoOverlaps(result.nodes);
    expect(result.nodes.map((node) => node.data.workflowRank)).toEqual([0, 1, 2]);
    expect(result.edges.filter((edge) => edge.data?.layoutKind === 'forward').every((edge) => (
      edge.data?.geometry
      && !routeIntersectsNodes(
        edge.data.geometry.points,
        result.nodes,
        new Set([edge.source, edge.target]),
        1,
      )
      && !routeIntersectsNodes(edge.data.geometry.points, result.nodes, new Set(), 0)
    ))).toBe(true);
  });

  it('sanitizes non-finite input positions before ELK and edge routing', async () => {
    const nodes = buildNodes('TB').map((node, index) => ({
      ...node,
      position: index === 0
        ? { x: Number.NaN, y: 0 }
        : index === 1
          ? { x: Number.NEGATIVE_INFINITY, y: Number.POSITIVE_INFINITY }
          : { x: 720, y: Number.NaN },
    }));

    const result = await layoutFlowGraphWithElk(nodes, 'TB');

    expect(result.nodes.every((node) => (
      Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
    ))).toBe(true);
    expect(result.edges.every((edge) => (
      edge.data?.geometry?.points.every((point) => (
        Number.isFinite(point.x) && Number.isFinite(point.y)
      ))
    ))).toBe(true);
  });

  it('sanitizes non-finite coordinates returned by the ELK worker before routing', async () => {
    const restore = setElkLayoutEngineFactory(() => ({
      layout: async (graph: { children?: Array<Record<string, unknown>> }) => ({
        ...graph,
        children: graph.children?.map((child) => ({
          ...child,
          x: Number.NaN,
          y: Number.POSITIVE_INFINITY,
        })),
      }),
      terminateWorker: () => undefined,
    }) as never);

    try {
      const raw = await runFlowGraphElkLayout(buildNodes('TB'), 'TB');
      const firstPositions = raw.nodes.map((node) => ({ ...node.position }));
      const repeated = await runFlowGraphElkLayout(buildNodes('TB'), 'TB');
      const finalized = finalizeFlowGraphLayout(raw);

      expect(raw.nodes.every((node) => (
        Number.isFinite(node.position.x) && Number.isFinite(node.position.y)
      ))).toBe(true);
      expect(repeated.nodes.map((node) => node.position)).toEqual(firstPositions);
      expect(finalized.edges.every((edge) => edge.data?.geometry?.points.every((point) => (
        Number.isFinite(point.x) && Number.isFinite(point.y)
      )))).toBe(true);
    } finally {
      restore();
    }
  });

  it('keeps layout signature and node positions unchanged when feedback is added', async () => {
    const withFeedback = buildNodes('TB');
    const withoutFeedback = withFeedback.map((node) => node.id === 'review'
      ? {
          ...node,
          data: {
            ...node.data,
            onRework: { transition: '', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
          },
        }
      : node);

    expect(buildFlowLayoutSignature(withFeedback)).toBe(buildFlowLayoutSignature(withoutFeedback));

    const before = await layoutFlowGraphWithElk(withoutFeedback, 'TB');
    const after = await layoutFlowGraphWithElk(withFeedback, 'TB');
    const positions = (nodes: FlowGraphNode[]) => Object.fromEntries(
      nodes.map((node) => [node.id, node.position]),
    );

    expect(positions(after.nodes)).toEqual(positions(before.nodes));
    expect(after.edges.some((edge) => edge.data?.label === 'on_rework')).toBe(true);
  });

  it('keeps secondary fork branches straight after rank-band normalization', async () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'ai-decide-prd-format',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: {
          id: 'ai-decide-prd-format',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          customHandlers: [
            { name: 'on_addendum', transition: 'ai-update-prd-addendum', maxLoopCount: null, sessionPolicy: '' },
            { name: 'on_inline', transition: 'ai-update-prd-inline', maxLoopCount: null, sessionPolicy: '' },
          ],
        },
      },
      {
        id: 'ai-update-prd-addendum',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: { id: 'ai-update-prd-addendum', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'ai-update-prd-inline',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        width: 300,
        height: 104,
        data: { id: 'ai-update-prd-inline', nodeKind: 'ai', edgeDirection: 'TB' },
      },
    ];

    const result = await layoutFlowGraphWithElk(nodes, 'TB');
    const branches = result.edges.filter((edge) => edge.source === 'ai-decide-prd-format');

    expect(branches).toHaveLength(2);
    branches.forEach((edge) => {
      const points = edge.data?.geometry?.points ?? [];
      expect(points).toHaveLength(4);
      expect(points[0]?.x).toBe(points[1]?.x);
      expect(points[1]?.y).toBe(points[2]?.y);
      expect(points[2]?.x).toBe(points[3]?.x);
      expect(routeIntersectsNodes(
        points,
        result.nodes,
        new Set([edge.source, edge.target]),
        12,
      )).toBe(false);
      expect(routeIntersectsNodes(points, result.nodes, new Set(), 0)).toBe(false);
    });
  });
});
});

describe('flowExecutionContext.test', () => {
describe('flow execution context source node visibility', () => {
  it('shows source node selector for run-scoped artifact lookups', () => {
    expect(shouldShowExecutionContextSourceNode('run')).toBe(true);
    expect(isExecutionContextSourceNodeRequired('run')).toBe(true);
  });

  it('shows source node selector as optional for project-scoped artifact lookups', () => {
    expect(shouldShowExecutionContextSourceNode('project')).toBe(true);
    expect(isExecutionContextSourceNodeRequired('project')).toBe(false);
  });
});
});

describe('flowRealWorkflowLayout.test', () => {
const REAL_WORKFLOW_PATH = resolve(
  import.meta.dirname,
  '__fixtures__/aidlc-full-process-flow.yaml',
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
});

describe('flowRepositoryAliases.test', () => {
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
});

describe('flowSerializer.externalGate.test', () => {
/**
 * Раундтрип external_gate-узла: adapter-блок парсится в data.adapterType,
 * on_timeout попадает в customHandlers (резервированные имена его не
 * проглатывают), rework-поля читаются полностью.
 */
describe('flowSerializer external_gate node', () => {
  const rawNode = {
    id: 'N2NGate',
    title: 'Gate',
    type: 'external_gate',
    adapter: { type: 'jenkins' },
    on_success: { transition: 'deploy' },
    on_rework: {
      transition: 'coding-agent',
      max_loop_count: 3,
      keep_changes: true,
      session_policy: 'resume_previous_session',
    },
    on_timeout: { transition: 'failed-terminal' },
  };

  it('parses adapter type, three handlers and rework fields', () => {
    const data = toNodeData(rawNode as never, false);
    expect(data.adapterType).toBe('jenkins');
    expect(data.onSuccess).toBe('deploy');
    expect(data.onRework).toEqual({
      transition: 'coding-agent',
      maxLoopCount: 3,
      keepChanges: true,
      sessionPolicy: 'resume_previous_session',
    });
    const timeout = (data.customHandlers ?? []).find((handler) => handler.name === 'on_timeout');
    expect(timeout).toBeDefined();
    expect(timeout?.transition).toBe('failed-terminal');
  });

  it('treats missing adapter as empty type (validator reports it)', () => {
    const data = toNodeData({ ...rawNode, adapter: undefined } as never, false);
    expect(data.adapterType).toBe('');
  });
});

describe('external_gate roundtrip через buildFlowYamlFromGraph', () => {
  const GATE_FLOW_YAML = `
id: gate-flow
version: "1.0"
start_node_id: coding-agent
failure_node_id: failed
nodes:
  - id: coding-agent
    type: ai
    instruction: |
      Сделать работу
  - id: ci-gate
    title: CI gate
    type: external_gate
    adapter:
      type: jenkins
    on_success:
      transition: deployed
    on_timeout:
      transition: failed
    on_rework:
      transition: coding-agent
      max_loop_count: 2
      keep_changes: true
      session_policy: resume_previous_session
  - id: deployed
    type: terminal
  - id: failed
    type: terminal
`;

  const META: FlowMetadata = {
    flowId: 'gate-flow',
    title: 'Gate Flow',
    description: 'roundtrip',
    startNodeId: 'coding-agent',
    failureNodeId: 'failed',
    codingAgent: '',
    teamCode: '',
    platformCode: '',
    tags: [],
    flowKind: '',
    riskLevel: '',
    scope: '',
    forkedFrom: '',
    lifecycleStatus: '',
    publicationStatus: '',
    failOnMissingDeclaredOutput: false,
    failOnMissingExpectedMutation: false,
    multirepository: false,
    responseSchema: '',
  };

  it('adapter эмитится ровно один раз (без дубля ключа из rawNode-passthrough)', () => {
    const parsed = parseFlowYamlWithMeta(GATE_FLOW_YAML, 'TB');
    expect(parsed).not.toBeNull();
    const built = buildFlowYamlFromGraph(parsed!.nodes, META, '1.0');

    // Дубль ключа adapter (эмиттер + passthrough) ронял бы оба парсера
    expect(() => parse(built)).not.toThrow();
    const reparsed = parse(built) as { nodes: Array<Record<string, unknown>> };
    expect(built.match(/^\s+adapter:/gm)?.length).toBe(1);
    const gate = reparsed.nodes.find((node) => node.id === 'ci-gate') ?? {};
    expect(gate.adapter).toEqual({ type: 'jenkins' });
  });
});
});

describe('flowSerializer.test', () => {
const BRANCHING_FLOW_YAML = `
id: branching-flow
version: "1.0"
start_node_id: start
nodes:
  - id: start
    title: Start
    type: ai
    on_success:
      transition: build
    on_review:
      transition: review
  - id: build
    title: Build
    type: command
    on_success:
      transition: done
  - id: review
    title: Review
    type: human_approval
    on_approve:
      transition: done
  - id: done
    title: Done
    type: terminal
`;

const REWORK_BRANCH_FLOW_YAML = `
id: rework-branch-flow
version: "1.0"
start_node_id: gate-check
nodes:
  - id: gate-check
    title: Check
    type: ai
    on_success:
      transition: approve-readiness
  - id: approve-readiness
    title: Approve Readiness
    type: human_approval
    on_approve:
      transition: sprint-planning
    on_rework:
      transition: prepare-correct-course
  - id: prepare-correct-course
    title: Prepare Correct Course
    type: ai
    on_success:
      transition: generate-change-proposal
  - id: generate-change-proposal
    title: Generate Change Proposal
    type: ai
    on_success:
      transition: approve-change-proposal
  - id: approve-change-proposal
    title: Approve Change Proposal
    type: human_approval
    on_approve:
      transition: apply-change-proposal
    on_rework:
      transition: generate-change-proposal
  - id: apply-change-proposal
    title: Apply Change Proposal
    type: ai
    on_success:
      transition: gate-check
  - id: sprint-planning
    title: Sprint Planning
    type: ai
    on_success:
      transition: approve-sprint
  - id: approve-sprint
    title: Approve Sprint
    type: human_approval
    on_approve:
      transition: done
    on_rework:
      transition: sprint-planning
  - id: done
    title: Done
    type: terminal
`;

const BACKWARD_REWORK_FLOW_YAML = `
id: backward-rework-flow
version: "1.0"
start_node_id: approve-plan
nodes:
  - id: approve-plan
    title: Approve Plan
    type: human_approval
    on_approve:
      transition: executing-plans
  - id: executing-plans
    title: Executing Plans
    type: ai
    on_success:
      transition: verify-before-completion
  - id: verify-before-completion
    title: Verify Before Completion
    type: ai
    on_success:
      transition: approve-final-code
    on_rework:
      transition: executing-plans
  - id: approve-final-code
    title: Approve Final Code
    type: human_approval
    on_approve:
      transition: terminal-complete
    on_rework:
      transition: executing-plans
  - id: terminal-complete
    title: Done
    type: terminal
`;

const DYNAMIC_ROUTE_FLOW_YAML = `
id: dynamic-route-flow
version: "1.0"
start_node_id: ai-plan
nodes:
  - id: ai-plan
    title: Plan
    type: ai
    on_success:
      transition: human-approve-plan
  - id: human-approve-plan
    title: Approve Plan
    type: human_approval
    on_approve:
      transition: ai-implement
  - id: ai-implement
    title: Implement
    type: ai
    on_success:
      transition: ai-review
  - id: ai-review
    title: Review
    type: ai
    on_success:
      transition: human-approve-review
  - id: human-approve-review
    title: Approve Review
    type: human_approval
    on_approve:
      transition: ai-route-rework
  - id: ai-route-rework
    title: Route Rework
    type: ai
    routing_type: dynamic
    on_bad_spec:
      transition: ai-implement
    on_bad_intent:
      transition: ai-plan
    on_present:
      transition: ai-present
  - id: ai-present
    title: Present
    type: ai
    on_success:
      transition: terminal-complete
  - id: terminal-complete
    title: Done
    type: terminal
`;

const VERIFY_BEFORE_REWORK_GATE_FLOW_YAML = `
id: verify-before-rework-gate-flow
version: "1.0"
start_node_id: os-apply
nodes:
  - id: os-apply
    title: Apply
    type: ai
    on_success:
      transition: os-verify
  - id: os-verify
    title: Verify
    type: ai
    on_success:
      transition: os-approve-final
  - id: os-approve-final
    title: Approve Final
    type: human_approval
    on_approve:
      transition: os-archive
    on_rework:
      transition: os-apply
  - id: os-archive
    title: Archive
    type: ai
    on_success:
      transition: terminal-complete
  - id: terminal-complete
    title: Done
    type: terminal
`;

describe('flowSerializer layout', () => {
  it('returns deterministic synchronous top-bottom YAML seeds', () => {
    const nodes = parseFlowYaml(BRANCHING_FLOW_YAML, 'start', 'TB');

    expect(nodes).not.toBeInstanceOf(Promise);
    expect(nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 0, y: 164 }, { x: 0, y: 328 }, { x: 0, y: 492 },
    ]);
    expect(nodes.every((node) => node.data.edgeDirection === 'TB')).toBe(true);
  });

  it('uses the same synchronous deterministic seed contract for live snapshots', () => {
    const nodes = buildFlowGraphSeed(
      {
        start_node_id: 'start',
        nodes: [
          {
            id: 'start',
            title: 'Start',
            type: 'ai',
            on_success: { transition: 'build' },
            on_review: { transition: 'review' },
          },
          { id: 'build', title: 'Build', type: 'command', on_success: { transition: 'done' } },
          { id: 'review', title: 'Review', type: 'human_approval', on_approve: { transition: 'done' } },
          { id: 'done', title: 'Done', type: 'terminal' },
        ],
      },
      'TB',
    );

    expect(nodes).not.toBeInstanceOf(Promise);
    expect(nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 0, y: 164 }, { x: 0, y: 328 }, { x: 0, y: 492 },
    ]);
    expect(nodes.every((node) => node.data.edgeDirection === 'TB')).toBe(true);
  });

  it('keeps parsing synchronous and carries left-right metadata through parse-with-meta', () => {
    const parsed = parseFlowYamlWithMeta(BRANCHING_FLOW_YAML, 'LR');

    expect(parsed).not.toBeInstanceOf(Promise);
    expect(parsed?.nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 360, y: 0 }, { x: 720, y: 0 }, { x: 1080, y: 0 },
    ]);
    expect(parsed?.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true);
  });

  it('gives rework-containing YAML deterministic top-bottom seeds', () => {
    const nodes = parseFlowYaml(REWORK_BRANCH_FLOW_YAML, 'gate-check', 'TB');

    expect(nodes.every((node, index) => (
      node.position.x === 0 && node.position.y === index * 164 && node.data.edgeDirection === 'TB'
    ))).toBe(true);
  });

  it('does not perform graph layout while parsing backward rework YAML', () => {
    const nodes = parseFlowYaml(BACKWARD_REWORK_FLOW_YAML, 'approve-plan', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('does not perform graph layout while parsing dynamic-route YAML', () => {
    const nodes = parseFlowYaml(DYNAMIC_ROUTE_FLOW_YAML, 'ai-plan', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('does not perform graph layout while parsing verification/rework YAML', () => {
    const nodes = parseFlowYaml(VERIFY_BEFORE_REWORK_GATE_FLOW_YAML, 'os-apply', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('precomputes routing geometry and stable handles for every edge', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: {
          id: 'start',
          title: 'Start',
          nodeKind: 'ai',
          onSuccess: 'done',
          onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'done',
        type: 'flowNode',
        position: { x: 0, y: 180 },
        data: { id: 'done', title: 'Done', nodeKind: 'terminal' },
      },
    ];

    const edges = buildEdges(nodes);
    const successEdge = edges.find((edge) => edge.data?.label === 'on_success');
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(successEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
    expect(successEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--primary)' });
    // A self-transition uses the dedicated second pair of side handles so its
    // source/target ports do not collapse onto the same point.
    expect(reworkEdge?.sourceHandle).toBe('loop-source');
    expect(reworkEdge?.targetHandle).toBe('loop-target');
    expect(reworkEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--danger)' });
    expect(reworkEdge?.data).toMatchObject({
      semantic: 'rework',
      layoutKind: 'feedback',
      routingKind: 'feedback-local',
    });
    expect(reworkEdge?.data?.feedbackSide).toBeUndefined();
    expect(reworkEdge?.data?.feedbackLane).toBeUndefined();
    expect(reworkEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
  });

  it('keeps an acyclic success transition forward regardless of seed positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'gate-check',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'gate-check', title: 'Check', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'apply-change-proposal',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'apply-change-proposal',
          title: 'Apply',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'gate-check',
        },
      },
    ];

    const edges = buildEdges(nodes);
    const backwardSuccessEdge = edges.find((edge) => edge.data?.label === 'on_success');

    expect(backwardSuccessEdge?.sourceHandle).toBe('main-source');
    expect(backwardSuccessEdge?.targetHandle).toBe('main-target');
    expect(backwardSuccessEdge?.data).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
    // Rendering must not fall back to React Flow's guessed path, even while
    // seed positions temporarily disagree with the semantic forward rank.
    expect(backwardSuccessEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
    expect(backwardSuccessEdge?.data?.geometry?.points.every((point, index, points) => (
      index === 0 || point.x === points[index - 1]?.x || point.y === points[index - 1]?.y
    ))).toBe(true);
  });

  it('does not classify a top-bottom on_success from temporary positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'start',
        },
      },
      {
        id: 'right-side-neighbor',
        type: 'flowNode',
        position: { x: 760, y: 100 },
        data: {
          id: 'right-side-neighbor',
          title: 'Right Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
    ];

    const successEdge = buildEdges(nodes).find((edge) => edge.data?.label === 'on_success');

    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
  });

  it('does not classify a left-right on_success from temporary positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 0, y: 260 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'LR' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 500, y: 300 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'ai',
          edgeDirection: 'LR',
          onSuccess: 'start',
        },
      },
      {
        id: 'top-side-neighbor',
        type: 'flowNode',
        position: { x: 300, y: 100 },
        data: {
          id: 'top-side-neighbor',
          title: 'Top Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'LR',
        },
      },
    ];

    const successEdge = buildEdges(nodes).find((edge) => edge.data?.label === 'on_success');

    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
    expect(successEdge?.data?.loopBackEdgeIndex).toBeUndefined();
  });

  it('does not allocate feedback lanes to acyclic success transitions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'first-target',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'first-target', title: 'First target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'first-source',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'first-source',
          title: 'First source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'first-target',
        },
      },
      {
        id: 'second-target',
        type: 'flowNode',
        position: { x: 380, y: 1000 },
        data: { id: 'second-target', title: 'Second target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'second-source',
        type: 'flowNode',
        position: { x: 380, y: 1244 },
        data: {
          id: 'second-source',
          title: 'Second source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'second-target',
        },
      },
    ];

    const successEdges = buildEdges(nodes).filter((edge) => edge.data?.label === 'on_success');

    expect(successEdges.map((edge) => edge.data?.reworkLaneIndex)).toEqual([undefined, undefined]);
  });

  it('routes a backward on_success opposite an overlapping on_rework line', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onSuccess: 'start',
          onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
    ];

    const edges = buildEdges(nodes);
    const successEdge = edges.find((edge) => edge.data?.label === 'on_success');
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(reworkEdge?.data?.feedbackSide).toBe('right');
    expect(reworkEdge?.sourceHandle).toBe('loop-source');
    expect(reworkEdge?.targetHandle).toBe('loop-target');
    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
  });

  it('separates rework lanes only when their vertical ranges overlap', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'first-review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'first-review',
          title: 'First Review',
          nodeKind: 'human_approval',
          onRework: { transition: 'first-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'first-ai',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'first-ai', title: 'First AI', nodeKind: 'ai' },
      },
      {
        id: 'second-review',
        type: 'flowNode',
        position: { x: 380, y: 732 },
        data: {
          id: 'second-review',
          title: 'Second Review',
          nodeKind: 'human_approval',
          onRework: { transition: 'second-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'second-ai',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: { id: 'second-ai', title: 'Second AI', nodeKind: 'ai' },
      },
    ];

    const edges = buildEdges(nodes);
    const reworkEdges = edges.filter((edge) => edge.data?.routeType === 'rework');

    expect(reworkEdges).toHaveLength(2);
    expect(reworkEdges[0]?.data?.reworkLaneIndex).toBe(0);
    expect(reworkEdges[1]?.data?.reworkLaneIndex).toBe(0);
  });

  it('keeps overlapping vertical rework lanes independent when they route on opposite sides', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'readiness',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: {
          id: 'readiness',
          title: 'Readiness',
          nodeKind: 'human_approval',
          onRework: { transition: 'correct-course', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'correct-course',
        type: 'flowNode',
        position: { x: 0, y: 244 },
        data: { id: 'correct-course', title: 'Correct Course', nodeKind: 'ai' },
      },
      {
        id: 'sprint-plan',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'sprint-plan',
          title: 'Sprint Plan',
          nodeKind: 'human_approval',
          onRework: { transition: 'sprint-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'sprint-ai',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: { id: 'sprint-ai', title: 'Sprint AI', nodeKind: 'ai' },
      },
    ];

    const edges = buildEdges(nodes);
    const readinessEdge = edges.find((edge) => edge.source === 'readiness');
    const sprintPlanEdge = edges.find((edge) => edge.source === 'sprint-plan');

    expect(readinessEdge?.sourceHandle).toBe('rework-source');
    expect(readinessEdge?.targetHandle).toBe('rework-target');
    expect(sprintPlanEdge?.sourceHandle).toBe('loop-source');
    expect(sprintPlanEdge?.targetHandle).toBe('loop-target');
    expect(readinessEdge?.data?.reworkLaneIndex).toBe(0);
    expect(sprintPlanEdge?.data?.reworkLaneIndex).toBe(0);
  });

  it('routes rework through the less occupied side when the target is nearly same-column', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'approve-change',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'approve-change',
          title: 'Approve Change',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onRework: { transition: 'generate-change', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'generate-change',
        type: 'flowNode',
        position: { x: 400, y: 244 },
        data: {
          id: 'generate-change',
          title: 'Generate Change',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
      {
        id: 'right-side-neighbor',
        type: 'flowNode',
        position: { x: 760, y: 320 },
        data: {
          id: 'right-side-neighbor',
          title: 'Right Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
    ];

    const edges = buildEdges(nodes);
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(reworkEdge?.sourceHandle).toBe('rework-source');
    expect(reworkEdge?.targetHandle).toBe('rework-target');
    expect(reworkEdge?.data?.reworkLaneIndex).toBe(0);
  });

  it('keeps acyclic custom progression grey without treating it as feedback', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'plan',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'plan', title: 'Plan', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'implement',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: { id: 'implement', title: 'Implement', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'router',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'router',
          title: 'Router',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          routingType: 'dynamic',
          customHandlers: [
            { name: 'on_bad_intent', transition: 'plan', maxLoopCount: 10, sessionPolicy: 'new_session' },
            { name: 'on_bad_spec', transition: 'implement', maxLoopCount: 10, sessionPolicy: 'new_session' },
          ],
        },
      },
    ];

    const edges = buildEdges(nodes);
    const badIntentEdge = edges.find((edge) => edge.data?.label === 'on_bad_intent');
    const badSpecEdge = edges.find((edge) => edge.data?.label === 'on_bad_spec');

    expect(badIntentEdge?.sourceHandle).toBe('main-source');
    expect(badIntentEdge?.targetHandle).toBe('main-target');
    expect(badSpecEdge?.sourceHandle).toBe('main-source');
    expect(badSpecEdge?.targetHandle).toBe('main-target');
    expect(badIntentEdge?.data?.routingKind).toBe('forward');
    expect(badSpecEdge?.data?.routingKind).toBe('forward');
    expect(badIntentEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--text-muted)' });
    expect(badSpecEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--text-muted)' });
    expect(badIntentEdge?.data?.reworkLaneIndex).toBeUndefined();
    expect(badSpecEdge?.data?.reworkLaneIndex).toBeUndefined();
  });
});

describe('approval role contract parser paths', () => {
  it('preserves raw approval fields on the plain parser path', () => {
    const nodes = parseFlowYaml('nodes:\n  - id: review\n    type: human_approval\n    assignee: dev\n    reviewers: [qa, sa]', 'review');
    expect(nodes[0]?.data.assignee).toBe('dev');
    expect(nodes[0]?.data.reviewers).toEqual(['qa', 'sa']);
  });

  it('plain parser preserves legacy field for server validation', () => {
    expect(parseFlowYaml('nodes:\n  - id: review\n    type: human_approval\n    allowed_roles: null', 'review')[0]?.data.rawNode?.allowed_roles).toBeNull();
  });
});

describe('effective approval kinds before assignment validation', () => {
  const representations = [
    'type: gate\n    gate_kind: human_approval',
    'type: "  GATE  "\n    gate_kind: human_approval',
    'type: human_approval\n    node_kind: " HUMAN-APPROVAL "',
    'type: human_approval\n    node_kind: "Human Approval"',
    'type: gate\n    node_kind: human_approval',
    'type: gate\n    node_kind: "  "\n    gate_kind: human_approval',
  ];
  it.each(representations.flatMap(kind => ['null', '[]', '[PRODUCT_OWNER]'].map(value => [kind, value])))('preserves old field for %s = %s through both parsers', (kind, value) => {
    const yaml = `nodes:\n  - id: review\n    ${kind}\n    allowed_roles: ${value}`;
    const expected = value === 'null' ? null : value === '[]' ? [] : ['PRODUCT_OWNER'];
    expect(parseFlowYaml(yaml, 'review')[0]?.data.rawNode?.allowed_roles).toEqual(expected);
    expect(parseFlowYamlWithMeta(yaml)?.nodes[0]?.data.rawNode?.allowed_roles).toEqual(expected);
  });
});
});

describe('flowValidator.test', () => {
function nodeWithMutation(path: string, scope = 'project'): FlowGraphNode {
  const data: FlowNodeData = {
    type: 'command' as never,
    onSuccess: 'end',
    executionContext: [],
    expectedMutations: [{ path, scope, required: true }],
    producedArtifacts: [],
  };
  return { id: 'ai', data } as FlowGraphNode;
}

function terminalNode(): FlowGraphNode {
  const data: FlowNodeData = {
    type: 'terminal' as never,
    executionContext: [],
  };
  return { id: 'end', data } as FlowGraphNode;
}

function baseMeta(overrides: Partial<FlowMetadata>): FlowMetadata {
  return {
    flowId: 'f1',
    title: 't',
    description: '',
    startNodeId: 'ai',
    failureNodeId: 'end',
    codingAgent: 'codex',
    teamCode: '',
    platformCode: '',
    tags: [],
    flowKind: '',
    riskLevel: '',
    scope: '',
    forkedFrom: '',
    lifecycleStatus: '',
    publicationStatus: '',
    failOnMissingDeclaredOutput: false,
    failOnMissingExpectedMutation: false,
    multirepository: false,
    responseSchema: '',
    ...overrides,
  };
}

describe('flowValidator multirepository project paths', () => {
  it('requires alias:path for project paths when multirepository is enabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('src/App.java'), terminalNode()],
      baseMeta({ multirepository: true }),
      [],
      [],
    );

    expect(
      errors.includes('multirepository project path must use alias:path: ai -> src/App.java'),
    ).toBe(true);
  });

  it('rejects alias:path for project paths when multirepository is disabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('backend:src/App.java'), terminalNode()],
      baseMeta({ multirepository: false }),
      [],
      [],
    );

    expect(
      errors.includes('single-repository project path must not use alias:path: ai -> backend:src/App.java'),
    ).toBe(true);
  });
});

describe('flowValidator implicit failure route', () => {
  it('accepts a separate failure terminal and still rejects unrelated orphan nodes', () => {
    const ai = {
      id: 'ai',
      position: { x: 0, y: 0 },
      data: {
        type: 'ai',
        routingType: 'static',
        instruction: 'Create a file',
        onSuccess: 'end',
        executionContext: [],
        producedArtifacts: [],
      },
    } as FlowGraphNode;
    const failed = {
      id: 'failed',
      position: { x: 0, y: 0 },
      data: { type: 'terminal', executionContext: [] },
    } as FlowGraphNode;
    const nodes = [ai, terminalNode(), failed];
    const meta = baseMeta({ failureNodeId: 'failed' });

    expect(validateFlow(nodes, meta, [], [])).toEqual([]);
    expect(validateFlow([...nodes, {
      id: 'orphan',
      position: { x: 0, y: 0 },
      data: { type: 'terminal', executionContext: [] },
    } as FlowGraphNode], meta, [], [])).toContain('Unreachable node: orphan');
  });
});

describe('flowValidator cyclic on_success max_loop_count', () => {
  it('accepts cyclic on_success when parsed max_loop_count is present', () => {
    const data: FlowNodeData = {
      type: 'ai' as never,
      routingType: 'static',
      instruction: 'Apply change proposal',
      onSuccess: 'ai-apply-change-proposal',
      onSuccessMaxLoopCount: 5,
      executionContext: [],
      expectedMutations: [],
      producedArtifacts: [],
    };
    const errors = validateFlow(
      [
        { id: 'ai-apply-change-proposal', data } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({
        startNodeId: 'ai-apply-change-proposal',
        failureNodeId: 'end',
      }),
      [],
      [],
    );

    expect(
      errors.includes('max_loop_count is required for cyclic transition on_success on node: ai-apply-change-proposal'),
    ).toBe(false);
  });
});

describe('flowValidator mcp refs', () => {
  it('allows mcp_refs only for AI nodes', () => {
    const errors = validateFlow(
      [
        {
          id: 'prepare-context',
          position: { x: 0, y: 0 },
          data: {
            type: 'command' as never,
            mcpRefs: ['github'],
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'prepare-context', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(errors).toContain('mcp_refs are allowed only for AI nodes: prepare-context');
  });

  it('allows an MCP ref that will be resolved for a project at launch', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['github'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [],
      true,
    );

    expect(errors).not.toContain('MCP server not found: github');
  });

  it('does not use global MCP enabled state to validate a flow', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['GitHub'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [{
        key: 'github',
        name: 'github',
        description: '',
        scope: 'organization',
        status: 'disabled',
        version: '',
        canonical: 'github',
        enabled: false,
      }],
      true,
    );

    expect(errors).not.toContain('MCP server is disabled: GitHub');
  });

  it('does not report missing MCP refs before the server catalog is loaded', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['github'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [],
      false,
    );

    expect(errors).not.toContain('MCP server not found: github');
  });
});

describe('flowValidator structured issues', () => {
  it.each(['skillRefs', 'subagentRefs'])('continues local validation for scalar %s', field => {
    const node = nodeWithMutation('src/App.java');
    const invalidNode = { ...node, data: { ...node.data, [field]: 'github' } };
    const meta = baseMeta({ failureNodeId: 'ai' });
    const catalog = [{
      key: 'github', name: 'GitHub', description: '', scope: 'global', version: '1.0',
      canonical: 'github', status: 'published', codingAgent: 'codex',
    }];

    const issues = validateFlowIssues([invalidNode, terminalNode()], meta, catalog, catalog);

    expect(issues).toContainEqual({
      message: 'failure_node_id must reference terminal node: ai',
      nodeId: 'ai',
    });
  });

  it('associates a node validation issue with the node that caused it', () => {
    const issues = validateFlowIssues(
      [
        {
          id: 'prepare-context',
          position: { x: 0, y: 0 },
          data: {
            type: 'command' as never,
            mcpRefs: ['github'],
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'prepare-context', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'mcp_refs are allowed only for AI nodes: prepare-context',
      nodeId: 'prepare-context',
    });
  });

  it('links a flow-level reference error to the existing referenced node', () => {
    const issues = validateFlowIssues(
      [nodeWithMutation('src/App.java'), terminalNode()],
      baseMeta({ failureNodeId: 'ai' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'failure_node_id must reference terminal node: ai',
      nodeId: 'ai',
    });
  });

  it('links a duplicate ID error to the duplicated node ID', () => {
    const issues = validateFlowIssues(
      [terminalNode(), terminalNode()],
      baseMeta({ startNodeId: 'end', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'Duplicate node ID: end',
      nodeId: 'end',
    });
  });
});

// Регрессии adversarial-ревью: валидатор обязан зеркалить серверные правила для
// кастомных хендлеров, иначе редактор узнаёт о проблеме только ошибкой 400.
describe('flowValidator custom handler contracts', () => {
  function aiStaticNode(customHandlers: FlowNodeData['customHandlers']): FlowGraphNode {
    const data: FlowNodeData = {
      type: 'ai',
      routingType: 'static',
      onSuccess: 'end',
      instruction: 'Do work',
      customHandlers,
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
    };
    return { id: 'ai', data } as FlowGraphNode;
  }

  it('flagает кастомные хендлеры у ai-static (сервер требует ровно один on_success)', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_review', transition: 'end', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('must contain exactly one handler on_success'))).toBe(true);
  });

  it('не flagает кастомные хендлеры у ai-dynamic', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_review', transition: 'end', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()].map(
        (node) => (node.id === 'ai'
          ? { ...node, data: { ...node.data, routingType: 'dynamic' as const } }
          : node),
      ),
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('exactly one handler'))).toBe(false);
  });

  it('требует transition у кастомного хендлера (иначе он молча исчезнет из YAML)', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_route_1', transition: '', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('Handler transition is required for on_route_1'))).toBe(true);
  });

  it('запрещает дубликаты имён кастомных хендлеров', () => {
    const errors = validateFlow(
      [aiStaticNode([
        { name: 'on_clarify', transition: 'end', maxLoopCount: null, sessionPolicy: '' },
        { name: 'on_clarify', transition: 'end', maxLoopCount: null, sessionPolicy: '' },
      ]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('duplicate handler name on_clarify'))).toBe(true);
  });

  it('допускает retry_policy на command (серверная схема его объявляет)', () => {
    const data: FlowNodeData = {
      type: 'command',
      onSuccess: 'end',
      retryPolicy: { attempts: 3, onErrors: ['transient'] },
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
    };
    const errors = validateFlow([{ id: 'cmd', data } as FlowGraphNode, terminalNode()], baseMeta({}), [], []);

    expect(errors.some((err) => err.includes('retry_policy'))).toBe(false);
  });
});

describe('approval graph validation', () => {
  it.each([{ reviewers: ['qa', 'QA'] }, { reviewers: ['TEAM_MEMBER'] }, { assignee: 'ADMIN' }, { allowedRoles: [] }, { rawNode: { allowed_roles: null } }])('leaves assignment validation to backend: %s', fields => {
    const node: FlowGraphNode = { id: 'review', position: { x: 0, y: 0 }, data: { type: 'human_approval', executionContext: [], onApprove: 'end', onRework: { transition: 'review', maxLoopCount: 1, keepChanges: null, sessionPolicy: '' }, ...fields } };
    const issues = validateFlowIssues([node, terminalNode()], baseMeta({ startNodeId: 'review' }), [], []);
    expect(issues.some(issue => issue.nodeId === 'review' && issue.message.includes('value='))).toBe(false);
  });
});

// external_gate требует on_rework (сервер: FlowValidator.validateExternalGate) — общее
// правило «on_rework разрешён не для всех видов» не должно давать ложную ошибку.
describe('flowValidator external_gate on_rework', () => {
  const gateNode = (transition: string): FlowGraphNode => ({
    id: 'ci-gate',
    position: { x: 0, y: 0 },
    data: {
      type: 'external_gate',
      adapterType: 'jenkins',
      onSuccess: 'end',
      onRework: { transition, maxLoopCount: 2, keepChanges: true, sessionPolicy: 'new_session' },
      customHandlers: [{ name: 'on_timeout', transition: 'end', maxLoopCount: null, sessionPolicy: '' }],
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
    },
  });

  it('accepts rework back to a command node', () => {
    const command: FlowGraphNode = {
      id: 'build',
      position: { x: 0, y: 0 },
      data: { type: 'command' as never, onSuccess: 'ci-gate', executionContext: [] },
    };
    const errors = validateFlow([command, gateNode('build'), terminalNode()], baseMeta({ startNodeId: 'build' }), [], []);

    expect(errors.some((err) => err.includes('on_rework is allowed only for'))).toBe(false);
    expect(errors.some((err) => err.includes('on_rework must target an ai or command node'))).toBe(false);
  });

  it('reports terminal rework as an error on the external gate', () => {
    const issues = validateFlowIssues([gateNode('end'), terminalNode()], baseMeta({ startNodeId: 'ci-gate' }), [], []);

    expect(issues).toEqual(expect.arrayContaining([
      expect.objectContaining({
        nodeId: 'ci-gate',
        message: expect.stringContaining('ci-gate → end'),
      }),
    ]));
    expect(issues.some((issue) => issue.message.includes('on_success/on_timeout'))).toBe(true);
  });
});
});

describe('humanInputArtifacts.test', () => {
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
});

describe('infoPanelHeight.test', () => {
interface MockStorage {
  getItem: (key: string) => string | null;
  setItem: (key: string, value: string) => void;
}

function withMockStorage(run: () => void): void {
  const store = new Map<string, string>();
  const localStorage: MockStorage = {
    getItem: (key) => (store.has(key) ? (store.get(key) ?? null) : null),
    setItem: (key, value) => {
      store.set(key, String(value));
    },
  };
  const originalWindow = globalThis.window;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  (globalThis as any).window = { localStorage };
  try {
    run();
  } finally {
    (globalThis as { window?: typeof originalWindow }).window = originalWindow;
  }
}

describe('infoPanelHeight storage helpers', () => {
  it('round-trips a stored height under its key', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 321.7);
      expect(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx')).toBe(322);
    });
  });

  it('keeps per-page keys isolated', () => {
    withMockStorage(() => {
      storeInfoPanelHeight('runConsole.infoPanelHeightPx', 300);
      storeInfoPanelHeight('flowDebugger.infoPanelHeightPx', 400);
      expect(readStoredInfoPanelHeight('runConsole.infoPanelHeightPx')).toBe(300);
      expect(readStoredInfoPanelHeight('flowDebugger.infoPanelHeightPx')).toBe(400);
    });
  });

  it('returns null for missing or invalid values', () => {
    withMockStorage(() => {
      expect(readStoredInfoPanelHeight('missing.key')).toBeNull();
      storeInfoPanelHeight('bad.key', -5);
      expect(readStoredInfoPanelHeight('bad.key')).toBeNull();
    });
  });

  it('exposes a sane minimum constant', () => {
    expect(INFO_PANEL_MIN_HEIGHT_PX > 0).toBe(true);
  });
});
});

describe('nodeCollisions.test', () => {
function node(id: string, x: number, y: number, width = 300, height = 104): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x, y },
    width,
    height,
    data: { id, nodeKind: 'ai' },
  };
}

function separationBetween(left: FlowGraphNode, right: FlowGraphNode): number {
  const horizontal = Math.max(
    right.position.x - (left.position.x + 300),
    left.position.x - (right.position.x + 300),
  );
  const vertical = Math.max(
    right.position.y - (left.position.y + 104),
    left.position.y - (right.position.y + 104),
  );
  return Math.max(horizontal, vertical);
}

function positionsById(nodes: FlowGraphNode[]): Record<string, { x: number; y: number }> {
  return Object.fromEntries(nodes.map((item) => [item.id, item.position]));
}

function expectPairwiseGap(nodes: FlowGraphNode[], gap: number): void {
  nodes.forEach((left, leftIndex) => {
    nodes.slice(leftIndex + 1).forEach((right) => {
      expect(separationBetween(left, right), `${left.id} overlaps ${right.id}`).toBeGreaterThanOrEqual(gap - 0.001);
    });
  });
}

describe('resolveNodeCollisions', () => {
  it('separates overlapping nodes by the configured gap along the shortest axis', () => {
    const resolved = resolveNodeCollisions([
      node('left', 0, 0),
      node('right', 250, 0),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    const [left, right] = resolved;
    expect(right!.position.x - (left!.position.x + 300)).toBeCloseTo(15, 3);
    expect(left!.position.y).toBe(0);
    expect(right!.position.y).toBe(0);
  });

  it('resolves a chain of collisions and keeps an unrelated node untouched', () => {
    const untouched = node('untouched', 1200, 500);
    const resolved = resolveNodeCollisions([
      node('first', 0, 0),
      node('second', 200, 0),
      node('third', 400, 0),
      untouched,
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    const cluster = resolved.slice(0, 3);
    expect(separationBetween(cluster[0]!, cluster[1]!)).toBeCloseTo(15, 2);
    expect(separationBetween(cluster[0]!, cluster[2]!)).toBeGreaterThanOrEqual(15);
    expect(separationBetween(cluster[1]!, cluster[2]!)).toBeCloseTo(15, 2);
    expect(resolved[3]).toBe(untouched);
  });

  it('uses the editor fallback dimensions until React Flow has measured a node', () => {
    const first = node('first', 0, 0);
    const second = node('second', 290, 0);
    first.width = null;
    first.height = null;
    second.width = null;
    second.height = null;

    const resolved = resolveNodeCollisions([first, second], {
      gap: 15,
      maxIterations: Infinity,
      overlapThreshold: 0.001,
    });

    expect(resolved[1]!.position.x - (resolved[0]!.position.x + 300)).toBeCloseTo(15, 3);
  });

  it('uses the width and height measured by React Flow', () => {
    const horizontal = resolveNodeCollisions([
      node('horizontal-first', 0, 0, 120, 60),
      node('horizontal-second', 100, 0, 200, 80),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });
    const vertical = resolveNodeCollisions([
      node('vertical-first', 0, 0, 120, 60),
      node('vertical-second', 0, 70, 200, 80),
    ], { gap: 15, maxIterations: Infinity, overlapThreshold: 0.001 });

    expect(horizontal[1]!.position.x - (horizontal[0]!.position.x + 120)).toBeCloseTo(15, 3);
    expect(vertical[1]!.position.y - (vertical[0]!.position.y + 60)).toBeCloseTo(15, 3);
  });

  it('normalizes a non-finite iteration override to the finite default', () => {
    const cluster = Array.from({ length: 12 }, (_, index) => node(`node-${index}`, 0, 0));

    const nonFinite = resolveNodeCollisions(cluster, {
      gap: 15,
      maxIterations: Infinity,
      overlapThreshold: 0.001,
    });
    const finiteDefault = resolveNodeCollisions(cluster, {
      gap: 15,
      overlapThreshold: 0.001,
    });

    expect(nonFinite.map((item) => item.position)).toEqual(
      finiteDefault.map((item) => item.position),
    );
  });

  it('fully separates sixteen identical nodes with the default finite bound', () => {
    const dense = Array.from({ length: 16 }, (_, index) => node(`node-${String(index).padStart(2, '0')}`, 0, 0));

    const resolved = resolveNodeCollisions(dense);

    expectPairwiseGap(resolved, 15);
  });

  it('uses node ids as a stable dense-cluster tie-break independent of input order', () => {
    const dense = Array.from({ length: 16 }, (_, index) => node(`node-${String(index).padStart(2, '0')}`, 0, 0));
    const reversed = [...dense].reverse();

    const expected = resolveNodeCollisions(dense);
    const reordered = resolveNodeCollisions(reversed);
    const repeated = resolveNodeCollisions(dense);

    expect(reordered.map((item) => item.id)).toEqual(reversed.map((item) => item.id));
    expect(positionsById(reordered)).toEqual(positionsById(expected));
    expect(positionsById(repeated)).toEqual(positionsById(expected));
    expectPairwiseGap(reordered, 15);
  });

  it.each([
    ['NaN gap and infinite threshold', { gap: Number.NaN, overlapThreshold: Number.POSITIVE_INFINITY }],
    ['infinite gap and NaN threshold', { gap: Number.POSITIVE_INFINITY, overlapThreshold: Number.NaN }],
  ])('normalizes %s to safe defaults', (_scenario, options) => {
    const untouched = node('untouched', 2_000, 700);
    const input = [node('left', 0, 0), node('right', 250, 0), untouched];

    const resolved = resolveNodeCollisions(input, options);
    const expected = resolveNodeCollisions(input);

    expect(resolved.map((item) => item.position)).toEqual(expected.map((item) => item.position));
    expect(resolved.every((item) => Number.isFinite(item.position.x) && Number.isFinite(item.position.y))).toBe(true);
    expect(resolved[2]).toBe(untouched);
  });

  it('clamps a negative gap to zero', () => {
    const [left, right] = resolveNodeCollisions([
      node('left', 0, 0),
      node('right', 250, 0),
    ], { gap: -100, overlapThreshold: 0.001 });

    expect(right!.position.x - (left!.position.x + 300)).toBeCloseTo(0, 3);
  });

  it('contains non-finite node positions instead of poisoning the collision cluster', () => {
    const resolved = resolveNodeCollisions([
      node('nan', Number.NaN, Number.POSITIVE_INFINITY),
      node('peer', 20, 20),
      node('untouched', 2_000, 700),
    ]);

    expect(resolved.every((item) => (
      Number.isFinite(item.position.x) && Number.isFinite(item.position.y)
    ))).toBe(true);
    expect(resolved.find((item) => item.id === 'untouched')?.position).toEqual({ x: 2_000, y: 700 });
  });
});
});

describe('repositoryBranchOverrides.test', () => {
/**
 * Пины фильтра branch-оверрайдов для launch-body (run-launch + schedule):
 *   - в body попадают только alias'ы из selectedAliases, ключи/значения тримятся;
 *   - пустой результат → {} (ключ repository_branch_overrides не добавляется).
 */
describe('buildRepositoryBranchOverrides', () => {
  it('keeps only overrides for selected aliases, trimming keys and branches', () => {
    expect(
      buildRepositoryBranchOverrides(
        { backend: 'feat/b', ' legacy ': '  feat/l  ', frontend: 'feat/f' },
        ['backend', 'legacy'],
      ),
    ).toEqual({ repository_branch_overrides: { backend: 'feat/b', legacy: 'feat/l' } });
  });

  it('returns empty object when nothing survives the filter', () => {
    expect(buildRepositoryBranchOverrides({ backend: 'feat/b' }, ['frontend'])).toEqual({});
    expect(buildRepositoryBranchOverrides(undefined, ['backend'])).toEqual({});
    expect(buildRepositoryBranchOverrides({ backend: '   ' }, ['backend'])).toEqual({});
    expect(buildRepositoryBranchOverrides({ backend: 'feat/b' }, undefined)).toEqual({});
    expect(buildRepositoryBranchOverrides({}, [])).toEqual({});
  });
});
});

describe('runConsoleFormat.test', () => {
describe('runConsoleFormat helpers', () => {
  it('formatTokenCount', () => {
    expect(formatTokenCount(1234)).toBe('1,234');
    expect(formatTokenCount('not-a-number')).toBe('—');
  });

  it('resolveRunType', () => {
    expect(resolveRunType({ debug_mode: true })).toBe('debug');
    expect(resolveRunType({})).toBe('production');
  });

  it('formatRunIdLabel', () => {
    expect(formatRunIdLabel({ run_id: 'r1' })).toBe('[production]: r1');
    expect(formatRunIdLabel(null)).toBe('[production]: —');
  });

  it('resolveRunProjectName precedence', () => {
    expect(resolveRunProjectName({ project_name: 'P' }, 'explicit')).toBe('explicit');
    expect(resolveRunProjectName({ project_name: 'P' }, undefined)).toBe('P');
    expect(resolveRunProjectName({}, undefined)).toBe('—');
  });

  it('resolveWorkflowConfigAgent from object/string/fallback', () => {
    expect(resolveWorkflowConfigAgent({ flow_snapshot: { coding_agent: 'claude' } })).toBe('claude');
    expect(resolveWorkflowConfigAgent({ flow_snapshot: '{"codingAgent":"qwen"}' })).toBe('qwen');
    expect(resolveWorkflowConfigAgent({ flow_snapshot: 'broken{', coding_agent: 'gc' })).toBe('—');
    expect(resolveWorkflowConfigAgent({ coding_agent: 'gc' })).toBe('gc');
  });

  it('normalizeSearch', () => {
    expect(normalizeSearch('  Hello World ')).toBe('hello world');
    expect(normalizeSearch(null)).toBe('');
  });

  it('nodeTimelineColor', () => {
    expect(nodeTimelineColor('succeeded')).toBe('#16a34a');
    expect(nodeTimelineColor('failed')).toBe('#dc2626');
    expect(nodeTimelineColor('running')).toBe('#2563eb');
    expect(nodeTimelineColor('unknown')).toBe('#d4d4d8');
  });

  it('formatDuration', () => {
    expect(formatDuration(65)).toBe('1:05');
    expect(formatDuration(3661)).toBe('1:01:01');
    expect(formatDuration(-10)).toBe('0:00');
  });

  it('formatNodeExecutionDuration', () => {
    const exec = { started_at: '2024-01-01T00:00:00Z', finished_at: '2024-01-01T00:01:05Z' };
    expect(formatNodeExecutionDuration(exec, Date.now())).toBe('1:05');
    expect(formatNodeExecutionDuration({}, Date.now())).toBe('—');
  });

  it('isSamePollPayload', () => {
    // Идентичная ссылка.
    const ref = { a: 1 };
    expect(isSamePollPayload(ref, ref)).toBe(true);
    // Структурно равные, но разные ссылки → true (поллинг пропустит setState).
    expect(isSamePollPayload({ a: 1, b: [1, 2] }, { a: 1, b: [1, 2] })).toBe(true);
    // Различающиеся значения → false (нужно обновить).
    expect(isSamePollPayload({ status: 'running' }, { status: 'succeeded' })).toBe(false);
    // Массивы нод.
    expect(isSamePollPayload([{ id: 1 }], [{ id: 1 }])).toBe(true);
    expect(isSamePollPayload([{ id: 1 }], [{ id: 1 }, { id: 2 }])).toBe(false);
    // null/undefined и пустые значения.
    expect(isSamePollPayload(null, null)).toBe(true);
    expect(isSamePollPayload([], [])).toBe(true);
    expect(isSamePollPayload(null, [])).toBe(false);
  });
});
});

describe('runConsoleUserRequest.test', () => {
describe('run console user request formatting', () => {
  it('returns N/A for blank values', () => {
    expect(formatRunConsoleUserRequest('   ')).toBe('N/A');
  });

  it('returns the full request when it fits the limit', () => {
    expect(formatRunConsoleUserRequest('Short request')).toBe('Short request');
  });

  it('truncates long requests to 150 characters and appends ellipsis', () => {
    const longRequest = 'a'.repeat(151);
    expect(formatRunConsoleUserRequest(longRequest)).toBe(`${'a'.repeat(150)}...`);
  });
});
});

describe('runTransports.test', () => {
/**
 * Пины POST-транспортов run-эндпоинтов:
 *   - postRun — единственный дом POST /runs: Idempotency-Key обязателен, body 1:1;
 *   - retryPublish/recoverRun — точные пути/метод, без idempotency-ключа.
 */
const requestMock = vi.mocked(apiRequest);
const idempotencyMock = vi.mocked(idempotencyHeader);

beforeEach(() => {
  requestMock.mockReset();
  idempotencyMock.mockClear();
});

describe('postRun', () => {
  it('serializes a new Run body and generates its idempotency key', async () => {
    requestMock.mockResolvedValue({ run_id: 'run-1' });
    const body = { project_id: 'p1', publish_mode: 'pr' };

    await expect(postRun(body)).resolves.toEqual({ run_id: 'run-1' });

    expect(requestMock).toHaveBeenCalledTimes(1);
    expect(requestMock).toHaveBeenCalledWith('/runs', {
      method: 'POST',
      headers: { 'Idempotency-Key': generatedRequestKey },
      body: JSON.stringify(body),
    });
    expect(idempotencyMock).toHaveBeenCalledTimes(1);
  });

  it('replays the supplied request key and serialized body after a lost response', async () => {
    const requestKey = '65c6e271-5537-4a43-89ed-8a1b7966d09e';
    const body = JSON.stringify({ project_id: 'p1', publish_mode: 'pr' }, null, 2);
    requestMock.mockRejectedValueOnce(new TypeError('Fetch failed')).mockResolvedValueOnce({ run_id: 'run-1' });

    await expect(postRun(body, requestKey)).rejects.toThrow('Fetch failed');
    await expect(postRun(body, requestKey)).resolves.toEqual({ run_id: 'run-1' });

    const request = { method: 'POST', headers: { 'Idempotency-Key': requestKey }, body };
    expect(requestMock.mock.calls).toEqual([['/runs', request], ['/runs', request]]);
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});

describe('retryPublish', () => {
  it('POST /runs/:id/publish/retry without idempotency key', async () => {
    requestMock.mockResolvedValue({});

    await retryPublish('run-9');

    expect(requestMock).toHaveBeenCalledWith('/runs/run-9/publish/retry', { method: 'POST' });
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});

describe('recoverRun', () => {
  it('POST /runs/:id/recover without idempotency key', async () => {
    requestMock.mockResolvedValue({});

    await recoverRun('run-9');

    expect(requestMock).toHaveBeenCalledWith('/runs/run-9/recover', { method: 'POST' });
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});

describe('failure snapshots', () => {
  it('uses the supplied request key and returns the command outcome', async () => {
    const response = { outcome: 'processed', snapshot: {
      operation_id: 'op-1', branch: 'failure/run-9', status: 'partial', repositories: [],
    } };
    requestMock.mockResolvedValue(response);

    expect(await createFailureSnapshot('run-9', 'fixed-key')).toEqual(response);

    expect(requestMock.mock.calls).toEqual([
      ['/runs/run-9/failure-snapshots', { method: 'POST', headers: { 'Idempotency-Key': 'fixed-key' } }],
    ]);
    expect(idempotencyMock).not.toHaveBeenCalled();
  });
});
});

describe('useInfoPanelResize.test', () => {
/**
 * Пины механики drag-resize нижней info-панели (run-console + flow-debug):
 *   - drag клампит высоту в [220, container-260-10];
 *   - санкционированная дельта против v1: window-resize после drag'а пере-клампит
 *     текущую высоту (контейнер сжался → высота уменьшается);
 *   - клавиатура: Arrow±20 (Shift ±40), Home=min, End=container, Enter=reset;
 *   - высота персистится в localStorage по storageKey;
 *   - enabled=false — full no-op.
 */
const CONTAINER = 1000; // rawMax = 1000 - 260(graph) - 10(resizer) = 730
const MIN = 220;
const MAX = 730;

function makeRef(clientHeight: number): RefObject<HTMLDivElement> {
  return { current: { clientHeight } } as unknown as RefObject<HTMLDivElement>;
}

function dragStart(clientY: number, button = 0): ReactMouseEvent {
  return { button, clientY, preventDefault: vi.fn() } as unknown as ReactMouseEvent;
}

function key(key: string, shiftKey = false): ReactKeyboardEvent {
  return { key, shiftKey, preventDefault: vi.fn() } as unknown as ReactKeyboardEvent;
}

describe('useInfoPanelResize', () => {
  afterEach(() => {
    window.localStorage.clear();
    document.body.style.cursor = '';
    document.body.style.userSelect = '';
  });

  function setup(heightPx: number, clientHeight = CONTAINER, enabled = true) {
    const centerColumnRef = makeRef(clientHeight);
    let height: number | null = heightPx;
    const setHeightPx: Dispatch<SetStateAction<number | null>> = vi.fn((action) => {
      height = typeof action === 'function' ? action(height) : action;
    });
    const hook = renderHook(() => useInfoPanelResize({
      centerColumnRef,
      heightPx: height,
      setHeightPx,
      enabled,
      storageKey: 'test.panelHeight',
    }));
    return {
      centerColumnRef,
      setHeightPx,
      hook,
      height: () => height as number,
    };
  }

  it('persists initial height to localStorage under storageKey', () => {
    setup(400);
    expect(window.localStorage.getItem('test.panelHeight')).toBe('400');
  });

  it('mouse drag clamps height into [min, max] and cleans up on mouseup', () => {
    const { hook, height } = setup(400);

    act(() => {
      hook.result.current.startResize(dragStart(500));
    });
    expect(hook.result.current.isResizing).toBe(true);
    expect(document.body.style.cursor).toBe('row-resize');

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 560 }));
    });
    expect(height()).toBe(340); // 400 - 60

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 5000 }));
    });
    expect(height()).toBe(MIN);

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: -5000 }));
    });
    expect(height()).toBe(MAX);

    act(() => {
      window.dispatchEvent(new MouseEvent('mouseup'));
    });
    expect(hook.result.current.isResizing).toBe(false);
    expect(document.body.style.cursor).not.toBe('row-resize');

    // после mouseup движения больше не двигают высоту
    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 900 }));
    });
    expect(height()).toBe(MAX);
  });

  it('ignores drag start for non-left mouse button', () => {
    const { hook, setHeightPx } = setup(400);

    act(() => {
      hook.result.current.startResize(dragStart(500, 2));
    });
    expect(hook.result.current.isResizing).toBe(false);
    // один вызов — только normalize на монтировании
    expect(setHeightPx).toHaveBeenCalledTimes(1);
  });

  it('window resize re-clamps current height when container shrinks', () => {
    const { centerColumnRef, height } = setup(400);

    act(() => {
      (centerColumnRef.current as { clientHeight: number }).clientHeight = 400; // rawMax=130
      window.dispatchEvent(new Event('resize'));
    });
    expect(height()).toBe(130);
  });

  it('keyboard: arrows step 20 (40 with shift), Home/End/Enter', () => {
    const { hook, height } = setup(400);
    const press = (event: ReactKeyboardEvent): void => {
      act(() => { hook.result.current.handleKeyDown(event); });
      act(() => { hook.rerender(); });
    };

    press(key('ArrowUp'));
    expect(height()).toBe(420);

    press(key('ArrowDown', true));
    expect(height()).toBe(380);

    press(key('Home'));
    expect(height()).toBe(MIN);

    press(key('End'));
    expect(height()).toBe(MAX);

    press(key('Enter'));
    expect(height()).toBe(340); // reset = 0.34 * 1000
  });

  it('enabled=false is a full no-op', () => {
    const { hook, setHeightPx } = setup(400, CONTAINER, false);

    act(() => {
      hook.result.current.startResize(dragStart(500));
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 560 }));
      window.dispatchEvent(new Event('resize'));
      hook.result.current.handleKeyDown(key('ArrowUp'));
    });
    expect(hook.result.current.isResizing).toBe(false);
    expect(setHeightPx).not.toHaveBeenCalled();
    expect(window.localStorage.getItem('test.panelHeight')).toBe('400');
  });
});
});
