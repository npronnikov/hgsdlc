// Слитный сьют: 6 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi, afterEach } from 'vitest';
import { useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import type { ComponentType, ReactNode } from 'react';
import { act, cleanup, fireEvent, render as renderWithTestingLibrary, screen, waitFor, within } from '@testing-library/react';
import { ConfigProvider, Modal } from 'antd';
import { i18n } from '@shared/i18n';
import { setFlowEditorLiveState } from '@domains/assistant';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { FlowEditorPage } from './FlowEditorPage';
import type { EdgeDirection } from '../../lib';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
import { FlowVersionPanel } from './FlowMetaPanel';
import { NodeBasicFields } from './NodeBasicFields';
import userEvent from '@testing-library/user-event';
import { NodeLinkedResources } from './NodeLinkedResources';
import { buildRetryErrorOptions } from './NodeRetryPolicy';
import { NodeTransitions } from './NodeTransitions';

// Router context is also needed by real navigation anchors inside the editor.
const render = (ui: ReactNode) => renderWithTestingLibrary(ui, { wrapper: MemoryRouter });

// Канонический мок-харнесс flow-editor/ui (рецепт gate): testState — hoisted-стенд
// FlowEditorPage; '@shared/index' — importActual-spread с точечными override (message.info —
// vi.fn, useAuth — мутабельный auth из NodeBasicFields-сьюта); './FlowMetaPanel' — сменные
// компоненты-дубли (null = настоящий, FlowVersionPanel-сьют рендерит реальный компонент).


const testState = vi.hoisted(() => ({
  editor: null as Record<string, unknown> | null,
  editorHook: null as (() => Record<string, unknown>) | null,
  deferReactFlowInit: false,
  deferredReactFlowInit: null as (() => void) | null,
  controlsProps: [] as Array<Record<string, unknown>>,
  fitView: vi.fn(),
  flowId: 'demo-flow',
  messageInfo: vi.fn(),
  monacoProps: [] as Array<Record<string, unknown>>,
  outlineProps: [] as Array<Record<string, unknown>>,
  inspectorProps: [] as Array<Record<string, unknown>>,
  reactFlowProps: [] as Array<Record<string, unknown>>,
  providerOptions: [
    { type: 'jenkins', display_name: 'Jenkins' },
    { type: 'gitlab', display_name: 'GitLab CI' },
  ],
}));

// useAuth-стенд: расширенная форма (user/token/loading + roleCatalog из NodeBasicFields).
const auth = vi.hoisted(() => ({
  user: null as null | { roles: string[] },
  token: '',
  loading: false,
  roleCatalog: null as unknown,
  roleCatalogLoading: false,
  roleCatalogError: null as string | null,
  reloadRoleCatalog: vi.fn(),
}));

// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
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
    message: { ...actual.message, info: testState.messageInfo },
    useAuth: () => auth,
    useFullscreen: () => [false, vi.fn()],
    useExternalGateProviders: () => ({ providers: testState.providerOptions, loading: false, error: null }),
  };
});

vi.mock('@domains/assistant', async () => {
  const actual = await vi.importActual<typeof import('@domains/assistant')>('@domains/assistant');
  return { ...actual, setFlowEditorLiveState: vi.fn() };
});

vi.mock('../hooks/useFlowEditProposal', () => ({
  useFlowEditProposal: vi.fn(),
}));

vi.mock('../hooks/useFlowEditor', () => ({
  useFlowEditor: () => testState.editorHook?.() ?? testState.editor,
}));

// Сменные компоненты-дубли: FlowEditorPage-сьют назначает заглушки в своём beforeEach,
// FlowVersionPanel-сьют оставляет null → рендерится настоящий FlowVersionPanel.
const flowMetaPanelStubs = vi.hoisted(() => ({
  FlowMetaPanel: null as null | ComponentType<Record<string, unknown>>,
  FlowVersionPanel: null as null | ComponentType<Record<string, unknown>>,
}));
vi.mock('./FlowMetaPanel', async () => {
  const actual = await vi.importActual<typeof import('./FlowMetaPanel')>('./FlowMetaPanel');
  return {
    ...actual,
    FlowMetaPanel: (props: Record<string, unknown>) => {
      const Stub = (flowMetaPanelStubs.FlowMetaPanel ?? actual.FlowMetaPanel) as unknown as ComponentType<Record<string, unknown>>;
      return <Stub {...props} />;
    },
    FlowVersionPanel: (props: Record<string, unknown>) => {
      const Stub = (flowMetaPanelStubs.FlowVersionPanel ?? actual.FlowVersionPanel) as unknown as ComponentType<Record<string, unknown>>;
      return <Stub {...props} />;
    },
  };
});

vi.mock('./FlowOutline', () => ({
  FlowOutline: (props: Record<string, unknown>) => {
    testState.outlineProps.push(props);
    return <div>Flow outline</div>;
  },
}));

