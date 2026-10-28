// Слитный сьют: 3 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import type { CSSProperties, FC, ReactNode, ReactElement } from 'react';
import { render, screen, act, fireEvent, waitFor } from '@testing-library/react';
import { Position } from 'reactflow';
import { describe, expect, it, vi, afterEach, beforeEach } from 'vitest';
import { FlowEdge } from './FlowEdge';
import { FlowNode } from './FlowNode';
import { LiveGraph } from './LiveGraph';
import 'reactflow/dist/style.css';
import '../../../styles/styles.css';

// Канонический мок-харнесс reactflow: три исходных сьюта мокали пакет разными фабриками
// (FlowEdge — BaseEdge/EdgeLabelRenderer/getSmoothStepPath, FlowNode — Handle,
// LiveGraph — ReactFlow/useReactFlow/useStore/useUpdateNodeInternals). Union-фабрика со
// spread реала: каждый describe использует только свои компоненты-дубли, чужие
// экспорты остаются настоящими (Position и пр.).
const testState = vi.hoisted(() => ({
  layout: vi.fn(),
  finalize: vi.fn(),
  reactFlowProps: [] as Array<Record<string, unknown>>,
  fitView: vi.fn(),
  setCenter: vi.fn(),
  updateNodeInternals: vi.fn(),
  viewportInitialized: true,
  nodesMeasured: true,
}));

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  type BaseEdgeProps = { id?: string; markerEnd?: string; path?: string };
  type EdgeLabelRendererProps = { children?: ReactNode };
  type HandleProps = {
    className?: string;
    id?: string;
    isConnectableEnd?: boolean;
    isConnectableStart?: boolean;
    position?: string;
    style?: Record<string, unknown>;
    title?: string;
    type: string;
  };
  const BaseEdge: FC<BaseEdgeProps> = ({ id, markerEnd, path }) => (
    <path data-testid={id} data-marker-end={markerEnd} data-path={path} />
  );
  const EdgeLabelRenderer: FC<EdgeLabelRendererProps> = ({ children }) => <>{children}</>;
  const Handle: FC<HandleProps> = ({ className = '', id, isConnectableEnd, isConnectableStart, position, style, title, type }) => (
    <span
      className={`react-flow__handle ${className}`}
      data-handle-id={id ?? ''}
      data-handle-position={position}
      data-handle-type={type}
      data-is-connectable-end={String(isConnectableEnd)}
      data-is-connectable-start={String(isConnectableStart)}
      data-testid={`handle-${id ?? type}`}
      style={style as CSSProperties}
      title={title}
    />
  );
  return {
    ...actual,
    BaseEdge,
    EdgeLabelRenderer,
    getSmoothStepPath: () => ['M 0,0 L 1,1', 0, 0],
    Handle,
    Background: () => <div />,
    Controls: () => <div />,
    ReactFlowProvider: ({ children }: { children: ReactNode }) => <>{children}</>,
    ReactFlow: (props: Record<string, unknown>) => {
      testState.reactFlowProps.push(props);
      return <div data-testid="live-graph-canvas" />;
    },
    useReactFlow: () => ({
      fitView: testState.fitView,
      setCenter: testState.setCenter,
      viewportInitialized: testState.viewportInitialized,
    }),
    useStore: (selector: (state: unknown) => unknown) => selector({
      width: 1000,
      height: 600,
      nodeInternals: new Map(((testState.reactFlowProps.at(-1)?.nodes ?? []) as Array<{ id: string }>).map(
        (node) => [node.id, { ...node, width: testState.nodesMeasured ? 220 : 0, height: 90 }],
      )),
    }),
    useUpdateNodeInternals: () => testState.updateNodeInternals,
  };
});

vi.mock('@domains/runtime/lib', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/lib')>('@domains/runtime/lib');
  return {
    ...actual,
    runFlowGraphElkLayout: testState.layout,
    finalizeFlowGraphLayout: (...args: Parameters<typeof actual.finalizeFlowGraphLayout>) => {
      testState.finalize(...args);
      return actual.finalizeFlowGraphLayout(...args);
    },
  };
});

vi.mock('./FlowDirectionToggle', () => ({
  FlowDirectionToggle: ({ direction, onChange }: { direction: string; onChange: (direction: 'LR' | 'TB') => void }) => (
    <button type="button" onClick={() => onChange(direction === 'LR' ? 'TB' : 'LR')}>toggle</button>
  ),
}));

