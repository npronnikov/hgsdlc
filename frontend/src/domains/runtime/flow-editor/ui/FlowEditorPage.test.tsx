import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';

import { FlowEditorPage } from './FlowEditorPage';
import type { EdgeDirection } from '../../lib';

const testState = vi.hoisted(() => ({
  editor: null as Record<string, unknown> | null,
  fitView: vi.fn(),
  messageInfo: vi.fn(),
  reactFlowProps: [] as Array<Record<string, unknown>>,
}));

vi.mock('@monaco-editor/react', () => ({
  default: () => <div>Yaml editor</div>,
}));

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    configureMonacoThemes: vi.fn(),
    message: { info: testState.messageInfo },
    useFullscreen: () => [false, vi.fn()],
  };
});

vi.mock('@domains/assistant', () => ({
  setFlowEditorLiveState: vi.fn(),
}));

vi.mock('../hooks/useFlowEditProposal', () => ({
  useFlowEditProposal: vi.fn(),
}));

vi.mock('../hooks/useFlowEditor', () => ({
  useFlowEditor: () => testState.editor,
}));

vi.mock('./FlowMetaPanel', () => ({
  FlowMetaPanel: () => <div>Flow meta panel</div>,
  FlowVersionPanel: () => <div>Flow version panel</div>,
}));

vi.mock('./FlowOutline', () => ({
  FlowOutline: () => <div>Flow outline</div>,
}));

vi.mock('./NodeEditPanel', () => ({
  NodeEditPanel: () => <div>Node edit panel</div>,
}));

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return {
    ...actual,
    useLocation: () => ({ pathname: '/flows/demo-flow' }),
    useNavigate: () => vi.fn(),
    useParams: () => ({ flowId: 'demo-flow' }),
  };
});

vi.mock('reactflow', async () => {
  const React = await vi.importActual<typeof import('react')>('react');
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  return {
    ...actual,
    ConnectionMode: { Loose: 'loose', Strict: 'strict' },
    Background: () => <div />,
    Controls: () => <div />,
    ReactFlow: (props: Record<string, unknown>) => {
      testState.reactFlowProps.push(props);
      React.useEffect(() => {
        const onInit = props.onInit as ((instance: unknown) => void) | undefined;
        onInit?.({ fitView: testState.fitView, project: (point: unknown) => point });
      }, [props.onInit]);
      return (
        <div
          data-testid="flow-canvas"
          data-connection-mode={String(props.connectionMode ?? '')}
          data-min-zoom={String(props.minZoom ?? '')}
        >
          {props.children as ReactNode}
        </div>
      );
    },
  };
});

function latestReactFlowProps(): Record<string, unknown> {
  return testState.reactFlowProps[testState.reactFlowProps.length - 1] ?? {};
}

type CanvasNodeProbe = {
  id: string;
  data: {
    connectionExistingRoutes?: string[];
    connectionTargetState?: 'available' | 'existing' | 'unavailable';
  };
};

function buildEditor(direction: EdgeDirection, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    flowMeta: {
      flowId: 'demo-flow',
      canonicalName: 'demo-flow@1.0',
      scope: 'organization',
    },
    nodes: [],
    edges: [],
    onNodesChange: vi.fn(),
    showYaml: false,
    setShowYaml: vi.fn(),
    rawFlowYaml: '',
    selectedNode: null,
    selectedNodeId: null,
    setSelectedNodeId: vi.fn(),
    isReadOnly: false,
    isEditing: true,
    setIsEditing: vi.fn(),
    flowWrapperRef: { current: null },
    flowInstance: { fitView: testState.fitView, project: (point: unknown) => point },
    setFlowInstance: vi.fn(),
    contextMenu: null,
    setContextMenu: vi.fn(),
    pendingConnection: null,
    setPendingConnection: vi.fn(),
    routeOptions: [],
    routeChoice: null,
    setRouteChoice: vi.fn(),
    publishDialogOpen: false,
    setPublishDialogOpen: vi.fn(),
    publishVariant: 'minor',
    setPublishVariant: vi.fn(),
    graphDirection: direction,
    setGraphDirection: vi.fn(),
    publishLabel: 'Publish',
    releaseLabel: 'Release',
    flowVersionLabel: '1.0',
    validationErrors: [],
    monacoTheme: 'vs',
    canEditCurrentDraft: true,
    canManageCatalog: false,
    nextDraftVersion: '1.1',
    currentStatus: 'draft',
    draftForMajor: null,
    getRouteOptions: vi.fn(() => []),
    applyConnection: vi.fn(),
    removeConnection: vi.fn(),
    addNode: vi.fn(),
    removeNodeById: vi.fn(),
    saveFlow: vi.fn(),
    openPublishDialog: vi.fn(),
    confirmPublish: vi.fn(),
    startDraftFromPublished: vi.fn(),
    beginEditDraft: vi.fn(),
    cancelEdit: vi.fn(),
    importFlowYaml: vi.fn(),
    buildFlowYaml: vi.fn(() => 'id: demo-flow\nnodes: []\n'),
    ...overrides,
  };
}