vi.mock('./NodeEditPanel', () => ({
  NodeEditPanel: (props: { editor: Record<string, unknown> }) => {
    testState.inspectorProps.push(props.editor);
    return <div>Node edit panel</div>;
  },
}));

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return {
    ...actual,
    useBlocker: () => ({ state: 'unblocked' }),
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
    Controls: (props: Record<string, unknown>) => {
      testState.controlsProps.push(props);
      return <div />;
    },
    ReactFlow: (props: Record<string, unknown>) => {
      testState.reactFlowProps.push(props);
      React.useEffect(() => {
        const onInit = props.onInit as ((instance: unknown) => void) | undefined;
        const initialize = () => onInit?.({ fitView: testState.fitView, project: (point: unknown) => point });
        if (testState.deferReactFlowInit) {
          testState.deferredReactFlowInit = initialize;
        } else {
          initialize();
        }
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

beforeEach(() => {
  auth.user = null;
  auth.token = '';
  auth.loading = false;
  auth.roleCatalog = null;
  auth.roleCatalogLoading = false;
  auth.roleCatalogError = null;
  auth.reloadRoleCatalog.mockReset();
  testState.messageInfo.mockReset();
  flowMetaPanelStubs.FlowMetaPanel = null;
  flowMetaPanelStubs.FlowVersionPanel = null;
});

describe('FlowEditorPage.test', () => {
function latestReactFlowProps(): Record<string, unknown> {
  return testState.reactFlowProps[testState.reactFlowProps.length - 1] ?? {};
}

type CanvasNodeProbe = {
  dragHandle?: string;
  id: string;
  selected?: boolean;
  data: {
    connectionInProgress?: boolean;
    connectionExistingRoutes?: string[];
    connectionTargetState?: 'available' | 'existing' | 'unavailable';
    validationErrorCount?: number;
  };
};

function buildEditor(direction: EdgeDirection, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    hasUnsavedChanges: () => false,
    flowMeta: {
      flowId: 'demo-flow',
      canonicalName: 'demo-flow@1.0',
      scope: 'organization',
    },
    nodes: [],
    setNodes: vi.fn(),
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
    validationIssues: [],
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
    testState.deferReactFlowInit = false;
    testState.deferredReactFlowInit = null;
    testState.controlsProps = [];
    testState.fitView.mockReset().mockReturnValue(true);
    testState.editorHook = null;
    testState.flowId = 'demo-flow';
    testState.messageInfo.mockReset();
    testState.monacoProps = [];
    testState.outlineProps = [];
    testState.inspectorProps = [];
    testState.reactFlowProps = [];
    testState.editor = buildEditor('TB');
    // Заглушки панели метаданных/версий (как в исходной фабрике мока './FlowMetaPanel');
    // FlowVersionPanel-сьют оставляет null и рендерит настоящий компонент.
    flowMetaPanelStubs.FlowMetaPanel = () => <div>Flow meta panel</div>;
    flowMetaPanelStubs.FlowVersionPanel = () => <div>Flow version panel</div>;
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('provides a real debug navigation link without publishing the draft', async () => {
    const openPublishDialog = vi.fn();
    testState.editor = buildEditor('TB', { canManageCatalog: true, isEditing: false,
      currentStatus: 'draft', openPublishDialog });
    render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    expect(await screen.findByRole('link', { name: /Debug run/ })).toHaveAttribute('href', '/flow-debug?flowId=demo-flow%401.0');
    expect(openPublishDialog).not.toHaveBeenCalled();
  });

  it('shows create-version for published flows only when there is no draft, without offering debug', () => {
    const startDraftFromPublished = vi.fn();
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      isEditing: false,
      isReadOnly: true,
      currentStatus: 'published',
      draftForMajor: null,
      startDraftFromPublished,
    });
    const { rerender } = render(<FlowEditorPage />);

    expect(screen.queryByRole('button', { name: /Actions/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Debug run/ })).not.toBeInTheDocument();
    const action = screen.getByRole('button', { name: /Create new version 1\.1/ });
    expect(action).toHaveClass('ant-btn-primary');
    fireEvent.click(action);
    expect(startDraftFromPublished).toHaveBeenCalledOnce();

    testState.editor = { ...testState.editor, draftForMajor: { version: '1.1', status: 'draft' } };
    rerender(<FlowEditorPage />);

    expect(screen.queryByRole('button', { name: /Debug run/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Actions|Create new version/ })).not.toBeInTheDocument();
  });

  it.each([true, false])('shows the selected snapshot when YAML was initially open: %s', (yamlOpen) => {
    const node = (title: string) => ({ id: 'same-id', position: { x: 0, y: 0 }, data: { title, instruction: title, edgeDirection: 'TB' } });
    const snapshot = (version: string, showYaml: boolean) => buildEditor('TB', {
      isEditing: false, isReadOnly: true, showYaml,
      rawFlowYaml: `# original ${version}\nversion: "${version}"\n`,
      flowVersionLabel: version,
      nodes: [node(version)], selectedNode: node(version), selectedNodeId: 'same-id',
    });
    testState.editor = snapshot('1.0', yamlOpen);
    const { rerender } = render(<FlowEditorPage />);
    if (yamlOpen) expect(testState.monacoProps.at(-1)?.defaultValue).toContain('# original 1.0');
    for (const version of ['2.0', '1.0']) {
      testState.editor = snapshot(version, yamlOpen);
      rerender(<FlowEditorPage />);
      testState.editor = snapshot(version, true);
      rerender(<FlowEditorPage />);
      expect(testState.monacoProps.at(-1)?.defaultValue).toBe(`# original ${version}\nversion: "${version}"\n`);
      testState.editor = snapshot(version, false);
      rerender(<FlowEditorPage />);
      expect(latestReactFlowProps().nodes).toEqual(expect.arrayContaining([
        expect.objectContaining({ id: 'same-id', data: expect.objectContaining({ title: version, instruction: version }) }),
      ]));
      expect(testState.inspectorProps.at(-1)?.selectedNode).toEqual(node(version));
    }
  });

  it.each([true, false])('discards stale YAML and its timer on edit exit, with YAML visible: %s', (visibleOnExit) => {
    vi.useFakeTimers();
    const importFlowYaml = vi.fn().mockReturnValue(false);
    const saved = '# saved A\nversion: "1.0"\n';
    testState.editor = buildEditor('TB', { showYaml: true, rawFlowYaml: saved, importFlowYaml });
    const { rerender } = render(<FlowEditorPage />);
    const onChange = testState.monacoProps.at(-1)?.onChange as (value: string) => void;
    act(() => onChange('nodes: [invalid'));
    // A normal rerender must preserve an unfinished edit.
    testState.editor = { ...testState.editor, buildFlowYaml: vi.fn(() => 'unrelated render') };
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe('nodes: [invalid');

    testState.editor = { ...testState.editor, isEditing: false, isReadOnly: true, showYaml: visibleOnExit };
    rerender(<FlowEditorPage />);
    testState.editor = { ...testState.editor, showYaml: true };
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe(saved);
    testState.editor = { ...testState.editor, rawFlowYaml: '# saved B\n', flowVersionLabel: '2.0' };
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe('# saved B\n');
    testState.editor = { ...testState.editor, isEditing: true, isReadOnly: false };
    rerender(<FlowEditorPage />);
    act(() => vi.advanceTimersByTime(1000));
    expect(importFlowYaml).not.toHaveBeenCalled();
  });

  it('keeps an unapplied YAML edit in the leave check when switching back to the graph', () => {
    const hasUnsavedChanges = vi.fn(() => false);
    testState.editor = buildEditor('TB', { showYaml: true, hasUnsavedChanges });
    const { rerender } = render(<FlowEditorPage />);
    const onChange = testState.monacoProps.at(-1)?.onChange as (value: string) => void;
    act(() => onChange('nodes: ['));
    testState.editor = { ...testState.editor, showYaml: false };
    rerender(<FlowEditorPage />);
    expect(hasUnsavedChanges).toHaveBeenLastCalledWith('nodes: [');
  });

  it('cancels pending YAML auto-apply on a route change during editing', () => {
    vi.useFakeTimers();
    const importFlowYaml = vi.fn();
    testState.editor = buildEditor('TB', { showYaml: true, importFlowYaml });
    const { rerender } = render(<FlowEditorPage />);
    act(() => (testState.monacoProps.at(-1)?.onChange as (value: string) => void)('old route text'));
    expect(setFlowEditorLiveState).toHaveBeenLastCalledWith(expect.objectContaining({ currentYaml: 'old route text' }));
    testState.flowId = 'flow-b';
    testState.editor = buildEditor('TB', { showYaml: true, importFlowYaml, buildFlowYaml: () => 'flow B draft' });
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe('flow B draft');
    expect(setFlowEditorLiveState).toHaveBeenLastCalledWith(expect.objectContaining({ currentYaml: 'flow B draft' }));
    act(() => vi.advanceTimersByTime(1000));
    expect(importFlowYaml).not.toHaveBeenCalled();
  });

  it('keeps the typed YAML after auto-apply and validation rerenders, while still syncing graph edits', () => {
    vi.useFakeTimers();
    const importFlowYaml = vi.fn().mockReturnValue(true);
    const initial = 'id: demo-flow\ntitle: Initial\nnodes: []\n';
    const typed = '# Keep this comment\nid: demo-flow\ntitle: Edited\nnodes: []\n';
    const serialized = 'id: demo-flow\ntitle: Edited\nnodes: []\n';
    const snapshot = (raw: string, graph: string, overrides: Record<string, unknown> = {}) => buildEditor('TB', {
      showYaml: true, importFlowYaml, rawFlowYaml: raw, buildFlowYaml: () => graph, ...overrides,
    });
    testState.editor = snapshot(initial, initial);
    const { rerender } = render(<FlowEditorPage />);
    let buffer = initial;
    const viewState = { cursorState: [{ position: { lineNumber: 2, column: 5 } }], viewState: { scrollTop: 120 } };
    const restoreViewState = vi.fn();
    const executeEdits = vi.fn((_source: string, edits: Array<{ text: string }>) => {
      buffer = edits[0]!.text;
      (testState.monacoProps.at(-1)?.onChange as (value: string) => void)(buffer);
      return true;
    });
    const monaco = {
      getValue: () => buffer,
      getModel: () => ({ getOffsetAt: () => 0, getFullModelRange: () => ({ startLineNumber: 1, startColumn: 1, endLineNumber: 4, endColumn: 1 }) }),
      executeEdits, saveViewState: () => viewState, restoreViewState, pushUndoStop: vi.fn(),
      addCommand: vi.fn(), onDidChangeCursorPosition: vi.fn(),
    };
    act(() => (testState.monacoProps.at(-1)?.onMount as (instance: typeof monaco, ns: unknown) => void)(monaco, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));
    act(() => {
      buffer = typed;
      (testState.monacoProps.at(-1)?.onChange as (value: string) => void)(typed);
    });
    // A stale React render must never write its value back over Monaco's live buffer.
    expect(testState.monacoProps.at(-1)).not.toHaveProperty('value');
    act(() => vi.advanceTimersByTime(900));
    expect(importFlowYaml).toHaveBeenCalledWith(typed, expect.objectContaining({ silent: true }));

    // Auto-apply updates the graph, whose serialization differs from the user's text.
    testState.editor = snapshot(typed, serialized, { validationLoading: true });
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe(typed);
    for (const state of [{ validationChecking: true }, { validationHasResult: true }, { selectedNodeId: 'another-node' }]) {
      testState.editor = snapshot(typed, serialized, state);
      rerender(<FlowEditorPage />);
      expect(testState.monacoProps.at(-1)?.defaultValue).toBe(typed);
      expect(buffer).toBe(typed);
    }
    expect(executeEdits).not.toHaveBeenCalled();

    const graphEdit = serialized.replace('Edited', 'Changed in inspector');
    testState.editor = snapshot(typed, graphEdit);
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe(graphEdit);
    expect(buffer).toBe(graphEdit);
    expect(executeEdits).toHaveBeenCalledOnce();
    expect(restoreViewState).toHaveBeenCalledWith(viewState);
    act(() => vi.advanceTimersByTime(1000));
    expect(importFlowYaml).toHaveBeenCalledTimes(1);
  });

  it('discards private Monaco text and its pending import when the same flow changes actor ownership', () => {
    vi.useFakeTimers();
    const importFlowYaml = vi.fn();
    testState.editor = buildEditor('TB', { draftIdentity: 'actor-a:session-a:demo-flow', showYaml: true, importFlowYaml });
    const { rerender } = render(<FlowEditorPage />);
    act(() => (testState.monacoProps.at(-1)?.onChange as (value: string) => void)('private actor A draft'));
    testState.editor = buildEditor('TB', { draftIdentity: 'actor-b:session-b:demo-flow', showYaml: true,
      importFlowYaml, buildFlowYaml: () => 'actor B snapshot' });
    rerender(<FlowEditorPage />);
    expect(testState.monacoProps.at(-1)?.defaultValue).toBe('actor B snapshot');
    expect(setFlowEditorLiveState).toHaveBeenLastCalledWith(expect.objectContaining({ currentYaml: 'actor B snapshot' }));
    act(() => vi.advanceTimersByTime(1000));
    expect(importFlowYaml).not.toHaveBeenCalled();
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

  it.each(['graph', 'catalog'])('preserves a newer %s edit when the older save response arrives', async (edit) => {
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

    if (edit === 'graph') graphYaml = 'id: demo-flow\ntitle: unsaved v2\n';
    const unsavedGraph = graphYaml;
    testState.editor = buildEditor('TB', {
      canManageCatalog: true,
      flowMeta: { flowId: 'demo-flow', canonicalName: 'demo-flow@1.0', scope: 'organization',
        teamCode: edit === 'catalog' ? 'another-team' : undefined },
      buildFlowYaml: vi.fn(() => graphYaml),
      saveFlow,
      setIsEditing,
    });
    rerender(<FlowEditorPage />);
    await act(async () => resolveSave(true));

    expect(graphYaml).toBe(unsavedGraph);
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
    await waitFor(() => expect(screen.getByRole('button', { name: /Actions/ })).toBeInTheDocument());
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

  it('hides an open discard confirmation with the protected page and rejects its late action', async () => {
    const cancelEdit = vi.fn().mockResolvedValue(true);
    testState.editor = buildEditor('TB', { canManageCatalog: true, cancelEdit });
    const view = (visible: boolean) => <PermissionVisibilityContext.Provider value={visible}>
      <div id="protected-editor" style={{ display: visible ? undefined : 'none' }}>
        <ConfigProvider getPopupContainer={() => document.getElementById('protected-editor')!}>
          <PermissionModalProvider><ConfigProvider getPopupContainer={() => document.body}><FlowEditorPage /></ConfigProvider></PermissionModalProvider>
        </ConfigProvider>
      </div>
    </PermissionVisibilityContext.Provider>;
    const { rerender } = render(view(true));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog).toBeVisible());
    const discard = within(dialog).getByRole('button', { name: 'Discard changes' });
    rerender(view(false));
    expect(dialog).not.toBeVisible();
    fireEvent.click(discard);
    expect(cancelEdit).not.toHaveBeenCalled();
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
    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Publish/ }));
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

  it('passes the number of linked validation errors into each canvas node', async () => {
    testState.editor = buildEditor('TB', {
      nodes: [{
        id: 'broken',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'broken', nodeKind: 'ai' },
      }],
      validationIssues: [
        { message: 'Missing instruction', nodeId: 'broken' },
        { message: 'Missing transition', nodeId: 'broken' },
        { message: 'Missing coding agent' },
      ],
      validationErrors: ['Missing instruction', 'Missing transition', 'Missing coding agent'],
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
    expect(renderedNodes[0]?.data.validationErrorCount).toBe(2);
  });

  it.each([
    ['en', 'Show errors', 'multirepository project path must use alias:path: node -> docs/Project Name Is Required.md',
      'flow_yaml.description must be at most 1024 characters'],
    ['ru', 'Показать ошибки', 'путь к проекту в мультирепозитории должен использовать alias:path: node -> docs/Project Name Is Required.md',
      'Поле flow_yaml.description должно содержать не более 1024 символов'],
  ])('preserves local diagnostics and localizes server errors in %s', async (locale, showErrors, local, server) => {
    const reason = 'flow_yaml.description must be at most 1024 characters';
    testState.editor = buildEditor('TB', {
      validationIssues: [{ message: reason, fromServer: true }, { message: local }],
      validationErrors: [reason, local],
    });
    const previousLanguage = i18n.language;
    await i18n.changeLanguage(locale);
    try {
      render(<FlowEditorPage />);
      fireEvent.click(screen.getByRole('button', { name: showErrors }));
      expect(screen.getByText(server)).toBeVisible();
      expect(screen.getByText(local)).toBeVisible();
    } finally {
      await i18n.changeLanguage(previousLanguage);
    }
  });

  it('preserves selection changes already applied by React Flow', async () => {
    testState.editor = buildEditor('TB', {
      nodes: [
        { id: 'selected', type: 'flowNode', position: { x: 0, y: 0 }, selected: true, data: { id: 'selected', nodeKind: 'ai' } },
        { id: 'other', type: 'flowNode', position: { x: 0, y: 160 }, data: { id: 'other', nodeKind: 'terminal' } },
      ],
      selectedNodeId: null,
    });
    render(<FlowEditorPage />);

    await screen.findByTestId('flow-canvas');
    const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
    expect(renderedNodes.find((node) => node.id === 'selected')?.selected).toBe(true);
  });

  it('selects the linked canvas node when a problem is clicked', async () => {
    function useProblemSelectionEditor() {
      const [nodes, setNodes] = useState([
        { id: 'broken', type: 'flowNode', position: { x: 0, y: 0 }, data: { id: 'broken', nodeKind: 'ai' } },
        { id: 'other', type: 'flowNode', position: { x: 0, y: 160 }, selected: true, data: { id: 'other', nodeKind: 'terminal' } },
      ]);
      const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
      return buildEditor('TB', {
        nodes,
        setNodes,
        selectedNodeId,
        setSelectedNodeId,
        validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
        validationErrors: ['Missing instruction'],
      });
    }
    testState.editorHook = useProblemSelectionEditor;
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));

    const renderedNodes = latestReactFlowProps().nodes as CanvasNodeProbe[];
    expect(renderedNodes.find((node) => node.id === 'broken')?.selected).toBe(true);
    expect(renderedNodes.find((node) => node.id === 'other')?.selected).toBe(false);
  });

  it('includes node IDs in accessible names for otherwise identical problems', () => {
    testState.editor = buildEditor('TB', {
      nodes: [
        { id: 'node-a', type: 'flowNode', position: { x: 0, y: 0 }, data: { id: 'node-a', nodeKind: 'ai' } },
        { id: 'node-b', type: 'flowNode', position: { x: 0, y: 160 }, data: { id: 'node-b', nodeKind: 'ai' } },
      ],
      validationIssues: [
        { message: 'Missing instruction', nodeId: 'node-a' },
        { message: 'Missing instruction', nodeId: 'node-b' },
      ],
      validationErrors: ['Missing instruction', 'Missing instruction'],
    });
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    expect(screen.getByRole('button', { name: 'Missing instruction node-a' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Missing instruction node-b' })).toBeInTheDocument();
  });

  it('keeps validation status in the toolbar without inserting banners above the canvas', () => {
    testState.editor = buildEditor('TB', { validationHasResult: true });
    const { rerender, container } = render(<FlowEditorPage />);
    const canvas = container.querySelector('.flow-canvas');
    const status = screen.getByRole('status');
    expect(status.closest('.flow-editor-center-toolbar')).toContainElement(screen.getByRole('tab', { name: 'YAML' }));
    expect(status).toHaveTextContent('Checked');

    testState.editor = buildEditor('TB', { validationLoading: true, validationChecking: true, validationHasResult: true });
    rerender(<FlowEditorPage />);
    expect(container.querySelector('.flow-canvas')).toBe(canvas);
    expect(screen.getByRole('status')).toBe(status);
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(container.querySelector('.flow-validation-alert')).toBeNull();
  });

  it.each([false, true])('focuses a syntax error only on click and ignores stale text: %s', stale => {
    const source = 'id: demo\nnodes: [';
    const issue = { message: 'Line 2, column 9: missing ]', yamlPosition: { line: 2, column: 9 }, yamlSource: source };
    testState.editor = buildEditor('TB', { showYaml: true, validationIssues: [issue], validationErrors: [issue.message] });
    render(<FlowEditorPage />);
    const instance = {
      getValue: () => stale ? 'newer draft' : source, getModel: () => null,
      addCommand: vi.fn(), onDidChangeCursorPosition: vi.fn(), setSelection: vi.fn(),
      revealPositionInCenter: vi.fn(), focus: vi.fn(),
    };
    act(() => (testState.monacoProps.at(-1)?.onMount as (instance: unknown, ns: unknown) => void)(instance, { KeyMod: { CtrlCmd: 1 }, KeyCode: { KeyS: 2 } }));
    expect(instance.setSelection).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: issue.message }));
    if (stale) expect(instance.setSelection).not.toHaveBeenCalled();
    else {
      expect(instance.setSelection).toHaveBeenCalledWith({ startLineNumber: 2, startColumn: 9, endLineNumber: 2, endColumn: 10 });
      expect(instance.focus).toHaveBeenCalledOnce();
    }
  });

  it('shows node title, ID and original details for a translated rule error', () => {
    const reason = "Node work: $: required property 'instruction' not found";
    testState.editor = buildEditor('TB', {
      nodes: [{ id: 'work', position: { x: 0, y: 0 }, data: { title: 'Build project' } }],
      validationIssues: [{ message: reason, nodeId: 'work', fromServer: true }], validationErrors: [reason],
    });
    render(<FlowEditorPage />);
    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    expect(screen.getByRole('button', { name: /Build project.*Required field instruction.*work/ })).toBeInTheDocument();
    expect(screen.getByText('Original message')).toBeInTheDocument();
    expect(screen.getByText(reason)).toBeInTheDocument();
  });

  it('preserves named sidebar landmarks while collapsing and restoring panels', () => {
    testState.editor = buildEditor('TB');
    render(<FlowEditorPage />);
    expect(screen.getAllByRole('complementary')).toHaveLength(2);
    for (const title of ['Flow', 'Inspector']) {
      const landmark = screen.getByRole('complementary', { name: title });
      fireEvent.click(within(landmark).getByRole('button', { name: `Collapse ${title} panel` }));
      expect(screen.getByRole('complementary', { name: title })).toBe(landmark);
      fireEvent.click(within(landmark).getByRole('button', { name: `Expand ${title} panel` }));
      expect(within(landmark).getByRole('button', { name: `Collapse ${title} panel` })).toBeVisible();
    }
  });

  it('restores editor side panels directly and keeps their content mounted', () => {
    testState.editor = buildEditor('TB');
    render(<FlowEditorPage />);
    for (const title of ['Flow', 'Inspector']) {
      const hide = screen.getByRole('button', { name: `Collapse ${title} panel` });
      const card = hide.closest('.flow-workspace-panel');
      fireEvent.click(hide);
      expect(card).not.toBeVisible();
      const expand = screen.getByRole('button', { name: `Expand ${title} panel` });
      expect(expand).toHaveFocus();
      fireEvent.click(expand);
      expect(card).toBeVisible();
      expect(screen.getByRole('button', { name: `Collapse ${title} panel` }).closest('.flow-workspace-panel')).toBe(card);
    }
  });

  it('keeps Problems hidden until Show errors opens it expanded', async () => {
    testState.editor = buildEditor('TB', {
      validationIssues: [
        { message: 'Missing instruction', nodeId: 'broken' },
        { message: 'Missing coding agent' },
      ],
      validationErrors: ['Missing instruction', 'Missing coding agent'],
    });
    render(<FlowEditorPage />);

    expect(screen.getByRole('status')).toHaveTextContent('Errors: 2');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    const showErrorsButton = screen.getByRole('button', { name: 'Show errors' });
    expect(showErrorsButton).toHaveAttribute('aria-controls', 'flow-validation-problems');
    expect(showErrorsButton).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('region', { name: 'Problems' })).not.toBeInTheDocument();
    fireEvent.click(showErrorsButton);

    expect(showErrorsButton).toHaveAttribute('aria-expanded', 'true');
    const problemsPanel = screen.getByRole('region', { name: 'Problems' });
    expect(within(problemsPanel).getByRole('heading', { name: 'Problems' })).toBeInTheDocument();
    expect(within(problemsPanel).queryByRole('button', { name: 'Collapse Problems' })).not.toBeInTheDocument();
    expect(within(problemsPanel).getByRole('list')).toBeInTheDocument();
    expect(screen.getByText('Missing instruction')).toBeInTheDocument();
    expect(screen.getByText('Missing coding agent')).toBeInTheDocument();
  });

  it('hides the expanded Problems panel when Show errors is pressed again', () => {
    testState.editor = buildEditor('TB', {
      validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
      validationErrors: ['Missing instruction'],
    });
    render(<FlowEditorPage />);

    const showErrorsButton = screen.getByRole('button', { name: 'Show errors' });
    fireEvent.click(showErrorsButton);
    expect(screen.getByRole('region', { name: 'Problems' })).toBeInTheDocument();

    fireEvent.click(showErrorsButton);
    expect(screen.queryByRole('region', { name: 'Problems' })).not.toBeInTheDocument();
    expect(showErrorsButton).toHaveAttribute('aria-expanded', 'false');
  });

  it('keeps the Problems panel open while checking and after the last error is fixed', () => {
    testState.editor = buildEditor('TB', {
      validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
      validationErrors: ['Missing instruction'],
    });
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    expect(screen.getByRole('region', { name: 'Problems' })).toBeInTheDocument();

    const panel = screen.getByRole('region', { name: 'Problems' });
    testState.editor = buildEditor('TB', { validationLoading: true, validationChecking: true });
    rerender(<FlowEditorPage />);
    expect(screen.getByRole('region', { name: 'Problems' })).toBe(panel);
    testState.editor = buildEditor('TB', { validationHasResult: true });
    rerender(<FlowEditorPage />);
    expect(screen.getByRole('region', { name: 'Problems' })).toBe(panel);
    expect(within(panel).getByText('No errors')).toBeInTheDocument();

    testState.editor = buildEditor('TB', {
      validationIssues: [{ message: 'Missing coding agent' }],
      validationErrors: ['Missing coding agent'],
    });
    rerender(<FlowEditorPage />);
    expect(screen.getByRole('region', { name: 'Problems' })).toBe(panel);
    expect(screen.getByRole('button', { name: 'Show errors' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('replaces Views with a Problems rail that retains the error count', async () => {
    testState.editor = buildEditor('TB', {
      validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
      validationErrors: ['Missing instruction'],
    });
    render(<FlowEditorPage />);

    expect(screen.queryByRole('button', { name: /Views/ })).not.toBeInTheDocument();
    const expand = screen.getByRole('button', { name: 'Expand Problems panel' });
    expect(expand).toHaveTextContent('1');
    fireEvent.click(expand);
    expect(screen.getByRole('region', { name: 'Problems' })).toBeVisible();
  });

  it('focuses the linked node and reopens the Inspector when a problem is clicked', async () => {
    const brokenNode = {
      id: 'broken',
      type: 'flowNode',
      position: { x: 120, y: 240 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const setSelectedNodeId = vi.fn();
    const setShowYaml = vi.fn();
    testState.editor = buildEditor('TB', {
      nodes: [brokenNode],
      setSelectedNodeId,
      setShowYaml,
      validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
      validationErrors: ['Missing instruction'],
    });
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Collapse Inspector panel' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));

    expect(setSelectedNodeId).toHaveBeenCalledWith('broken');
    expect(setShowYaml).toHaveBeenCalledWith(false);
    expect(testState.fitView).toHaveBeenLastCalledWith({
      nodes: [brokenNode],
      duration: 400,
      padding: 1.25,
      maxZoom: 1.2,
    });
    expect(screen.getByRole('button', { name: 'Collapse Inspector panel' })).toBeInTheDocument();
  });

  it('waits for the initial layout to render a problem node before focusing it', async () => {
    const brokenNode = {
      id: 'broken',
      type: 'flowNode',
      position: { x: 120, y: 240 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    const validationErrors = ['Missing instruction'];
    testState.editor = buildEditor('TB', {
      nodes: [brokenNode],
      flowInstance,
      isReadOnly: true,
      isEditing: false,
      layoutPending: true,
      hasLayoutForCurrentNodes: false,
      validationIssues,
      validationErrors,
    });
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    expect(latestReactFlowProps().nodes).toEqual([]);
    expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));

    testState.editor = buildEditor('TB', {
      nodes: [brokenNode],
      flowInstance,
      isReadOnly: true,
      isEditing: false,
      layoutPending: false,
      layoutRevision: 1,
      hasLayoutForCurrentNodes: true,
      validationIssues,
      validationErrors,
    });
    rerender(<FlowEditorPage />);
    expect(latestReactFlowProps().nodes).toHaveLength(1);
    expect(testState.fitView).toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
  });

  it('retries focusing a problem node after React Flow measures it', () => {
    const brokenNode = {
      id: 'broken',
      type: 'flowNode',
      position: { x: 120, y: 240 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    testState.fitView.mockReturnValueOnce(false).mockReturnValue(true);
    testState.editor = buildEditor('TB', {
      nodes: [brokenNode],
      flowInstance,
      validationIssues,
      validationErrors: ['Missing instruction'],
    });
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    expect(testState.fitView).toHaveBeenCalledTimes(1);

    const measuredNode = { ...brokenNode, width: 300, height: 104 };
    testState.editor = buildEditor('TB', {
      nodes: [measuredNode],
      flowInstance,
      validationIssues,
      validationErrors: ['Missing instruction'],
    });
    rerender(<FlowEditorPage />);
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({ nodes: [measuredNode] }));
    expect(testState.fitView).toHaveBeenCalledTimes(2);
  });

  it('does not let a scheduled layout fit override problem focus', async () => {
    const brokenNode = {
      id: 'broken',
      type: 'flowNode',
      position: { x: 120, y: 240 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    testState.editor = buildEditor('TB', {
      nodes: [brokenNode],
      layoutRevision: 1,
      validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
      validationErrors: ['Missing instruction'],
    });
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    expect(testState.fitView).toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(testState.fitView).toHaveBeenCalledTimes(1);
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
  });

  it('refocuses the problem after node measurement triggers another layout', async () => {
    const brokenNode = {
      id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    const editor = (node: typeof brokenNode, layoutRevision: number, layoutPending: boolean) => buildEditor('TB', {
      nodes: [node], flowInstance, layoutRevision, layoutPending,
      isReadOnly: true, isEditing: false,
      validationIssues, validationErrors: ['Missing instruction'],
    });
    testState.fitView.mockReturnValueOnce(false).mockReturnValue(true);
    testState.editor = editor(brokenNode, 1, false);
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    const measuredNode = { ...brokenNode, width: 320, height: 120 };
    testState.editor = editor(measuredNode, 1, false);
    rerender(<FlowEditorPage />);
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({ nodes: [measuredNode] }));

    testState.editor = editor(measuredNode, 1, true);
    rerender(<FlowEditorPage />);
    const layoutedNode = { ...measuredNode, position: { x: 400, y: 600 } };
    testState.editor = editor(layoutedNode, 2, false);
    rerender(<FlowEditorPage />);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(testState.fitView).toHaveBeenLastCalledWith(expect.objectContaining({ nodes: [layoutedNode] }));
  });

  it('waits for the new canvas instance when layout changes the canvas key', async () => {
    const oldNode = {
      id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'broken', nodeKind: 'ai', edgeDirection: 'TB' },
    };
    const layoutedNode = {
      ...oldNode,
      position: { x: 400, y: 600 },
      data: { ...oldNode.data, edgeDirection: 'LR' },
    };
    const staleFitView = vi.fn().mockReturnValue(true);
    testState.deferReactFlowInit = true;
    let finishLayout = () => {};
    function useKeyedCanvasEditor() {
      const [nodes, setNodes] = useState([oldNode]);
      const [layoutPending, setLayoutPending] = useState(true);
      const [layoutRevision, setLayoutRevision] = useState(0);
      const [flowInstance, setFlowInstance] = useState<Record<string, unknown>>({
        fitView: staleFitView, project: (point: unknown) => point,
      });
      finishLayout = () => {
        setNodes([layoutedNode]);
        setLayoutPending(false);
        setLayoutRevision(1);
      };
      return buildEditor('TB', {
        nodes, setNodes, layoutPending, layoutRevision,
        hasLayoutForCurrentNodes: !layoutPending,
        flowInstance, setFlowInstance,
        isReadOnly: true, isEditing: false,
        validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
        validationErrors: ['Missing instruction'],
      });
    }
    testState.editorHook = useKeyedCanvasEditor;
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    act(() => finishLayout());
    expect(staleFitView).not.toHaveBeenCalled();
    expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [layoutedNode] }));

    act(() => testState.deferredReactFlowInit?.());
    await waitFor(() => expect(testState.fitView).toHaveBeenCalledWith(expect.objectContaining({ nodes: [layoutedNode] })));
  });

  it('cancels pending problem focus when the user clicks elsewhere on the canvas', async () => {
    const brokenNode = {
      id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    const editor = (layoutPending: boolean, layoutRevision: number) => buildEditor('TB', {
      nodes: [brokenNode], flowInstance, layoutPending, layoutRevision,
      hasLayoutForCurrentNodes: !layoutPending,
      isReadOnly: true, isEditing: false,
      validationIssues, validationErrors: ['Missing instruction'],
    });
    testState.editor = editor(true, 0);
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    act(() => (latestReactFlowProps().onPaneClick as () => void)());
    testState.editor = editor(false, 1);
    rerender(<FlowEditorPage />);

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
  });

  it('cancels pending problem focus when the user selects another node in Outline', () => {
    const brokenNode = {
      id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const otherNode = {
      id: 'other', type: 'flowNode', position: { x: 0, y: 160 },
      data: { id: 'other', nodeKind: 'terminal' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    const editor = (layoutPending: boolean) => buildEditor('TB', {
      nodes: [brokenNode, otherNode], flowInstance, layoutPending,
      hasLayoutForCurrentNodes: !layoutPending,
      isReadOnly: true, isEditing: false,
      validationIssues, validationErrors: ['Missing instruction'],
    });
    testState.editor = editor(true);
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByText('Outline'));
    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    act(() => (testState.outlineProps.at(-1)?.onSelectNode as (nodeId: string) => void)('other'));
    testState.editor = editor(false);
    rerender(<FlowEditorPage />);
    expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
  });

  it('cancels problem focus on a user viewport gesture but not a programmatic move', () => {
    const brokenNode = {
      id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
    const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
    const editor = (layoutRevision: number) => buildEditor('TB', {
      nodes: [brokenNode], flowInstance, layoutRevision,
      isReadOnly: true, isEditing: false,
      validationIssues, validationErrors: ['Missing instruction'],
    });
    testState.editor = editor(0);
    const { rerender } = render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    const onMoveStart = latestReactFlowProps().onMoveStart as (event?: MouseEvent) => void;
    act(() => onMoveStart?.(undefined));
    testState.editor = editor(1);
    rerender(<FlowEditorPage />);
    expect(testState.fitView).toHaveBeenCalledTimes(2);

    testState.fitView.mockClear();
    act(() => onMoveStart?.(new WheelEvent('wheel')));
    testState.editor = editor(2);
    rerender(<FlowEditorPage />);
    expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
  });

  it.each(['onZoomIn', 'onZoomOut', 'onFitView'])(
    'cancels pending problem focus when the user invokes Controls %s',
    (controlAction) => {
      const brokenNode = {
        id: 'broken', type: 'flowNode', position: { x: 0, y: 0 },
        data: { id: 'broken', nodeKind: 'ai' },
      };
      const flowInstance = { fitView: testState.fitView, project: (point: unknown) => point };
      const validationIssues = [{ message: 'Missing instruction', nodeId: 'broken' }];
      const editor = (layoutPending: boolean) => buildEditor('TB', {
        nodes: [brokenNode], flowInstance, layoutPending,
        hasLayoutForCurrentNodes: !layoutPending,
        isReadOnly: true, isEditing: false,
        validationIssues, validationErrors: ['Missing instruction'],
      });
      testState.editor = editor(true);
      const { rerender } = render(<FlowEditorPage />);

      fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
      fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
      const controlHandler = testState.controlsProps.at(-1)?.[controlAction] as (() => void) | undefined;
      expect(controlHandler).toBeTypeOf('function');
      act(() => controlHandler?.());
      testState.editor = editor(false);
      rerender(<FlowEditorPage />);
      expect(testState.fitView).not.toHaveBeenCalledWith(expect.objectContaining({ nodes: [brokenNode] }));
    },
  );

  it('waits for the newly mounted graph before focusing a problem from YAML view', async () => {
    const brokenNode = {
      id: 'broken',
      type: 'flowNode',
      position: { x: 120, y: 240 },
      data: { id: 'broken', nodeKind: 'ai' },
    };
    const staleFitView = vi.fn();
    testState.deferReactFlowInit = true;
    function useYamlProblemEditor() {
      const [showYaml, setShowYaml] = useState(true);
      const [flowInstance, setFlowInstance] = useState<Record<string, unknown>>({
        fitView: staleFitView,
        project: (point: unknown) => point,
      });
      return buildEditor('TB', {
        nodes: [brokenNode],
        layoutRevision: 1,
        showYaml,
        setShowYaml,
        flowInstance,
        setFlowInstance,
        validationIssues: [{ message: 'Missing instruction', nodeId: 'broken' }],
        validationErrors: ['Missing instruction'],
      });
    }
    testState.editorHook = useYamlProblemEditor;
    render(<FlowEditorPage />);

    fireEvent.click(screen.getByRole('button', { name: 'Show errors' }));
    fireEvent.click(screen.getByRole('button', { name: 'Missing instruction broken' }));
    expect(await screen.findByTestId('flow-canvas')).toBeInTheDocument();
    expect(staleFitView).not.toHaveBeenCalled();

    act(() => testState.deferredReactFlowInit?.());
    await waitFor(() => expect(testState.fitView).toHaveBeenCalledWith({
      nodes: [brokenNode],
      duration: 400,
      padding: 1.25,
      maxZoom: 1.2,
    }));
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 150));
    });
    expect(testState.fitView).toHaveBeenLastCalledWith({
      nodes: [brokenNode],
      duration: 400,
      padding: 1.25,
      maxZoom: 1.2,
    });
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
});

describe('FlowVersionPanel.test', () => {
describe('FlowVersionPanel', () => {
  it('blocks version selection during editing and enables it in view mode', () => {
    const handleVersionSelect = vi.fn();
    const editor = {
      flowMeta: { flowId: 'demo' },
      versionOptions: [
        { value: '1.0', status: 'published' },
        { value: '2.0', status: 'published' },
      ],
      flowVersion: '1.0',
      isEditing: true,
      handleVersionSelect,
    } as unknown as UseFlowEditorResult;
    const { rerender } = render(<FlowVersionPanel editor={editor} />);
    const buttons = screen.getAllByRole('button');
    for (const button of buttons) expect(button).toBeDisabled();
    fireEvent.click(buttons[1]!);
    expect(handleVersionSelect).not.toHaveBeenCalled();

    rerender(<FlowVersionPanel editor={{ ...editor, isEditing: false }} />);
    expect(buttons[1]).toBeEnabled();
    fireEvent.click(buttons[1]!);
    expect(handleVersionSelect).toHaveBeenCalledWith('2.0');
  });
});
});

describe('NodeBasicFields.roleReview.test', () => {
const catalog = (exclude = true) => ({
  roles: ['Assignee', 'NewServerRole', 'InputA', 'InputB'].map(id => ({ id, scope: 'team', label: `Label ${id}`, category: 'member' })),
  assignments: { approval_assignees: ['Assignee', 'NewServerRole'], approval_reviewers: ['Assignee', 'NewServerRole'], human_input_roles: ['InputA', 'InputB'] },
  defaults: { approval_assignee: 'Assignee', human_input_roles: ['InputB'] }, constraints: { reviewers_exclude_assignee: exclude },
});
const editor = (fields: Record<string, unknown> = {}, kind = 'human_approval'): UseFlowEditorResult => ({
  selectedNode: { id: 'review', position: { x: 0, y: 0 }, data: { title: 'Review', nodeKind: kind, ...fields } },
  selectedNodeKind: kind, nodeIdDraft: 'review', isReadOnly: false, updateSelectedNode: vi.fn(),
} as unknown as UseFlowEditorResult);
const selectFor = (label: string): HTMLElement => screen.getByText(label).parentElement!.querySelector('.ant-select')!;

it('shows the external gate node type label in the Inspector field', () => {
  render(<NodeBasicFields editor={editor({}, 'external_gate')} />);
  expect(selectFor('Node type *')).toHaveTextContent('External Gate');
  expect(selectFor('Node type *')).not.toHaveTextContent('external_gate');
});

describe('server assignment controls', () => {
  beforeEach(() => { auth.roleCatalog = catalog(); auth.roleCatalogError = null; auth.roleCatalogLoading = false; auth.reloadRoleCatalog.mockClear(); });
  it('displays the server default without persisting it and offers new server roles', () => {
    const instance = editor();
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Label Assignee')).toBeInTheDocument();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
    fireEvent.mouseDown(selectFor('Reviewer roles (optional)').querySelector('.ant-select-selector')!);
    expect(screen.getByTitle('Label NewServerRole')).toBeInTheDocument();
    expect(screen.queryAllByTitle('Label Assignee')).toHaveLength(1);
  });
  it('shows all default assignee roles without turning them into an explicit assignment', () => {
    const metadata = catalog();
    Object.assign(metadata.defaults, { approval_assignee_roles: ['Assignee', 'NewServerRole'] });
    auth.roleCatalog = metadata;
    const instance = editor();
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByText('Default: Label Assignee, Label NewServerRole')).toBeInTheDocument();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
    fireEvent.mouseDown(selectFor('Assignee role').querySelector('.ant-select-selector')!);
    fireEvent.click(screen.getByTitle('Label Assignee'));
    expect(instance.updateSelectedNode).toHaveBeenCalledWith({ assignee: 'Assignee' });
  });
  it.each([true, false])('filters reviewers only when the server constraint is %s', exclude => {
    auth.roleCatalog = catalog(exclude);
    const instance = editor({ assignee: 'Assignee', reviewers: ['NewServerRole'] });
    render(<NodeBasicFields editor={instance} />);
    fireEvent.mouseDown(selectFor('Assignee role').querySelector('.ant-select-selector')!);
    fireEvent.click(screen.getAllByTitle('Label NewServerRole').at(-1)!);
    expect(instance.updateSelectedNode).toHaveBeenCalledWith({ assignee: 'NewServerRole', ...(exclude ? { reviewers: undefined } : {}) });
  });
  it('uses revision-owned normalization for display and filtering without changing the raw draft', () => {
    const instance = editor({ assignee: 'raw-assignee', reviewers: ['raw-reviewer'] });
    instance.normalizedAssignments = { review: { assignee: 'Assignee', reviewers: ['NewServerRole'] } };
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Label Assignee')).toBeInTheDocument();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
    fireEvent.mouseDown(selectFor('Assignee role').querySelector('.ant-select-selector')!);
    fireEvent.click(screen.getAllByTitle('Label NewServerRole').at(-1)!);
    expect(instance.updateSelectedNode).toHaveBeenCalledWith({ assignee: 'NewServerRole', reviewers: undefined });
    expect(instance.selectedNode?.data.assignee).toBe('raw-assignee');
  });
  it('shows all server input options and retains multiple current assignments', () => {
    render(<NodeBasicFields editor={editor({ allowedRoles: ['InputA', 'Historic'] }, 'human_input')} />);
    expect(screen.getByTitle('Historic')).toBeInTheDocument();
    fireEvent.mouseDown(selectFor('Approve/Input role').querySelector('.ant-select-selector')!);
    expect(screen.getByTitle('Label InputB')).toBeInTheDocument();
  });
  it('preserves invalid assignments during metadata failure and exposes retry', () => {
    auth.roleCatalog = null; auth.roleCatalogError = 'Catalog unavailable';
    const instance = editor({ assignee: 'Historic', reviewers: 'invalid scalar' });
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Historic')).toBeInTheDocument();
    expect(screen.getByText('"invalid scalar"')).toBeInTheDocument();
    expect(selectFor('Assignee role')).toHaveClass('ant-select-disabled');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(auth.reloadRoleCatalog).toHaveBeenCalledOnce();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
  });
});
});

describe('NodeLinkedResources.test', () => {
function createEditor(
  refs: Partial<Record<'skillRefs' | 'subagentRefs' | 'mcpRefs', unknown>> = {},
): UseFlowEditorResult {
  return {
    selectedNode: {
      id: 'ai-1',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: {
        nodeKind: 'ai',
        skillRefs: [],
        subagentRefs: [],
        mcpRefs: [],
        ...refs,
      },
    },
    selectedNodeKind: 'ai',
    isReadOnly: false,
    skillOptions: [],
    subagentOptions: [],
    mcpServerOptions: [{ value: 'github', label: 'github · STDIO' }],
    skillsCatalog: [],
    subagentsCatalog: [],
    mcpServersCatalog: [{ canonical: 'github', description: 'Repository context', enabled: true }],
    updateSelectedNode: vi.fn(),
  } as unknown as UseFlowEditorResult;
}

describe('NodeLinkedResources', () => {
  it('shows configured MCP servers as AI node mcp_refs options', async () => {
    render(<NodeLinkedResources editor={createEditor()} />);

    const block = screen.getByText('MCP refs').closest('.linked-block');
    expect(block).not.toBeNull();
    fireEvent.mouseDown(within(block as HTMLElement).getByRole('combobox'));

    expect(await screen.findByText('github · STDIO')).toBeInTheDocument();
  });

  it('allows a project MCP ref that is absent from the global options', async () => {
    const editor = createEditor();
    const user = userEvent.setup();
    render(<NodeLinkedResources editor={editor} />);

    const block = screen.getByText('MCP refs').closest('.linked-block');
    expect(block).not.toBeNull();
    const input = within(block as HTMLElement).getByRole('combobox');
    await user.click(input);
    await user.type(input, 'qwe');

    expect(screen.getByRole('option', { name: 'qwe' })).toBeInTheDocument();
    await user.click(screen.getByRole('option', { name: 'qwe' }));
    expect(editor.updateSelectedNode).toHaveBeenCalledWith({ mcpRefs: ['qwe'] });
  });

  it.each([
    ['skillRefs', 'Linked skills'],
    ['subagentRefs', 'Linked subagents'],
    ['mcpRefs', 'MCP refs'],
  ])('keeps valid %s editable and protects malformed YAML from replacement', (field, title) => {
    const view = (refs: unknown[]) => <NodeLinkedResources editor={createEditor({ [field]: refs })} />;
    const { rerender } = render(view([null, '', 'github']));
    const block = within(screen.getByText(title).closest('.linked-block') as HTMLElement);

    expect(block.getByRole('combobox')).toBeEnabled();
    expect(block.getAllByRole('listitem')).toHaveLength(1);
    expect(block.getByRole('listitem')).toHaveTextContent('github');

    rerender(view([123, 'github', false, ['nested'], { name: 'other' }]));
    expect(block.getByRole('combobox')).toBeDisabled();
    expect(block.getByText(/Fix this list in YAML/)).toBeInTheDocument();
    expect(block.getByRole('listitem')).toHaveTextContent('github');
    expect(screen.getAllByRole('combobox').filter(input => !input.hasAttribute('disabled'))).toHaveLength(2);

    rerender(view([null, '']));
    expect(block.getByRole('combobox')).toBeEnabled();
    expect(block.queryByRole('listitem')).not.toBeInTheDocument();
    expect(block.queryByText(/Fix this list in YAML/)).not.toBeInTheDocument();
  });

  it.each(['', false, 0, 'github'])('shows empty resource lists for scalar refs (%j)', scalar => {
    const editor = createEditor({ skillRefs: scalar, subagentRefs: scalar, mcpRefs: scalar });
    render(<NodeLinkedResources editor={editor} />);

    expect(screen.getAllByRole('combobox')).toHaveLength(3);
    expect(screen.queryByText('Repository context')).not.toBeInTheDocument();
  });
});
});

describe('NodeRetryPolicy.test', () => {
describe('buildRetryErrorOptions', () => {
  it('uses backend retryable codes and keeps selected unknown codes', () => {
    expect(buildRetryErrorOptions(['ACP_TIMEOUT'], ['ACP_REQUEST_FAILED'])).toEqual([
      { value: 'ACP_TIMEOUT', label: 'Acp Timeout' },
      { value: 'ACP_REQUEST_FAILED', label: 'Unknown error' },
    ]);
  });
});
});

describe('NodeTransitions.test', () => {
const commandHandler = { name: 'on_clarify', transition: 'end-1', maxLoopCount: null, sessionPolicy: '' };
const commandRework = { transition: 'end-1', maxLoopCount: 2, keepChanges: true, sessionPolicy: 'resume_previous_session' };

type NodeData = Record<string, unknown>;

function createEditor(
  selectedNodeKind: string,
  data: NodeData,
): UseFlowEditorResult {
  return {
    selectedNode: {
      id: 'node-1',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: { id: 'node-1', nodeKind: selectedNodeKind, ...data },
    },
    selectedNodeKind,
    isReadOnly: false,
    nodeIdOptions: [
      { value: 'end-1', label: 'end-1' },
      { value: 'ai-2', label: 'ai-2' },
    ],
    nodes: [
      { id: 'node-1', data: { nodeKind: selectedNodeKind } },
      { id: 'end-1', data: { nodeKind: 'terminal' } },
      { id: 'ai-2', data: { nodeKind: 'ai' } },
    ],
    updateSelectedNode: vi.fn(),
    removeSelectedNodeListItem: vi.fn(),
  } as unknown as UseFlowEditorResult;
}

function handlerRow(): HTMLElement {
  const row = screen.getByDisplayValue('on_clarify').closest('.context-row');
  if (!row) {
    throw new Error('custom handler row not rendered');
  }
  return row as HTMLElement;
}

function pickSelectOption(control: HTMLElement, optionTitle: string): void {
  fireEvent.mouseDown(control.querySelector('.ant-select-selector')!);
  fireEvent.click(screen.getAllByTitle(optionTitle).at(-1)!);
}

it('offers GitLab CI for an external gate', () => {
  render(<NodeTransitions editor={createEditor('external_gate', {})} />);
  fireEvent.mouseDown(screen.getByText('Adapter type').closest('.transition-block')!.querySelector('.ant-select-selector')!);
  expect(screen.getByText('GitLab CI', { selector: '.ant-select-item-option-content' })).toBeInTheDocument();
});

describe('NodeTransitions command custom handlers', () => {
  it('shows a server-side custom handler of a command node next to on_success', () => {
    render(<NodeTransitions editor={createEditor('command', { onSuccess: 'end-1', customHandlers: [commandHandler] })} />);

    expect(screen.getByText('Custom handlers')).toBeInTheDocument();
    expect(screen.getByDisplayValue('on_clarify')).toBeInTheDocument();
    expect(within(handlerRow()).getByText('end-1')).toBeInTheDocument();
    expect(screen.getByText('on_success')).toBeInTheDocument();
  });

  it('allows changing the transition of a command custom handler', () => {
    const editor = createEditor('command', { onSuccess: 'end-1', customHandlers: [commandHandler] });
    render(<NodeTransitions editor={editor} />);

    pickSelectOption(handlerRow(), 'ai-2');

    expect(editor.updateSelectedNode).toHaveBeenCalledWith({
      customHandlers: [{ ...commandHandler, transition: 'ai-2' }],
    });
  });

  it('allows removing a command custom handler', () => {
    const editor = createEditor('command', { onSuccess: 'end-1', customHandlers: [commandHandler] });
    render(<NodeTransitions editor={editor} />);

    fireEvent.click(handlerRow().querySelector('.artifact-delete-btn')!);

    expect(editor.removeSelectedNodeListItem).toHaveBeenCalledWith('customHandlers', 0);
  });
});

describe('NodeTransitions command on_rework', () => {
  const renderCommandRework = (): { editor: UseFlowEditorResult; block: HTMLElement } => {
    const editor = createEditor('command', { onSuccess: 'end-1', onRework: commandRework });
    render(<NodeTransitions editor={editor} />);
    return { editor, block: screen.getByText('on_rework').closest('.transition-block') as HTMLElement };
  };

  it('shows the on_rework block with validator-required fields', () => {
    const { block } = renderCommandRework();

    expect(block).not.toBeNull();
    expect(within(block).getByText('end-1')).toBeInTheDocument();
    expect(within(block).getByText('true')).toBeInTheDocument();
    expect(within(block).getByText('resume_previous_session')).toBeInTheDocument();
  });

  it('allows changing the on_rework transition', () => {
    const { editor, block } = renderCommandRework();

    pickSelectOption(block, 'ai-2');

    expect(editor.updateSelectedNode).toHaveBeenCalledWith({
      onRework: { ...commandRework, transition: 'ai-2' },
    });
  });
});

describe('NodeTransitions gate custom handlers', () => {
  it('shows a server-side custom handler of a human_approval node without an add button', () => {
    render(<NodeTransitions editor={createEditor(
      'human_approval',
      { onApprove: 'end-1', customHandlers: [commandHandler] },
    )} />);

    expect(screen.getByText('Custom handlers')).toBeInTheDocument();
    expect(screen.getByDisplayValue('on_clarify')).toBeInTheDocument();
    expect(screen.queryByText('Add handler')).not.toBeInTheDocument();
    expect(handlerRow().querySelector('.artifact-delete-btn')).not.toBeNull();
  });

  it('allows changing the transition of a gate custom handler to restore a removed edge', () => {
    const editor = createEditor(
      'human_approval',
      { onApprove: 'end-1', customHandlers: [commandHandler] },
    );
    render(<NodeTransitions editor={editor} />);

    pickSelectOption(handlerRow(), 'ai-2');

    expect(editor.updateSelectedNode).toHaveBeenCalledWith({
      customHandlers: [{ ...commandHandler, transition: 'ai-2' }],
    });
  });

  it('renders no custom handlers section for a gate without handlers', () => {
    render(<NodeTransitions editor={createEditor(
      'human_input',
      { onSubmit: 'end-1', customHandlers: [] },
    )} />);

    expect(screen.queryByText('Custom handlers')).not.toBeInTheDocument();
  });
});
});