describe('FlowEdge.test', () => {
function renderEdge(edge: ReactElement): void {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  document.body.append(svg);
  render(edge, { container: svg as unknown as HTMLElement });
}

describe('FlowEdge', () => {
  it('renders precomputed routing geometry without graph-wide routing in the component', () => {
    renderEdge(
      <FlowEdge
        id="precomputed-feedback"
        source="late"
        target="early"
        sourceX={330}
        sourceY={500}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        data={{
          label: 'on_rework',
          routeType: 'rework',
          avoidNodeOverlap: true,
          nodeBounds: [{ x: 500, y: 200, width: 300, height: 104 }],
          geometry: {
            points: [
              { x: 330, y: 500 },
              { x: 720, y: 500 },
              { x: 720, y: 100 },
              { x: 330, y: 100 },
            ],
            labelPosition: { x: 500, y: 486 },
            side: 'right',
            lane: 1,
          },
        }}
      />,
    );

    expect(screen.getByTestId('precomputed-feedback').dataset.path)
      .toBe('M 330,500 L 720,500 L 720,100 L 330,100');
    expect(screen.getByText('on_rework')).toHaveStyle({
      transform: 'translate(-50%, -50%) translate(500px, 486px)',
    });
  });

  it('snaps precomputed feedback geometry to moving handles without rerouting the graph', () => {
    renderEdge(
      <FlowEdge
        id="moving-feedback"
        source="late"
        target="early"
        sourceX={430}
        sourceY={550}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        data={{
          routeType: 'rework',
          geometry: {
            points: [{ x: 330, y: 500 }, { x: 720, y: 500 }, { x: 720, y: 100 }, { x: 330, y: 100 }],
          },
        }}
      />,
    );

    expect(screen.getByTestId('moving-feedback').dataset.path)
      .toBe('M 430,550 L 720,550 L 720,100 L 330,100');
  });

  it('snaps precomputed forward geometry to freshly measured handles', () => {
    renderEdge(
      <FlowEdge
        id="measured-forward"
        source="decision"
        target="inline"
        sourceX={512}
        sourceY={106}
        targetX={682}
        targetY={302}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        data={{
          label: 'on_inline',
          routeType: 'custom',
          routingKind: 'forward',
          geometry: {
            points: [
              { x: 510, y: 104 },
              { x: 510, y: 204 },
              { x: 680, y: 204 },
              { x: 680, y: 300 },
            ],
          },
        }}
      />,
    );

    expect(screen.getByTestId('measured-forward').dataset.path)
      .toBe('M 512,106 L 512,204 L 682,204 L 682,302');
  });

  it('snaps subpixel geometry endpoints exactly to handles without moving an allocated label', () => {
    renderEdge(
      <FlowEdge
        id="subpixel-feedback"
        source="late"
        target="early"
        sourceX={330}
        sourceY={500}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        label="on_rework"
        data={{
          label: 'on_rework',
          routeType: 'rework',
          geometry: {
            points: [
              { x: 330.5, y: 500.5 },
              { x: 720, y: 500.5 },
              { x: 720, y: 100.5 },
              { x: 330.5, y: 100.5 },
            ],
            labelPosition: { x: 500, y: 486 },
          },
        }}
      />,
    );

    expect(screen.getByTestId('subpixel-feedback').dataset.path)
      .toBe('M 330,500 L 720,500 L 720,100 L 330,100');
    expect(screen.getByText('on_rework')).toHaveStyle({
      transform: 'translate(-50%, -50%) translate(500px, 486px)',
    });
  });

  it('keeps an allocated label when fixed handles differ by their visual radius', () => {
    renderEdge(
      <FlowEdge
        id="timeout-route"
        source="gate"
        target="done"
        sourceX={163.5}
        sourceY={363}
        targetX={163.5}
        targetY={497}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        data={{
          label: 'on_timeout',
          routeType: 'custom',
          geometry: {
            points: [
              { x: 162, y: 360 },
              { x: 162, y: 380 },
              { x: 180, y: 380 },
              { x: 180, y: 480 },
              { x: 162, y: 480 },
              { x: 162, y: 500 },
            ],
            labelPosition: { x: 235, y: 432 },
          },
        }}
      />,
    );

    expect(screen.getByTestId('timeout-route').dataset.path)
      .toBe('M 163.5,363 L 163.5,380 L 180,380 L 180,480 L 163.5,480 L 163.5,497');
    expect(screen.getByText('on_timeout')).toHaveStyle({
      transform: 'translate(-50%, -50%) translate(235px, 432px)',
    });
  });

  it('keeps malformed backward fallback loops visually separate', () => {
    const renderFallback = (id: string, parallelEdgeIndex: number): void => renderEdge(
      <FlowEdge
        id={id}
        source="node-a"
        target="node-b"
        sourceX={360}
        sourceY={120}
        targetX={120}
        targetY={120}
        sourcePosition={Position.Right}
        targetPosition={Position.Left}
        data={{ parallelEdgeIndex }}
      />,
    );
    renderFallback('first-loop', 0);
    renderFallback('second-loop', 1);

    expect(screen.getByTestId('first-loop').dataset.path).toBeTruthy();
    expect(screen.getByTestId('second-loop').dataset.path)
      .not.toBe(screen.getByTestId('first-loop').dataset.path);
  });

  it('renders an explicit arrow marker for rework edges', () => {
    renderEdge(
      <FlowEdge
        id="rework-left"
        source="review"
        target="implement"
        sourceX={30}
        sourceY={360}
        targetX={30}
        targetY={100}
        sourcePosition={Position.Left}
        targetPosition={Position.Left}
        data={{ label: 'on_rework', routeType: 'rework' }}
      />,
    );

    expect(screen.getByTestId('rework-left').dataset.markerEnd).toBe('url(#flow-edge-marker-rework-left)');
    expect(screen.getByTestId('flow-edge-marker-rework-left')).toHaveAttribute('markerUnits', 'userSpaceOnUse');
  });

  it('renders an on_timeout arrow marker the same size as on_rework', () => {
    renderEdge(
      <FlowEdge
        id="timeout-compact"
        source="gate"
        target="done"
        sourceX={150}
        sourceY={100}
        targetX={150}
        targetY={300}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        markerEnd="url(#default-marker)"
        data={{ label: 'on_timeout', routeType: 'custom' }}
      />,
    );

    expect(screen.getByTestId('timeout-compact').dataset.markerEnd)
      .toBe('url(#flow-edge-marker-timeout-compact)');
    expect(screen.getByTestId('flow-edge-marker-timeout-compact')).toHaveAttribute('markerUnits', 'userSpaceOnUse');
    expect(screen.getByTestId('flow-edge-marker-timeout-compact')).toHaveAttribute('markerWidth', '8');
    expect(screen.getByTestId('flow-edge-marker-timeout-compact')).toHaveAttribute('markerHeight', '8');
    expect(screen.getByTestId('flow-edge-marker-timeout-compact')).toHaveAttribute('viewBox', '0 0 8 8');
  });

  it('renders a tooltip on a highlighted existing connection', () => {
    renderEdge(
      <FlowEdge
        id="existing-success"
        source="source"
        target="target"
        sourceX={0}
        sourceY={0}
        targetX={0}
        targetY={100}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        data={{
          label: 'on_success',
          existingConnectionTooltip: 'Already connected: on_success',
        }}
      />,
    );

    expect(document.querySelector('svg title')).toHaveTextContent('Already connected: on_success');
    expect(screen.getByText('on_success')).toHaveAttribute('title', 'Already connected: on_success');
  });
});
});