describe('FlowEditorPage graph canvas', () => {
  beforeEach(() => {
    testState.fitView.mockReset();
    testState.messageInfo.mockReset();
    testState.reactFlowProps = [];
    testState.editor = buildEditor('TB');
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('allows loose handle connections while editing the graph', async () => {
    render(<FlowEditorPage />);

    expect(await screen.findByTestId('flow-canvas')).toHaveAttribute('data-connection-mode', 'loose');
  });

  it('allows zooming out twice as far on the graph canvas', async () => {
    render(<FlowEditorPage />);

    expect(await screen.findByTestId('flow-canvas')).toHaveAttribute('data-min-zoom', '0.25');
  });

  it('fits the graph view after switching to left-right direction', async () => {
    const setGraphDirection = vi.fn();
    testState.editor = buildEditor('TB', { setGraphDirection });
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(await screen.findByRole('button', { name: 'LR' }));
    expect(setGraphDirection).toHaveBeenCalledWith('LR');

    testState.fitView.mockClear();
    testState.editor = buildEditor('LR', { setGraphDirection });
    rerender(<FlowEditorPage />);

    await waitFor(() => {
      expect(testState.fitView).toHaveBeenCalledWith({ duration: 400, padding: 0.15 });
    });
  });

  it('marks available target nodes while the user drags a connection', async () => {
    const nodes = [
      { id: 'source', type: 'flowNode', position: { x: 0, y: 0 }, data: { id: 'source', nodeKind: 'ai' } },
      { id: 'target-a', type: 'flowNode', position: { x: 0, y: 160 }, data: { id: 'target-a', nodeKind: 'ai' } },
      { id: 'target-b', type: 'flowNode', position: { x: 320, y: 160 }, data: { id: 'target-b', nodeKind: 'terminal' } },
    ];
    testState.editor = buildEditor('TB', {
      nodes,
      getRouteOptions: vi.fn(() => [{ value: 'on_success', label: 'on_success' }]),
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    act(() => {
      const onConnectStart = latestReactFlowProps().onConnectStart as (
        event: unknown,
        params: { nodeId?: string | null },
      ) => void;
      onConnectStart({}, { nodeId: 'source' });
    });

    await waitFor(() => {
      const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
      expect(renderedNodes.find((node) => node.id === 'source')?.data.connectionTargetState).toBe('unavailable');
      expect(renderedNodes.find((node) => node.id === 'target-a')?.data).toMatchObject({
        connectionTargetState: 'available',
      });
      expect(renderedNodes.find((node) => node.id === 'target-b')?.data).toMatchObject({
        connectionTargetState: 'available',
      });
    });

    act(() => {
      const onConnectEnd = latestReactFlowProps().onConnectEnd as () => void;
      onConnectEnd();
    });

    await waitFor(() => {
      const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
      expect(renderedNodes.some((node) => node.data.connectionTargetState)).toBe(false);
    });
  });

  it('highlights a target and edge when the selected route already connects them', async () => {
    const nodes = [
      {
        id: 'source',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'source', nodeKind: 'ai', onSuccess: 'existing-target' },
      },
      {
        id: 'existing-target',
        type: 'flowNode',
        position: { x: 0, y: 160 },
        data: { id: 'existing-target', nodeKind: 'ai' },
      },
      {
        id: 'available-target',
        type: 'flowNode',
        position: { x: 320, y: 160 },
        data: { id: 'available-target', nodeKind: 'terminal' },
      },
    ];
    const edges = [{
      id: 'source-existing-target-on_success',
      source: 'source',
      target: 'existing-target',
      label: 'on_success',
    }];
    testState.editor = buildEditor('TB', {
      nodes,
      edges,
      getRouteOptions: vi.fn(() => [{ value: 'on_success', label: 'on_success' }]),
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    act(() => {
      const onConnectStart = latestReactFlowProps().onConnectStart as (
        event: unknown,
        params: { nodeId?: string | null },
      ) => void;
      onConnectStart({}, { nodeId: 'source' });
    });

    await waitFor(() => {
      const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
      expect(renderedNodes.find((node) => node.id === 'existing-target')?.data).toMatchObject({
        connectionTargetState: 'existing',
        connectionExistingRoutes: ['on_success'],
      });
      expect(renderedNodes.find((node) => node.id === 'available-target')?.data.connectionTargetState).toBe('available');
      const renderedEdges = latestReactFlowProps().edges as Array<{ id: string; className?: string }>;
      expect(renderedEdges[0]).toMatchObject({
        id: 'source-existing-target-on_success',
        className: 'is-existing-connection-highlighted',
      });
    });
  });

  it('keeps an existing connection unchanged and explains the no-op', async () => {
    const applyConnection = vi.fn();
    const nodes = [
      {
        id: 'ai-describe-feature',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'ai-describe-feature', nodeKind: 'ai', onSuccess: 'human-clarify-feature' },
      },
      {
        id: 'human-clarify-feature',
        type: 'flowNode',
        position: { x: 0, y: 160 },
        data: { id: 'human-clarify-feature', nodeKind: 'human_input' },
      },
    ];
    testState.editor = buildEditor('TB', {
      nodes,
      applyConnection,
      getRouteOptions: vi.fn(() => [{ value: 'on_success', label: 'on_success' }]),
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    act(() => {
      const onConnectStart = latestReactFlowProps().onConnectStart as (
        event: unknown,
        params: { nodeId?: string | null },
      ) => void;
      onConnectStart({}, { nodeId: 'ai-describe-feature' });
    });
    act(() => {
      const onConnect = latestReactFlowProps().onConnect as (connection: {
        source: string;
        target: string;
      }) => void;
      onConnect({ source: 'ai-describe-feature', target: 'human-clarify-feature' });
    });

    expect(applyConnection).not.toHaveBeenCalled();
    expect(testState.messageInfo).toHaveBeenCalledWith(
      'Connection on_success to human-clarify-feature already exists',
    );
  });

  it('rejects self-links before they can replace an existing route', async () => {
    const applyConnection = vi.fn();
    const setPendingConnection = vi.fn();
    const nodes = [
      {
        id: 'source',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'source', nodeKind: 'ai', onSuccess: 'target' },
      },
      {
        id: 'target',
        type: 'flowNode',
        position: { x: 0, y: 160 },
        data: { id: 'target', nodeKind: 'terminal' },
      },
    ];
    testState.editor = buildEditor('TB', {
      nodes,
      applyConnection,
      setPendingConnection,
      getRouteOptions: vi.fn(() => [{ value: 'on_success', label: 'on_success' }]),
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    const isValidConnection = latestReactFlowProps().isValidConnection as (connection: {
      source: string;
      target: string;
    }) => boolean;
    expect(isValidConnection({ source: 'source', target: 'source' })).toBe(false);
    expect(isValidConnection({ source: 'source', target: 'target' })).toBe(true);

    act(() => {
      const onConnectStart = latestReactFlowProps().onConnectStart as (
        event: unknown,
        params: { nodeId?: string | null },
      ) => void;
      onConnectStart({}, { nodeId: 'source' });
    });
    act(() => {
      const onConnect = latestReactFlowProps().onConnect as (connection: {
        source: string;
        target: string;
      }) => void;
      onConnect({ source: 'source', target: 'source' });
    });

    expect(applyConnection).not.toHaveBeenCalled();
    expect(setPendingConnection).not.toHaveBeenCalled();
  });

  it('keeps the drag origin as source when React Flow reverses a target-handle connection', async () => {
    const sourceRouteOptions = [
      { value: 'on_submit', label: 'on_submit' },
      { value: 'on_rework', label: 'on_rework' },
    ];
    const setPendingConnection = vi.fn();
    const setRouteOptions = vi.fn();
    const nodes = [
      {
        id: 'human-approve-analysis-impact',
        type: 'flowNode',
        position: { x: 0, y: 160 },
        data: { id: 'human-approve-analysis-impact', nodeKind: 'human_input' },
      },
      {
        id: 'ai-analyze-impact',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'ai-analyze-impact', nodeKind: 'ai' },
      },
    ];
    testState.editor = buildEditor('TB', {
      nodes,
      setPendingConnection,
      setRouteOptions,
      getRouteOptions: vi.fn((node: { id?: string } | null | undefined) => (
        node?.id === 'human-approve-analysis-impact'
          ? sourceRouteOptions
          : [{ value: 'on_success', label: 'on_success' }]
      )),
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    act(() => {
      const onConnectStart = latestReactFlowProps().onConnectStart as (
        event: unknown,
        params: { nodeId?: string | null; handleType?: 'source' | 'target' },
      ) => void;
      onConnectStart({}, { nodeId: 'human-approve-analysis-impact', handleType: 'target' });
    });
    act(() => {
      const onConnect = latestReactFlowProps().onConnect as (connection: {
        source: string;
        target: string;
        sourceHandle: string;
        targetHandle: string;
      }) => void;
      onConnect({
        source: 'ai-analyze-impact',
        target: 'human-approve-analysis-impact',
        sourceHandle: 'loop-target',
        targetHandle: 'loop-target',
      });
    });

    expect(setPendingConnection).toHaveBeenCalledWith({
      source: 'human-approve-analysis-impact',
      target: 'ai-analyze-impact',
    });
    expect(setRouteOptions).toHaveBeenCalledWith(sourceRouteOptions);
  });
});
