import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState, type ReactNode } from 'react';
import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { Modal } from 'antd';

import { FlowEditorPage } from './FlowEditorPage';
import type { EdgeDirection } from '../../lib';

const testState = vi.hoisted(() => ({
  editor: null as Record<string, unknown> | null,
  editorHook: null as (() => Record<string, unknown>) | null,
  fitView: vi.fn(),
  flowId: 'demo-flow',
  messageInfo: vi.fn(),
  monacoProps: [] as Array<Record<string, unknown>>,
  reactFlowProps: [] as Array<Record<string, unknown>>,
}));

vi.mock('@monaco-editor/react', () => ({
  default: (props: Record<string, unknown>) => {
    testState.monacoProps.push(props);
    return <div>Yaml editor</div>;
  },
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
  useFlowEditor: () => testState.editorHook?.() ?? testState.editor,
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
    useLocation: () => ({ pathname: `/flows/${testState.flowId}` }),
    useNavigate: () => vi.fn(),
    useParams: () => ({ flowId: testState.flowId }),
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
  dragHandle?: string;
  id: string;
  data: {
    connectionInProgress?: boolean;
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
    onNodeDragStop: vi.fn(),
    layoutPending: false,
    layoutRevision: 0,
    hasLayoutForCurrentNodes: true,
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

type TestMonacoEditor = {
  getModel: () => null;
  getValue: () => string;
  onDidChangeCursorPosition: ReturnType<typeof vi.fn>;
  addCommand: ReturnType<typeof vi.fn>;
};

function mountYamlEditor(getValue: () => string): {
  editor: TestMonacoEditor;
  runSaveCommand: () => void | Promise<void>;
} {
  let saveCommand: (() => void | Promise<void>) | undefined;
  const editor = {
    getModel: () => null,
    getValue,
    onDidChangeCursorPosition: vi.fn(),
    addCommand: vi.fn((_keybinding: number, handler: () => void | Promise<void>) => {
      saveCommand = handler;
    }),
  };
  const onMount = testState.monacoProps.at(-1)?.onMount as (
    editor: TestMonacoEditor,
    monaco: { KeyMod: { CtrlCmd: number }; KeyCode: { KeyS: number } },
  ) => void;
  act(() => onMount(editor, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));
  return {
    editor,
    runSaveCommand: () => saveCommand?.(),
  };
}

describe('FlowEditorPage graph canvas', () => {
  beforeEach(() => {
    testState.fitView.mockReset();
    testState.editorHook = null;
    testState.flowId = 'demo-flow';
    testState.messageInfo.mockReset();
    testState.monacoProps = [];
    testState.reactFlowProps = [];
    testState.editor = buildEditor('TB');
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('allows loose handle connections while editing the graph', async () => {
    render(<FlowEditorPage />);

    expect(await screen.findByTestId('flow-canvas')).toHaveAttribute('data-connection-mode', 'loose');
  });

  it('applies the current YAML and leaves edit mode after a successful Ctrl/Cmd+S save', async () => {
    const importFlowYaml = vi.fn().mockReturnValue(true);
    const saveFlow = vi.fn().mockResolvedValue(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);

    const yaml = 'id: demo-flow\nnodes: []\n';
    let saveCommand: (() => void | Promise<void>) | undefined;
    const monacoEditor = {
      getModel: () => null,
      getValue: () => yaml,
      onDidChangeCursorPosition: vi.fn(),
      addCommand: vi.fn((_keybinding: number, handler: () => void | Promise<void>) => {
        saveCommand = handler;
      }),
    };
    const onMount = testState.monacoProps.at(-1)?.onMount as (
      editor: typeof monacoEditor,
      monaco: { KeyMod: { CtrlCmd: number }; KeyCode: { KeyS: number } },
    ) => void;
    act(() => onMount(monacoEditor, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));
    await act(async () => saveCommand?.());

    expect(importFlowYaml).toHaveBeenCalledWith(yaml, {
      silent: false,
      preserveSelectedNodeId: true,
      preservePositionsIfStructureUnchanged: false,
    });
    expect(saveFlow).toHaveBeenCalledWith(expect.objectContaining({ publish: false, flowYamlOverride: yaml }));
    expect(setIsEditing).toHaveBeenCalledTimes(1);
    expect(setIsEditing).toHaveBeenCalledWith(false);
  });

  it('stays in edit mode when Ctrl/Cmd+S save is rejected by validation', async () => {
    const saveFlow = vi.fn().mockResolvedValue(false);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml: vi.fn().mockReturnValue(true),
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);

    let saveCommand: (() => void | Promise<void>) | undefined;
    const monacoEditor = {
      getModel: () => null,
      getValue: () => 'id: invalid\n',
      onDidChangeCursorPosition: vi.fn(),
      addCommand: vi.fn((_keybinding: number, handler: () => void | Promise<void>) => {
        saveCommand = handler;
      }),
    };
    const onMount = testState.monacoProps.at(-1)?.onMount as (
      editor: typeof monacoEditor,
      monaco: { KeyMod: { CtrlCmd: number }; KeyCode: { KeyS: number } },
    ) => void;
    act(() => onMount(monacoEditor, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));
    await act(async () => saveCommand?.());

    expect(saveFlow).toHaveBeenCalledOnce();
    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('coalesces repeated Ctrl/Cmd+S commands while a save is in flight', async () => {
    let resolveSave!: (value: boolean) => void;
    const pendingSave = new Promise<boolean>((resolve) => {
      resolveSave = resolve;
    });
    const saveFlow = vi.fn().mockReturnValue(pendingSave);
    const setIsEditing = vi.fn();
    const importFlowYaml = vi.fn().mockReturnValue(true);
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);

    let saveCommand: (() => void | Promise<void>) | undefined;
    const monacoEditor = {
      getModel: () => null,
      getValue: () => 'id: demo-flow\n',
      onDidChangeCursorPosition: vi.fn(),
      addCommand: vi.fn((_keybinding: number, handler: () => void | Promise<void>) => {
        saveCommand = handler;
      }),
    };
    const onMount = testState.monacoProps.at(-1)?.onMount as (
      editor: typeof monacoEditor,
      monaco: { KeyMod: { CtrlCmd: number }; KeyCode: { KeyS: number } },
    ) => void;
    act(() => onMount(monacoEditor, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));

    let firstSave!: void | Promise<void>;
    let secondSave!: void | Promise<void>;
    act(() => {
      firstSave = saveCommand?.();
      secondSave = saveCommand?.();
    });
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));
    expect(importFlowYaml).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveSave(true);
      await Promise.all([firstSave, secondSave]);
    });
    expect(setIsEditing).toHaveBeenCalledTimes(1);
  });

  it('queues changed create-mode YAML and finalizes only the latest saved snapshot', async () => {
    testState.flowId = 'create';
    let resolveFirst!: (value: boolean) => void;
    let resolveSecond!: (value: boolean) => void;
    const firstSave = new Promise<boolean>((resolve) => { resolveFirst = resolve; });
    const secondSave = new Promise<boolean>((resolve) => { resolveSecond = resolve; });
    const saveFlowFirst = vi.fn().mockReturnValue(firstSave);
    const saveFlowLatest = vi.fn().mockReturnValue(secondSave);
    const importFlowYaml = vi.fn().mockReturnValue(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow: saveFlowFirst,
      setIsEditing,
    });
    const { rerender } = render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);

    let firstCompletion!: void | Promise<void>;
    let secondCompletion!: void | Promise<void>;
    act(() => {
      firstCompletion = runSaveCommand();
      yaml = 'id: demo-flow\ntitle: v2\n';
      secondCompletion = runSaveCommand();
    });

    expect(importFlowYaml).toHaveBeenCalledTimes(2);
    await waitFor(() => expect(saveFlowFirst).toHaveBeenCalledTimes(1));
    expect(saveFlowFirst).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: 'id: demo-flow\ntitle: v1\n',
    }));
    const firstOptions = saveFlowFirst.mock.calls[0]?.[0] as {
      shouldFinalizeResult?: () => boolean;
    };
    expect(firstOptions.shouldFinalizeResult?.()).toBe(false);

    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow: saveFlowLatest,
      setIsEditing,
    });
    rerender(<FlowEditorPage />);

    await act(async () => {
      resolveFirst(true);
      await waitFor(() => expect(saveFlowLatest).toHaveBeenCalledTimes(1));
    });
    expect(saveFlowLatest).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: 'id: demo-flow\ntitle: v2\n',
    }));
    const latestOptions = saveFlowLatest.mock.calls[0]?.[0] as {
      shouldFinalizeResult?: () => boolean;
    };
    expect(latestOptions.shouldFinalizeResult?.()).toBe(true);
    expect(setIsEditing).not.toHaveBeenCalled();

    await act(async () => {
      resolveSecond(true);
      await Promise.all([firstCompletion, secondCompletion]);
    });
    expect(setIsEditing).toHaveBeenCalledTimes(1);
    expect(setIsEditing).toHaveBeenCalledWith(false);
  });

  it('waits for React commits before the first and queued save callbacks', async () => {
    let resolveFirst!: (value: boolean) => void;
    const firstSave = new Promise<boolean>((resolve) => { resolveFirst = resolve; });
    let setResourceRevision!: (value: number) => void;
    const saveAtRevision0 = vi.fn().mockResolvedValue(true);
    const saveAtRevision1 = vi.fn(async (options: { applyResultState?: (apply: () => void) => void }) => {
      const ok = await firstSave;
      options.applyResultState?.(() => setResourceRevision(2));
      return ok;
    });
    const saveAtRevision2 = vi.fn().mockResolvedValue(true);
    const importFlowYaml = vi.fn(() => {
      setResourceRevision(1);
      return true;
    });
    const setIsEditing = vi.fn();
    function useCommitAwareEditor() {
      const [resourceRevision, setRevision] = useState(0);
      setResourceRevision = setRevision;
      return buildEditor('TB', {
        showYaml: true,
        importFlowYaml,
        saveFlow: resourceRevision === 0
          ? saveAtRevision0
          : resourceRevision === 1 ? saveAtRevision1 : saveAtRevision2,
        setIsEditing,
      });
    }
    testState.editorHook = useCommitAwareEditor;
    render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);

    const firstCompletion = runSaveCommand();
    await waitFor(() => expect(saveAtRevision1).toHaveBeenCalledTimes(1));
    expect(saveAtRevision0).not.toHaveBeenCalled();
    yaml = 'id: demo-flow\ntitle: v2\n';
    const latestCompletion = runSaveCommand();

    act(() => resolveFirst(true));
    await waitFor(() => expect(saveAtRevision2).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(setIsEditing).toHaveBeenCalledTimes(1));
    await Promise.all([firstCompletion, latestCompletion]);
  });

  it('does not close after a pending YAML save when the editor has newer unsaved text', async () => {
    let resolveSave!: (value: boolean) => void;
    const saveFlow = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveSave = resolve; }),
    );
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml: vi.fn().mockReturnValue(true),
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: saved v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);
    const completion = runSaveCommand();
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));

    yaml = 'id: demo-flow\ntitle: unsaved v2\n';
    const onChange = testState.monacoProps.at(-1)?.onChange as (value: string) => void;
    act(() => onChange(yaml));
    await act(async () => {
      resolveSave(true);
      await completion;
    });

    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('preserves a newer graph draft when the older save response arrives', async () => {
    let resolveSave!: (value: boolean) => void;
    let graphYaml = 'id: demo-flow\ntitle: saved v1\n';
    const pendingSave = new Promise<boolean>((resolve) => { resolveSave = resolve; });
    const saveFlow = vi.fn(async (options: {
      shouldFinalizeResult?: () => boolean;
      applyResultState?: (apply: () => void) => void;
    }) => {
      const ok = await pendingSave;
      const shouldFinalize = options.shouldFinalizeResult?.() ?? true;
      options.applyResultState?.(() => {
        if (shouldFinalize) {
          graphYaml = 'id: demo-flow\ntitle: server v1\n';
        }
      });
      return ok;
    });
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => graphYaml),
      saveFlow,
      setIsEditing,
    });
    const { rerender } = render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));

    graphYaml = 'id: demo-flow\ntitle: unsaved v2\n';
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => graphYaml),
      saveFlow,
      setIsEditing,
    });
    rerender(<FlowEditorPage />);
    await act(async () => resolveSave(true));

    expect(graphYaml).toBe('id: demo-flow\ntitle: unsaved v2\n');
    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('keeps editing when newer YAML fails import while an older save succeeds', async () => {
    let resolveFirst!: (value: boolean) => void;
    const saveFlow = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveFirst = resolve; }),
    );
    const importFlowYaml = vi.fn()
      .mockReturnValueOnce(true)
      .mockReturnValueOnce(false);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: valid v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);
    const firstCompletion = runSaveCommand();
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));

    yaml = 'not: valid v2';
    await act(async () => runSaveCommand());
    expect(importFlowYaml).toHaveBeenCalledTimes(2);

    await act(async () => {
      resolveFirst(true);
      await firstCompletion;
    });
    expect(saveFlow).toHaveBeenCalledTimes(1);
    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('keeps editing when the latest queued save rejects unexpectedly', async () => {
    let resolveFirst!: (value: boolean) => void;
    let rejectLatest!: (reason: unknown) => void;
    const firstSave = new Promise<boolean>((resolve) => { resolveFirst = resolve; });
    const latestSave = new Promise<boolean>((_resolve, reject) => { rejectLatest = reject; });
    const saveFlow = vi.fn().mockReturnValueOnce(firstSave).mockReturnValueOnce(latestSave);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml: vi.fn().mockReturnValue(true),
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);
    const firstCompletion = runSaveCommand();
    yaml = 'id: demo-flow\ntitle: v2\n';
    const latestCompletion = runSaveCommand();
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));

    await act(async () => {
      resolveFirst(true);
      await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(2));
    });
    const failure = new Error('unexpected save failure');
    await act(async () => {
      rejectLatest(failure);
      await expect(Promise.all([firstCompletion, latestCompletion])).rejects.toBe(failure);
    });
    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('saves the exact dirty Monaco value from the toolbar before YAML auto-apply runs', async () => {
    const yaml = 'id: demo-flow\ntitle: unsaved toolbar value\n';
    const importFlowYaml = vi.fn().mockReturnValue(true);
    const saveFlow = vi.fn().mockResolvedValue(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      showYaml: true,
      importFlowYaml,
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);
    mountYamlEditor(() => yaml);
    const onChange = testState.monacoProps.at(-1)?.onChange as (value: string) => void;
    act(() => onChange(yaml));

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(saveFlow).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: yaml,
    })));
    expect(importFlowYaml).toHaveBeenCalledWith(yaml, {
      silent: false,
      preserveSelectedNodeId: true,
      preservePositionsIfStructureUnchanged: false,
    });
    expect(setIsEditing).toHaveBeenCalledWith(false);
  });

  it('finishes editing after a successful create-mode draft save', async () => {
    testState.flowId = 'create';
    const saveFlow = vi.fn().mockResolvedValue(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => 'id: created-flow\n'),
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(setIsEditing).toHaveBeenCalledWith(false));
    expect(saveFlow).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: 'id: created-flow\n',
    }));
  });

  it('keeps a same-flow versions refresh owned after save exits the edit session', async () => {
    const saveFlow = vi.fn().mockResolvedValue(true);
    function useStatefulEditingEditor() {
      const [editing, setEditing] = useState(true);
      return buildEditor('TB', {
        canManageCatalog: true,
        isEditing: editing,
        isReadOnly: !editing,
        buildFlowYaml: vi.fn(() => 'id: demo-flow\n'),
        saveFlow,
        setIsEditing: setEditing,
      });
    }
    testState.editorHook = useStatefulEditingEditor;
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Edit' })).toBeInTheDocument());
    const options = saveFlow.mock.calls[0]?.[0] as {
      shouldApplyResult?: () => boolean;
      shouldApplyVersionsResult?: () => boolean;
    };

    expect(options.shouldApplyResult?.()).toBe(false);
    expect(options.shouldApplyVersionsResult?.()).toBe(true);
  });

  it('allows the same YAML to be retried after a failed save', async () => {
    const yaml = 'id: demo-flow\ntitle: retry\n';
    const importFlowYaml = vi.fn().mockReturnValue(true);
    const saveFlow = vi.fn().mockResolvedValueOnce(false).mockResolvedValueOnce(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml,
      saveFlow,
      setIsEditing,
    });
    render(<FlowEditorPage />);
    const { runSaveCommand } = mountYamlEditor(() => yaml);

    await act(async () => runSaveCommand());
    expect(setIsEditing).not.toHaveBeenCalled();
    await act(async () => runSaveCommand());

    expect(importFlowYaml).toHaveBeenCalledTimes(2);
    expect(saveFlow).toHaveBeenCalledTimes(2);
    expect(setIsEditing).toHaveBeenCalledTimes(1);
  });

  it('does not coalesce saves or close editing across a flow route change', async () => {
    let resolveFlowA!: (value: boolean) => void;
    let resolveFlowB!: (value: boolean) => void;
    const saveFlowA = vi.fn().mockReturnValue(new Promise<boolean>((resolve) => { resolveFlowA = resolve; }));
    const saveFlowB = vi.fn().mockReturnValue(new Promise<boolean>((resolve) => { resolveFlowB = resolve; }));
    const setIsEditingA = vi.fn();
    const setIsEditingB = vi.fn();
    testState.flowId = 'flow-a';
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => 'id: flow-a\n'),
      saveFlow: saveFlowA,
      setIsEditing: setIsEditingA,
    });
    const { rerender } = render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveFlowA).toHaveBeenCalledTimes(1));
    const flowAGuard = (saveFlowA.mock.calls[0]?.[0] as {
      shouldApplyResult?: () => boolean;
    }).shouldApplyResult;
    const flowAVersionsGuard = (saveFlowA.mock.calls[0]?.[0] as {
      shouldApplyVersionsResult?: () => boolean;
    }).shouldApplyVersionsResult;
    expect(flowAGuard?.()).toBe(true);
    expect(flowAVersionsGuard?.()).toBe(true);

    testState.flowId = 'flow-b';
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      flowMeta: { flowId: 'flow-b', canonicalName: 'flow-b@1.0', scope: 'organization' },
      buildFlowYaml: vi.fn(() => 'id: flow-b\n'),
      saveFlow: saveFlowB,
      setIsEditing: setIsEditingB,
    });
    rerender(<FlowEditorPage />);
    expect(flowAGuard?.()).toBe(false);
    expect(flowAVersionsGuard?.()).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveFlowB).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: 'id: flow-b\n',
    })));

    await act(async () => resolveFlowA(true));
    expect(setIsEditingA).not.toHaveBeenCalled();
    expect(setIsEditingB).not.toHaveBeenCalled();

    await act(async () => resolveFlowB(true));
    expect(setIsEditingB).toHaveBeenCalledTimes(1);
  });

  it('does not let a save from a cancelled edit session close a re-entered session', async () => {
    let resolveOldSession!: (value: boolean) => void;
    let resolveNewSession!: (value: boolean) => void;
    const saveOldSession = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveOldSession = resolve; }),
    );
    const saveNewSession = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveNewSession = resolve; }),
    );
    const setOldSessionEditing = vi.fn();
    const setNewSessionEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => 'id: demo-flow\ntitle: old session\n'),
      saveFlow: saveOldSession,
      setIsEditing: setOldSessionEditing,
    });
    const { rerender } = render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveOldSession).toHaveBeenCalledTimes(1));

    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      isEditing: false,
      isReadOnly: true,
      saveFlow: saveOldSession,
      setIsEditing: setOldSessionEditing,
    });
    rerender(<FlowEditorPage />);
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      buildFlowYaml: vi.fn(() => 'id: demo-flow\ntitle: new session\n'),
      saveFlow: saveNewSession,
      setIsEditing: setNewSessionEditing,
    });
    rerender(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveNewSession).toHaveBeenCalledWith(expect.objectContaining({
      publish: false,
      flowYamlOverride: 'id: demo-flow\ntitle: new session\n',
    })));

    await act(async () => resolveOldSession(true));
    expect(setOldSessionEditing).not.toHaveBeenCalled();
    expect(setNewSessionEditing).not.toHaveBeenCalled();

    await act(async () => resolveNewSession(true));
    expect(setNewSessionEditing).toHaveBeenCalledTimes(1);
  });

  it('invalidates an active save and abandons queued content on unmount', async () => {
    let resolveFirst!: (value: boolean) => void;
    const firstSave = new Promise<boolean>((resolve) => { resolveFirst = resolve; });
    const saveFlow = vi.fn().mockReturnValueOnce(firstSave).mockResolvedValueOnce(true);
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      showYaml: true,
      importFlowYaml: vi.fn().mockReturnValue(true),
      saveFlow,
      setIsEditing,
    });
    const { unmount } = render(<FlowEditorPage />);
    let yaml = 'id: demo-flow\ntitle: v1\n';
    const { runSaveCommand } = mountYamlEditor(() => yaml);
    const firstCompletion = runSaveCommand();
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));
    const versionsGuard = (saveFlow.mock.calls[0]?.[0] as {
      shouldApplyVersionsResult?: () => boolean;
    }).shouldApplyVersionsResult;
    expect(versionsGuard?.()).toBe(true);
    yaml = 'id: demo-flow\ntitle: queued v2\n';
    const queuedCompletion = runSaveCommand();

    unmount();
    expect(versionsGuard?.()).toBe(false);
    await act(async () => {
      resolveFirst(true);
      await Promise.all([firstCompletion, queuedCompletion]);
    });

    expect(saveFlow).toHaveBeenCalledTimes(1);
    expect(setIsEditing).not.toHaveBeenCalled();
  });

  it('invalidates an active save synchronously before awaiting discard rollback', async () => {
    let resolveSave!: (value: boolean) => void;
    let resolveRollback!: (value: boolean) => void;
    const saveFlow = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveSave = resolve; }),
    );
    const cancelEdit = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolveRollback = resolve; }),
    );
    const setIsEditing = vi.fn();
    let confirmOptions: { onOk?: () => Promise<boolean> } | undefined;
    const confirmSpy = vi.spyOn(Modal, 'confirm').mockImplementation((options) => {
      confirmOptions = options as { onOk?: () => Promise<boolean> };
      return { destroy: vi.fn(), update: vi.fn() } as never;
    });
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      saveFlow,
      cancelEdit,
      setIsEditing,
    });
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));
    const saveGuard = (saveFlow.mock.calls[0]?.[0] as {
      shouldApplyResult?: () => boolean;
    }).shouldApplyResult;
    expect(saveGuard?.()).toBe(true);

    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(confirmOptions).toBeDefined();
    let rollbackCompletion!: Promise<boolean>;
    act(() => {
      rollbackCompletion = confirmOptions?.onOk?.() ?? Promise.resolve(false);
    });

    expect(cancelEdit).toHaveBeenCalledTimes(1);
    expect(saveGuard?.()).toBe(false);
    await act(async () => {
      resolveSave(true);
    });
    expect(setIsEditing).not.toHaveBeenCalled();
    await act(async () => {
      resolveRollback(true);
      await rollbackCompletion;
    });
    confirmSpy.mockRestore();
  });

  it('destroys a route-owned discard dialog and makes its stale callback inert', async () => {
    const cancelFlowA = vi.fn().mockResolvedValue(true);
    const cancelFlowB = vi.fn().mockResolvedValue(true);
    const destroy = vi.fn();
    let confirmOptions: { onOk?: () => Promise<boolean> } | undefined;
    const confirmSpy = vi.spyOn(Modal, 'confirm').mockImplementation((options) => {
      confirmOptions = options as { onOk?: () => Promise<boolean> };
      return { destroy, update: vi.fn() } as never;
    });
    testState.flowId = 'flow-a';
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      cancelEdit: cancelFlowA,
    });
    const { rerender } = render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(confirmOptions).toBeDefined();

    testState.flowId = 'flow-b';
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      flowMeta: { flowId: 'flow-b', canonicalName: 'flow-b@1.0', scope: 'organization' },
      cancelEdit: cancelFlowB,
    });
    rerender(<FlowEditorPage />);
    expect(destroy).toHaveBeenCalledTimes(1);
    await act(async () => {
      await confirmOptions?.onOk?.();
    });

    expect(cancelFlowA).not.toHaveBeenCalled();
    expect(cancelFlowB).not.toHaveBeenCalled();
    confirmSpy.mockRestore();
  });

  it('does not let an older team publish completion close a newly entered edit session', async () => {
    let resolvePublish!: (value: boolean) => void;
    const saveFlow = vi.fn().mockReturnValue(
      new Promise<boolean>((resolve) => { resolvePublish = resolve; }),
    );
    const setIsEditing = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      isEditing: false,
      isReadOnly: true,
      flowMeta: { flowId: 'demo-flow', canonicalName: 'demo-flow@1.0', scope: 'team' },
      saveFlow,
      setIsEditing,
    });
    const { rerender } = render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Publish' }));
    await waitFor(() => expect(saveFlow).toHaveBeenCalledTimes(1));

    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      isEditing: true,
      isReadOnly: false,
      flowMeta: { flowId: 'demo-flow', canonicalName: 'demo-flow@1.0', scope: 'team' },
      saveFlow,
      setIsEditing,
    });
    rerender(<FlowEditorPage />);
    await act(async () => {
      resolvePublish(true);
    });

    expect(setIsEditing).not.toHaveBeenCalledWith(false);
  });

  it('allows zooming out twice as far on the graph canvas', async () => {
    render(<FlowEditorPage />);

    expect(await screen.findByTestId('flow-canvas')).toHaveAttribute('data-min-zoom', '0.25');
  });

  it('moves editor nodes only from their dedicated header drag area', async () => {
    testState.editor = buildEditor('TB', {
      nodes: [{
        id: 'node',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'node', nodeKind: 'ai' },
      }],
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
    expect(renderedNodes[0]?.dragHandle).toBe('.flow-node-drag-handle');
  });

  it('resolves node collisions when dragging stops', async () => {
    const onNodeDragStop = vi.fn();
    testState.editor = buildEditor('TB', { onNodeDragStop });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    expect(latestReactFlowProps().onNodeDragStop).toBe(onNodeDragStop);
  });

  it('hides first-load seed nodes while ELK is pending but keeps a completed node set visible', async () => {
    const nodes = [{
      id: 'node', type: 'flowNode', position: { x: 0, y: 0 }, data: { id: 'node', nodeKind: 'ai' },
    }];
    testState.editor = buildEditor('TB', {
      nodes,
      layoutPending: true,
      hasLayoutForCurrentNodes: false,
    });
    const { rerender } = render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    expect(latestReactFlowProps().nodes).toEqual([]);

    testState.editor = buildEditor('TB', {
      nodes,
      layoutPending: true,
      hasLayoutForCurrentNodes: true,
    });
    rerender(<FlowEditorPage />);
    expect(latestReactFlowProps().nodes).toHaveLength(1);
  });

  it('highlights only outgoing edges of the selected node in read-only view', async () => {
    const nodes = [
      { id: 'selected', type: 'flowNode', position: { x: 0, y: 0 }, data: { id: 'selected', nodeKind: 'ai' } },
      { id: 'outgoing-a', type: 'flowNode', position: { x: 0, y: 160 }, data: { id: 'outgoing-a', nodeKind: 'ai' } },
      { id: 'outgoing-b', type: 'flowNode', position: { x: 320, y: 160 }, data: { id: 'outgoing-b', nodeKind: 'terminal' } },
      { id: 'incoming', type: 'flowNode', position: { x: -320, y: 0 }, data: { id: 'incoming', nodeKind: 'ai' } },
    ];
    const edges = [
      { id: 'selected-outgoing-a', source: 'selected', target: 'outgoing-a', label: 'on_success' },
      { id: 'selected-outgoing-b', source: 'selected', target: 'outgoing-b', label: 'on_failure' },
      { id: 'incoming-selected', source: 'incoming', target: 'selected', label: 'on_success' },
    ];
    const setSelectedNodeId = vi.fn();
    testState.editor = buildEditor('TB', {
      nodes,
      edges,
      isReadOnly: true,
      isEditing: false,
      setSelectedNodeId,
    });
    const { rerender } = render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    act(() => {
      const onNodeClick = latestReactFlowProps().onNodeClick as (
        event: unknown,
        node: { id: string },
      ) => void;
      onNodeClick({}, { id: 'selected' });
    });
    expect(setSelectedNodeId).toHaveBeenCalledWith('selected');

    testState.editor = buildEditor('TB', {
      nodes,
      edges,
      isReadOnly: true,
      isEditing: false,
      selectedNodeId: 'selected',
      selectedNode: nodes[0],
      setSelectedNodeId,
    });
    rerender(<FlowEditorPage />);

    const selectedEdges = latestReactFlowProps().edges as Array<{ id: string; className?: string }>;
    expect(selectedEdges
      .filter((edge) => edge.className?.includes('is-existing-connection-highlighted'))
      .map((edge) => edge.id)).toEqual(['selected-outgoing-a', 'selected-outgoing-b']);

    act(() => {
      const onPaneClick = latestReactFlowProps().onPaneClick as () => void;
      onPaneClick();
    });
    expect(setSelectedNodeId).toHaveBeenCalledWith(null);

    testState.editor = buildEditor('TB', {
      nodes,
      edges,
      isReadOnly: true,
      isEditing: false,
      setSelectedNodeId,
    });
    rerender(<FlowEditorPage />);

    const clearedEdges = latestReactFlowProps().edges as Array<{ className?: string }>;
    expect(clearedEdges.every((edge) => edge.className === undefined)).toBe(true);
  });

  it('fits once per completed ELK revision and cancels superseded or unmounted timers', () => {
    vi.useFakeTimers();
    const setGraphDirection = vi.fn();
    testState.editor = buildEditor('TB', { setGraphDirection });
    const { rerender, unmount } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'LR' }));
    expect(setGraphDirection).toHaveBeenCalledWith('LR');

    testState.fitView.mockClear();
    testState.editor = buildEditor('LR', { setGraphDirection, layoutRevision: 1 });
    rerender(<FlowEditorPage />);
    act(() => vi.advanceTimersByTime(99));
    expect(testState.fitView).not.toHaveBeenCalled();

    testState.editor = buildEditor('LR', { setGraphDirection, layoutRevision: 2 });
    rerender(<FlowEditorPage />);
    act(() => vi.advanceTimersByTime(100));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.fitView).toHaveBeenLastCalledWith({ duration: 400, padding: 0.15 });

    testState.editor = buildEditor('LR', { setGraphDirection, layoutRevision: 3 });
    rerender(<FlowEditorPage />);
    unmount();
    act(() => vi.advanceTimersByTime(100));
    expect(testState.fitView).toHaveBeenCalledTimes(1);
  });

  it('reinitializes the canvas only after relayout matches the selected direction', async () => {
    const setFlowInstance = vi.fn();
    const topBottomNodes = [
      {
        id: 'node',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'node', nodeKind: 'ai', edgeDirection: 'TB' },
      },
    ];
    testState.editor = buildEditor('TB', { nodes: topBottomNodes, setFlowInstance });
    const { rerender } = render(<FlowEditorPage />);

    await waitFor(() => expect(setFlowInstance).toHaveBeenCalledTimes(1));

    testState.editor = buildEditor('LR', { nodes: topBottomNodes, setFlowInstance });
    rerender(<FlowEditorPage />);

    expect(setFlowInstance).toHaveBeenCalledTimes(1);

    const leftRightNodes = topBottomNodes.map((node) => ({
      ...node,
      data: { ...node.data, edgeDirection: 'LR' },
    }));
    testState.editor = buildEditor('LR', { nodes: leftRightNodes, setFlowInstance });
    rerender(<FlowEditorPage />);

    await waitFor(() => expect(setFlowInstance).toHaveBeenCalledTimes(2));

    testState.editor = buildEditor('TB', { nodes: leftRightNodes, setFlowInstance });
    rerender(<FlowEditorPage />);

    expect(setFlowInstance).toHaveBeenCalledTimes(2);

    testState.editor = buildEditor('TB', { nodes: topBottomNodes, setFlowInstance });
    rerender(<FlowEditorPage />);

    await waitFor(() => expect(setFlowInstance).toHaveBeenCalledTimes(3));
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
        connectionInProgress: true,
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
      expect(renderedNodes.some((node) => node.data.connectionInProgress)).toBe(false);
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