describe('FlowNode.test', () => {
describe('FlowNode', () => {
  it('renders an invalid node with a visible validation error count', () => {
    const { container } = render(
      <FlowNode
        id="broken"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'broken',
          title: 'Broken node',
          nodeKind: 'ai',
          validationErrorCount: 2,
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-invalid');
    expect(screen.getByText('2')).toHaveClass('flow-node-validation-badge');
    expect(screen.getByRole('status', { name: '2 problems' })).toBeInTheDocument();
  });

  it('renders main handles top-bottom and rework handles on the left in top-bottom layout', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
        }}
      />,
    );

    expect(screen.getByTestId('handle-main-source')).toHaveAttribute('data-handle-position', 'bottom');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('data-handle-position', 'top');
    expect(screen.getByTestId('handle-rework-source')).toHaveAttribute('data-handle-position', 'left');
    expect(screen.getByTestId('handle-rework-target')).toHaveAttribute('data-handle-position', 'left');
  });

  it('defaults main handles to top-bottom when edge direction is missing', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
        }}
      />,
    );

    expect(screen.getByTestId('handle-main-source')).toHaveAttribute('data-handle-position', 'bottom');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('data-handle-position', 'top');
    expect(screen.getByTestId('handle-rework-source')).toHaveAttribute('data-handle-position', 'left');
    expect(screen.getByTestId('handle-rework-target')).toHaveAttribute('data-handle-position', 'left');
  });

  it('colors side handles by the route type currently using them', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          handleRouteTypes: {
            loopSource: 'rework',
            loopTarget: 'main',
            reworkSource: 'main',
            reworkTarget: 'rework',
          },
        }}
      />,
    );

    expect(screen.getByTestId('handle-loop-source')).toHaveClass('flow-node-handle-rework');
    expect(screen.getByTestId('handle-loop-target')).toHaveClass('flow-node-handle-main');
    expect(screen.getByTestId('handle-rework-source')).toHaveClass('flow-node-handle-main');
    expect(screen.getByTestId('handle-rework-target')).toHaveClass('flow-node-handle-rework');
    expect(screen.getByTestId('handle-main-source')).toHaveClass('flow-node-handle-unused');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-unused');
  });

  it('marks custom route nodes and handles with a grey custom class', () => {
    const { container } = render(
      <FlowNode
        id="router"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'router',
          title: 'Router',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          handleRouteTypes: {
            loopSource: 'custom',
            loopTarget: 'custom',
          },
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('flow-node-has-custom-route');
    expect(screen.getByTestId('handle-loop-source')).toHaveClass('flow-node-handle-custom');
    expect(screen.getByTestId('handle-loop-target')).toHaveClass('flow-node-handle-custom');
  });

  it('highlights the target node without showing empty connection points while dragging', () => {
    const { container } = render(
      <FlowNode
        id="target"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'target',
          title: 'Target',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          connectionTargetState: 'available',
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-available');
    for (const handleId of [
      'main-target',
      'rework-target',
      'loop-target',
      'main-source',
      'rework-source',
      'loop-source',
    ]) {
      const handle = screen.getByTestId(`handle-${handleId}`);
      expect(handle).toHaveClass('flow-node-handle-unused');
      expect(handle).not.toHaveClass('flow-node-handle-connection-candidate');
    }
  });

  it('marks an existing connection target and names the occupied route on its handles', () => {
    const { container } = render(
      <FlowNode
        id="target"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'target',
          title: 'Target',
          nodeKind: 'ai',
          connectionInProgress: true,
          connectionTargetState: 'existing',
          connectionExistingRoutes: ['on_success'],
          handleRouteTypes: {
            mainTarget: 'main',
          },
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-connection-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('title', 'Already connected: on_success');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'true');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('all');
  });

  it('dims handles on nodes that cannot receive the dragged connection', () => {
    const { container } = render(
      <FlowNode
        id="source"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'source',
          title: 'Source',
          nodeKind: 'ai',
          connectionInProgress: true,
          connectionTargetState: 'unavailable',
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-unavailable');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-unused');
    expect(screen.getByTestId('handle-main-target')).not.toHaveClass('flow-node-handle-connection-unavailable');
    expect(screen.getByTestId('handle-easy-connect-source')).toHaveAttribute('data-is-connectable-start', 'false');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'false');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('none');
  });

  it('uses the node body for new connections and exposes a dedicated drag grip', () => {
    const { container } = render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
        }}
      />,
    );

    expect(container.querySelector('.flow-node-header')).not.toHaveClass('flow-node-drag-handle');
    expect(screen.getByTitle('Move node')).toHaveClass('flow-node-drag-handle');
    const sourceHandle = screen.getByTestId('handle-easy-connect-source');
    expect(sourceHandle).toHaveClass('flow-node-easy-connect-handle');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-start', 'true');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-end', 'false');
    const sourceHandleStyle = getComputedStyle(sourceHandle);
    expect(sourceHandleStyle.height).toBe('100%');
    expect(sourceHandleStyle.opacity).toBe('0');
    expect(sourceHandleStyle.pointerEvents).toBe('all');
    expect(sourceHandleStyle.width).toBe('100%');
    expect(screen.getByTestId('handle-easy-connect-target')).toHaveAttribute('data-is-connectable-start', 'false');
    expect(screen.getByTestId('handle-easy-connect-target')).toHaveAttribute('data-is-connectable-end', 'false');

    for (const handleId of [
      'main-target',
      'rework-target',
      'loop-target',
      'rework-source',
      'loop-source',
      'main-source',
    ]) {
      const handle = screen.getByTestId(`handle-${handleId}`);
      expect(handle).toHaveAttribute('data-is-connectable-start', 'false');
      expect(handle).toHaveAttribute('data-is-connectable-end', 'false');
    }
  });

  it('switches the node body from a source to an eligible target during connection drag', () => {
    render(
      <FlowNode
        id="target"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'target',
          title: 'Target',
          nodeKind: 'ai',
          connectionInProgress: true,
          connectionTargetState: 'available',
        }}
      />,
    );

    const sourceHandle = screen.getByTestId('handle-easy-connect-source');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-start', 'false');
    expect(getComputedStyle(sourceHandle).pointerEvents).toBe('none');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'true');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('all');
  });

  it('does not advertise the drag grip when the graph is read-only', () => {
    render(
      <FlowNode
        id="readonly"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable={false}
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'readonly',
          title: 'Read only',
          nodeKind: 'ai',
        }}
      />,
    );

    expect(screen.queryByTitle('Move node')).not.toBeInTheDocument();
  });
});
});

describe('LiveGraph.test', () => {
type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

function snapshot(ids: string[] = ['start', 'done']): Record<string, unknown> {
  return {
    start_node_id: ids[0],
    nodes: ids.map((id, index) => ({
      id,
      title: id,
      type: index === ids.length - 1 ? 'terminal' : 'ai',
      ...(index < ids.length - 1 ? { on_success: { transition: ids[index + 1] } } : {}),
    })),
  };
}

function snapshotWithFeedback(): Record<string, unknown> {
  const value = snapshot() as { nodes: Array<Record<string, unknown>> };
  value.nodes[1] = {
    ...value.nodes[1],
    on_rework: { transition: 'start', max_loop_count: 2 },
  };
  return value;
}

function layoutResult(ids: string[], offset: number, direction: 'LR' | 'TB' = 'LR') {
  return {
    nodes: ids.map((id, index) => ({
      id,
      type: 'flowNode',
      position: { x: offset + index * 420, y: offset },
      data: {
        id,
        title: id,
        nodeKind: index === ids.length - 1 ? 'terminal' : 'ai',
        edgeDirection: direction,
        ...(index < ids.length - 1 ? { onSuccess: ids[index + 1] } : {}),
      },
    })),
    edges: [],
  };
}

function workflowEdgeId(
  source: string,
  target: string,
  label: string,
  visualRouteType: 'main' | 'outcome' | 'rework' | 'custom' = 'main',
  occurrence = 0,
): string {
  return JSON.stringify([source, target, label, visualRouteType, occurrence]);
}

function layoutResultWithForwardGeometry(ids: string[], offset: number) {
  return {
    ...layoutResult(ids, offset),
    edges: [{
      id: workflowEdgeId(ids[0]!, ids[1]!, 'on_success'),
      source: ids[0],
      target: ids[1],
      data: {
        layoutKind: 'forward' as const,
        geometry: { points: [{ x: 30, y: 30 }, { x: 40, y: 40 }] },
      },
    }],
  };
}

function latestProps(): Record<string, unknown> {
  return testState.reactFlowProps[testState.reactFlowProps.length - 1] ?? {};
}

describe('LiveGraph ELK layout controller', () => {
  beforeEach(() => {
    testState.layout.mockReset();
    testState.finalize.mockReset();
    testState.reactFlowProps = [];
    testState.fitView.mockReset().mockReturnValue(true);
    testState.viewportInitialized = true;
    testState.nodesMeasured = true;
    testState.setCenter.mockReset();
    testState.updateNodeInternals.mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    document.body.innerHTML = '';
  });

  it('focuses a requested node and repeats the same target for a new click', async () => {
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive />);
    await waitFor(() => expect((latestProps().edges as unknown[])).toHaveLength(1));
    const props = { flowSnapshot: snapshot(), isActive: true };
    rerender(<LiveGraph {...props} focusRequest={{ nodeId: 'start', requestId: 1 }} />);
    expect(testState.fitView).toHaveBeenLastCalledWith({
      nodes: [expect.objectContaining({ id: 'start' })], duration: 400, padding: 1.25, maxZoom: 1.2,
    });
    rerender(<LiveGraph {...props} focusRequest={{ nodeId: 'start', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(2);
  });

  it('waits for layout and viewport measurements and keeps only the latest request', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValue(pending.promise);
    testState.viewportInitialized = false;
    testState.nodesMeasured = false;
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'start', requestId: 1 }} />);
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).not.toHaveBeenCalled();
    await act(async () => pending.resolve(layoutResult(['start', 'done'], 500)));
    expect(testState.fitView).not.toHaveBeenCalled();
    testState.viewportInitialized = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).not.toHaveBeenCalled();
    testState.nodesMeasured = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} focusRequest={{ nodeId: 'done', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.fitView).toHaveBeenCalledWith(expect.objectContaining({
      nodes: [expect.objectContaining({ id: 'done', position: { x: 920, y: 500 } })],
    }));
  });

  it('cancels automatic timers and ignores polling after manual navigation', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} />);
    await act(async () => {});
    const focusRequest = { nodeId: 'start', requestId: 1 };
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} focusRequest={focusRequest} />);
    await act(async () => vi.advanceTimersByTime(500));
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} focusRequest={focusRequest}
      nodeExecutions={[{ node_id: 'done', started_at: '2026-09-18', status: 'succeeded' }]} />);
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.setCenter).not.toHaveBeenCalled();
  });

  it('refocuses after direction layout and resumes following a subsequent active node change', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValueOnce(layoutResult(['start', 'done'], 10, 'TB'))
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 800, 'LR'));
    const focusRequest = { nodeId: 'start', requestId: 1 };
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    await act(async () => {});
    // Simulate the store update after ReactFlow receives layouted nodes.
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));
    await act(async () => {});
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="done" focusRequest={focusRequest} />);
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({
      nodes: [expect.objectContaining({ id: 'start', position: { x: 800, y: 800 } })],
    }));
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive activeNodeId="start" focusRequest={focusRequest} />);
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.setCenter).toHaveBeenCalledTimes(1);
  });

  it('does not consume an unsuccessful focus and retries when readiness changes', async () => {
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} isActive />);
    await waitFor(() => expect((latestProps().edges as unknown[])).toHaveLength(1));
    testState.fitView.mockReturnValueOnce(false);
    const focusRequest = { nodeId: 'start', requestId: 1 };
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    testState.nodesMeasured = false;
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    testState.nodesMeasured = true;
    rerender(<LiveGraph flowSnapshot={snapshot()} isActive focusRequest={focusRequest} />);
    expect(testState.fitView).toHaveBeenCalledTimes(2);
  });

  it('ignores missing targets and accepts the next valid request', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    const { rerender, unmount } = render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done"
      focusRequest={{ nodeId: 'missing', requestId: 1 }} />);
    await act(async () => {});
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).not.toHaveBeenCalled();
    expect(testState.setCenter).not.toHaveBeenCalled();
    rerender(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" focusRequest={{ nodeId: 'start', requestId: 2 }} />);
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    unmount();
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.setCenter).not.toHaveBeenCalled();
  });

  it('preserves automatic centering and fit without a manual request', async () => {
    vi.useFakeTimers();
    testState.layout.mockResolvedValue(layoutResult(['start', 'done'], 10));
    render(<LiveGraph flowSnapshot={snapshot()} activeNodeId="done" isActive={false} />);
    await act(async () => {});
    await act(async () => vi.advanceTimersByTime(500));
    expect(testState.setCenter).toHaveBeenCalledWith(540, 55, { zoom: 1.2, duration: 400 });
    expect(testState.fitView).toHaveBeenCalledWith({ duration: 400, padding: 0.15 });
  });

  it('relayouts for structural snapshot and direction changes, not status-only polling', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const second = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[]} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[{
      node_id: 'start', started_at: '2026-08-26T12:00:00Z', status: 'running', error_code: null,
    }]} initialDirection="LR" />);
    expect(testState.layout).toHaveBeenCalledTimes(1);

    await act(async () => first.resolve(layoutResult(['start', 'done'], 10)));
    await waitFor(() => expect((latestProps().nodes as Array<{ data: { runStatus?: string } }>)[0]?.data.runStatus).toBe('running'));

    rerender(<LiveGraph flowSnapshot={snapshot()} nodeExecutions={[]} initialDirection="TB" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => second.resolve(layoutResult(['start', 'done'], 20)));
  });

  it('reuses routed geometry for a cloned identical snapshot and status-only polling', async () => {
    testState.layout.mockResolvedValueOnce(layoutResult(['start', 'done'], 10));
    const initialSnapshot = snapshot();
    const { rerender } = render(
      <LiveGraph flowSnapshot={initialSnapshot} nodeExecutions={[]} initialDirection="TB" />,
    );

    await waitFor(() => expect((latestProps().edges as Array<unknown>)).toHaveLength(1));
    const routingCalls = testState.finalize.mock.calls.length;
    expect(routingCalls).toBe(1);
    const pollingSnapshot = structuredClone(initialSnapshot) as {
      nodes: Array<Record<string, unknown>>;
    };
    pollingSnapshot.nodes[0]!.title = 'renamed without topology change';

    rerender(<LiveGraph
      flowSnapshot={pollingSnapshot}
      nodeExecutions={[{
        node_id: 'start', started_at: '2026-08-26T12:00:00Z', status: 'running', error_code: null,
      }]}
      initialDirection="TB"
    />);

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data: { runStatus?: string } }>)[0]?.data.runStatus,
    ).toBe('running'));
    expect((latestProps().nodes as Array<{ data: { title?: string } }>)[0]?.data.title)
      .toBe('renamed without topology change');
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).toHaveBeenCalledTimes(routingCalls);
  });

  it('invalidates React Flow handle internals when direction changes', async () => {
    testState.layout
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 10, 'TB'))
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 20, 'LR'));
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect((latestProps().nodes as Array<unknown>)).toHaveLength(2));
    testState.updateNodeInternals.mockClear();
    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
        (node) => node.data?.edgeDirection === 'LR',
      ),
    ).toBe(true));
    await waitFor(() => expect(testState.updateNodeInternals).toHaveBeenCalledWith(['start', 'done']));
  });

  it('keeps positions but switches handles to the requested direction after layout rejection', async () => {
    const directionFailure = new Error('LR worker failure');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout
      .mockResolvedValueOnce(layoutResult(['start', 'done'], 30, 'TB'))
      .mockRejectedValueOnce(directionFailure);
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect(
      (latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
        (node) => node.data?.edgeDirection === 'TB',
      ),
    ).toBe(true));
    const positions = (latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position);
    testState.updateNodeInternals.mockClear();

    fireEvent.click(screen.getByRole('button', { name: 'toggle' }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalledWith(
      'Failed to arrange flow nodes with ELK', directionFailure,
    ));
    expect((latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position))
      .toEqual(positions);
    expect((latestProps().nodes as Array<{ data?: { edgeDirection?: string } }>).every(
      (node) => node.data?.edgeDirection === 'LR',
    )).toBe(true);
    expect(testState.updateNodeInternals).toHaveBeenCalledWith(['start', 'done']);
  });

  it('reroutes a feedback-only snapshot update without another ELK request', async () => {
    const initial = deferred<ReturnType<typeof layoutResultWithForwardGeometry>>();
    const unexpected = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(initial.promise).mockReturnValueOnce(unexpected.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await act(async () => initial.resolve(layoutResultWithForwardGeometry(['start', 'done'], 30)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'start', 'done',
    ]));
    const positions = (latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position);
    const forwardGeometry = (latestProps().edges as Array<{
      data?: { semantic?: string; geometry?: unknown };
    }>).find((edge) => edge.data?.semantic === 'success')?.data?.geometry;
    const routingCalls = testState.finalize.mock.calls.length;

    rerender(<LiveGraph flowSnapshot={snapshotWithFeedback()} initialDirection="TB" />);

    await waitFor(() => expect((latestProps().edges as Array<{ data?: { routingKind?: string } }>).some(
      (edge) => edge.data?.routingKind === 'feedback-local',
    )).toBe(true));
    expect((latestProps().edges as Array<{ data?: { semantic?: string; geometry?: unknown } }>).find(
      (edge) => edge.data?.semantic === 'success',
    )?.data?.geometry).toEqual(forwardGeometry);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).toHaveBeenCalledTimes(routingCalls + 1);
    expect((latestProps().nodes as Array<{ position: unknown }>).map((node) => node.position)).toEqual(positions);
  });

  it('finalizes a pending ELK result once against the latest feedback topology', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot()} initialDirection="TB" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshotWithFeedback()} initialDirection="TB" />);
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(testState.finalize).not.toHaveBeenCalled();

    act(() => pending.resolve(layoutResult(['start', 'done'], 30, 'TB')));

    await waitFor(() => expect((latestProps().edges as Array<{ data?: { routingKind?: string } }>).some(
      (edge) => edge.data?.routingKind === 'feedback-local',
    )).toBe(true));
    expect(testState.finalize).toHaveBeenCalledTimes(1);
    expect(testState.finalize.mock.calls[0]?.[0]).toMatchObject({
      nodes: expect.arrayContaining([
        expect.objectContaining({
          id: 'done',
          data: expect.objectContaining({
            onRework: expect.objectContaining({ transition: 'start' }),
          }),
        }),
      ]),
    });
  });

  it('uses top-bottom as the default workflow direction', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);

    render(<LiveGraph flowSnapshot={snapshot()} />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    expect(testState.layout.mock.calls[0]?.[1]).toBe('TB');
  });

  it('highlights only outgoing edges of the selected run node and clears with selection', async () => {
    const pending = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(pending.promise);
    const flowSnapshot = snapshot(['start', 'selected', 'done']);
    const { rerender } = render(
      <LiveGraph flowSnapshot={flowSnapshot} selectedNodeId="selected" initialDirection="TB" />,
    );

    await act(async () => pending.resolve(layoutResult(['start', 'selected', 'done'], 10)));
    await waitFor(() => expect((latestProps().edges as Array<{ id: string }>)).toHaveLength(2));

    const highlighted = (latestProps().edges as Array<{ id: string; className?: string }>)
      .filter((edge) => edge.className?.includes('is-existing-connection-highlighted'))
      .map((edge) => edge.id);
    expect(highlighted).toEqual([workflowEdgeId('selected', 'done', 'on_success')]);

    rerender(<LiveGraph flowSnapshot={flowSnapshot} selectedNodeId={null} initialDirection="TB" />);
    expect((latestProps().edges as Array<{ className?: string }>).every(
      (edge) => !edge.className?.includes('is-existing-connection-highlighted'),
    )).toBe(true);
  });

  it('ignores a stale layout completion after the snapshot structure changes', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['old-start', 'old-done'])} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot(['new-start', 'new-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));

    expect(testState.finalize).not.toHaveBeenCalled();
    await act(async () => stale.resolve(layoutResult(['old-start', 'old-done'], 900)));
    expect(testState.finalize).not.toHaveBeenCalled();
    expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]);
    await act(async () => current.resolve(layoutResult(['new-start', 'new-done'], 40)));
    await waitFor(() => expect(testState.finalize).toHaveBeenCalledTimes(1));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]));
  });

  it('ignores a stale layout rejection without logging or rendering its seed fallback', async () => {
    const stale = deferred<ReturnType<typeof layoutResult>>();
    const current = deferred<ReturnType<typeof layoutResult>>();
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockReturnValueOnce(stale.promise).mockReturnValueOnce(current.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['old-start', 'old-done'])} initialDirection="LR" />);

    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(1));
    rerender(<LiveGraph flowSnapshot={snapshot(['new-start', 'new-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => stale.reject(new Error('stale ELK failure')));

    expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]);
    expect(errorSpy).not.toHaveBeenCalled();
    await act(async () => current.resolve(layoutResult(['new-start', 'new-done'], 40)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'new-start', 'new-done',
    ]));
  });

  it('renders deterministic seed nodes after a first ELK failure without retrying another engine', async () => {
    const layoutFailure = new Error('ELK unavailable');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockRejectedValueOnce(layoutFailure);
    render(<LiveGraph flowSnapshot={snapshot()} initialDirection="LR" />);

    await waitFor(() => expect((latestProps().nodes as Array<{ id: string; position: unknown }>)).toEqual([
      expect.objectContaining({ id: 'start', position: { x: 0, y: 0 } }),
      expect.objectContaining({ id: 'done', position: { x: 360, y: 0 } }),
    ]));
    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', layoutFailure);
  });

  it('renders the seed fallback when an empty snapshot is followed by a rejected non-empty layout', async () => {
    const layoutFailure = new Error('ELK unavailable after empty snapshot');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockRejectedValueOnce(layoutFailure);
    const { rerender } = render(<LiveGraph flowSnapshot={undefined} initialDirection="LR" />);

    expect(testState.layout).not.toHaveBeenCalled();
    expect(latestProps().nodes).toEqual([]);

    rerender(<LiveGraph flowSnapshot={snapshot()} initialDirection="LR" />);
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string; position: unknown }>)).toEqual([
      expect.objectContaining({ id: 'start', position: { x: 0, y: 0 } }),
      expect.objectContaining({ id: 'done', position: { x: 360, y: 0 } }),
    ]));

    expect(testState.layout).toHaveBeenCalledTimes(1);
    expect((latestProps().edges as Array<{ id: string }>)).toEqual([
      expect.objectContaining({ id: workflowEdgeId('start', 'done', 'on_success') }),
    ]);
    expect(errorSpy).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', layoutFailure);
  });

  it('renders the current seed topology when a later structural request fails and logs once', async () => {
    const first = deferred<ReturnType<typeof layoutResult>>();
    const laterFailure = deferred<ReturnType<typeof layoutResult>>();
    const error = new Error('later ELK failure');
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    testState.layout.mockReturnValueOnce(first.promise).mockReturnValueOnce(laterFailure.promise);
    const { rerender } = render(<LiveGraph flowSnapshot={snapshot(['start', 'done'])} initialDirection="LR" />);

    await act(async () => first.resolve(layoutResult(['start', 'done'], 50)));
    await waitFor(() => expect((latestProps().nodes as Array<{ id: string }>).map((node) => node.id)).toEqual([
      'start', 'done',
    ]));
    rerender(<LiveGraph flowSnapshot={snapshot(['replacement-start', 'replacement-done'])} initialDirection="LR" />);
    await waitFor(() => expect(testState.layout).toHaveBeenCalledTimes(2));
    await act(async () => laterFailure.reject(error));

    expect((latestProps().nodes as Array<{ id: string; position: unknown }>).map((node) => ({
      id: node.id,
      position: node.position,
    }))).toEqual([
      { id: 'replacement-start', position: { x: 0, y: 0 } },
      { id: 'replacement-done', position: { x: 360, y: 0 } },
    ]);
    expect(errorSpy).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledWith('Failed to arrange flow nodes with ELK', error);
  });
});
});
