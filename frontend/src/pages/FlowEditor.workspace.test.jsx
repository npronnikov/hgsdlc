import { fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import FlowEditor from './FlowEditor.jsx';

vi.mock('reactflow', () => ({
  ReactFlow: ({ children }) => <div data-testid="react-flow">{children}</div>,
  Background: () => null,
  Controls: () => null,
  Handle: () => null,
  Position: { Top: 'top', Bottom: 'bottom', Left: 'left', Right: 'right' },
}));
vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));
vi.mock('@monaco-editor/react', () => ({
  default: () => <div data-testid="monaco-editor" />,
}));
vi.mock('../hooks/useFullscreen.js', () => ({
  useFullscreen: () => [false, vi.fn()],
}));
vi.mock('../utils/monacoTheme.js', () => ({
  configureMonacoThemes: vi.fn(),
}));

const useFlowEditorMock = vi.fn();
vi.mock('../hooks/useFlowEditor.js', () => ({
  useFlowEditor: (...args) => useFlowEditorMock(...args),
}));

const FLOW_NODES = [
  {
    id: 'analyze',
    position: { x: 0, y: 0 },
    data: { id: 'analyze', title: 'Analyze request', nodeKind: 'ai' },
  },
  {
    id: 'approve',
    position: { x: 200, y: 0 },
    data: { id: 'approve', title: 'Approve result', nodeKind: 'human_approval' },
  },
];

function createEditorState(overrides = {}) {
  return {
    flowMeta: { scope: 'organization', canonicalName: 'my-flow@1.1', flowId: 'my-flow', title: 'My flow' },
    nodes: FLOW_NODES,
    edges: [],
    onNodesChange: vi.fn(),
    showYaml: false,
    setShowYaml: vi.fn(),
    rawFlowYaml: '',
    selectedNode: null,
    selectedNodeId: 'approve',
    setSelectedNodeId: vi.fn(),
    isReadOnly: false,
    isEditing: true,
    setIsEditing: vi.fn(),
    flowWrapperRef: { current: null },
    flowInstance: null,
    setFlowInstance: vi.fn(),
    contextMenu: null,
    setContextMenu: vi.fn(),
    pendingConnection: null,
    setPendingConnection: vi.fn(),
    routeOptions: [],
    setRouteOptions: vi.fn(),
    routeChoice: null,
    setRouteChoice: vi.fn(),
    publishDialogOpen: false,
    setPublishDialogOpen: vi.fn(),
    publishVariant: 'minor',
    setPublishVariant: vi.fn(),
    publishLabel: 'Publish version -> 1.1',
    releaseLabel: 'Breaking update (major) -> 2.0',
    flowVersionLabel: '1.1',
    validationErrors: [],
    monacoTheme: 'vs',
    canEditCurrentDraft: true,
    canDeleteDraft: false,
    canManageCatalog: true,
    flowVersion: '1.1',
    versionOptions: [
      { value: '1.0', label: 'v1.0 · Published', status: 'published', flowId: 'my-flow' },
      { value: '1.1', label: 'v1.1 · Draft', status: 'draft', flowId: 'my-flow' },
    ],
    handleVersionSelect: vi.fn(),
    nextDraftVersion: '1.1',
    currentStatus: 'draft',
    getRouteOptions: vi.fn(() => []),
    applyConnection: vi.fn(),
    removeConnection: vi.fn(),
    addNode: vi.fn(),
    removeNodeById: vi.fn(),
    saveFlow: vi.fn(),
    openPublishDialog: vi.fn(),
    deleteCurrentDraft: vi.fn(),
    confirmPublish: vi.fn(),
    startDraftFromPublished: vi.fn(),
    beginEditDraft: vi.fn(),
    importFlowYaml: vi.fn(),
    buildFlowYaml: vi.fn(() => 'id: my-flow'),
    ...overrides,
  };
}

function renderPage(path = '/flows/my-flow') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/flows/:flowId" element={<FlowEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('FlowEditor workspace', () => {
  beforeEach(() => {
    useFlowEditorMock.mockReset();
  });

  it('shows create-mode context in the command bar', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({
      flowMeta: {
        scope: 'organization',
        canonicalName: '',
        flowId: '',
        title: '',
      },
      flowVersionLabel: 'new',
    }));

    renderPage('/flows/create');

    expect(screen.getByText('New flow')).toBeInTheDocument();
    expect(screen.getByText('Create mode')).toBeInTheDocument();
    expect(screen.getByText('Unsaved draft')).toBeInTheDocument();
  });

  it('opens flow settings first in create mode', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({
      flowMeta: {
        scope: 'organization',
        canonicalName: '',
        flowId: '',
        title: '',
      },
    }));

    renderPage('/flows/create');

    expect(screen.getByLabelText('Flow ID')).toBeInTheDocument();
  });

  it('shows flow identity, version, and editing state in edit mode', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({
      isEditing: true,
      flowVersion: '1.1',
      flowVersionLabel: 'draft',
    }));

    renderPage();

    expect(screen.getByText('My flow')).toBeInTheDocument();
    expect(screen.getAllByText('my-flow@1.1').length).toBeGreaterThan(0);
    expect(screen.getByText('Editing draft')).toBeInTheDocument();
  });

  it('synchronizes outline selection and exposes Graph/YAML views', () => {
    const editor = createEditorState();
    useFlowEditorMock.mockReturnValue(editor);
    renderPage();

    fireEvent.click(screen.getByRole('tab', { name: /Outline/i }));
    expect(screen.getByRole('button', { name: 'Select node approve' })).toHaveAttribute('aria-current', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Select node analyze' }));
    expect(editor.setSelectedNodeId).toHaveBeenCalledWith('analyze');
    expect(editor.setContextMenu).toHaveBeenCalledWith(null);

    fireEvent.click(screen.getByRole('tab', { name: 'YAML' }));
    expect(editor.setShowYaml).toHaveBeenCalledWith(true);
  });

  it('uses Views to hide and restore the unified Flow panel', async () => {
    useFlowEditorMock.mockReturnValue(createEditorState());
    renderPage();

    expect(screen.getByRole('button', { name: /Hide flow panel/i })).toBeInTheDocument();
    expect(screen.getByText('Version settings')).toBeInTheDocument();
    expect(screen.getByText('Flow settings')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Hide outline panel/i })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: /Node library/i }));
    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Hide flow panel/i }));
    expect(screen.queryByRole('button', { name: 'Add AI Executor' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Views/i }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Flow/i }));
    expect(screen.getByText('Version settings')).toBeInTheDocument();
  });

  it('shows validation as a collapsible Problems tool window below the editor', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({ validationErrors: [] }));
    renderPage();

    const problems = screen.getByRole('region', { name: 'Problems' });
    expect(within(problems).getByText('0 problems')).toBeInTheDocument();
    expect(within(problems).queryByText('No validation errors found.')).not.toBeInTheDocument();

    fireEvent.click(within(problems).getByRole('button', { name: 'Expand Problems' }));
    expect(within(problems).getByText('No validation errors found.')).toBeInTheDocument();
  });

  it('preserves every validation message in expanded Problems', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({
      validationErrors: ['Start node is missing', 'Failure node must be terminal'],
    }));
    renderPage();

    const problems = screen.getByRole('region', { name: 'Problems' });
    expect(within(problems).getByText('2 problems')).toBeInTheDocument();
    fireEvent.click(within(problems).getByRole('button', { name: 'Expand Problems' }));
    expect(within(problems).getByText('Start node is missing')).toBeInTheDocument();
    expect(within(problems).getByText('Failure node must be terminal')).toBeInTheDocument();
  });

  it('disables node library actions when the flow is readonly', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({ isReadOnly: true }));
    renderPage();

    fireEvent.click(screen.getByRole('tab', { name: /Node library/i }));
    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeDisabled();
  });

  it('uses one left panel with single-open flow, version, outline, and node library accordions', () => {
    const handleVersionSelect = vi.fn();
    useFlowEditorMock.mockReturnValue(createEditorState({
      flowVersion: '1.1',
      isEditing: false,
      handleVersionSelect,
      versionOptions: [
        { value: '1.0', label: 'v1.0 · Published', status: 'published', flowId: 'my-flow' },
        { value: '1.1', label: 'v1.1 · Draft', status: 'draft', flowId: 'my-flow' },
      ],
    }));
    renderPage();

    expect(screen.getByRole('button', { name: /Hide flow panel/i })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Hide outline panel/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Hide node library panel/i })).not.toBeInTheDocument();

    const flowPanel = screen.getByLabelText('Flow panel');
    expect(within(flowPanel).getByRole('tab', { name: /Flow settings/i })).toBeInTheDocument();
    expect(within(flowPanel).getByRole('tab', { name: /Version settings/i })).toBeInTheDocument();
    expect(within(flowPanel).getByRole('tab', { name: /Outline/i })).toBeInTheDocument();
    expect(within(flowPanel).getByRole('tab', { name: /Node library/i })).toBeInTheDocument();
    expect(within(flowPanel).getByText('2 versions')).toBeInTheDocument();
    expect(within(flowPanel).getByRole('button', { name: 'Select version 1.1' })).toHaveAttribute('aria-current', 'true');
    fireEvent.click(within(flowPanel).getByRole('button', { name: 'Select version 1.0' }));
    expect(handleVersionSelect).toHaveBeenCalledWith('1.0');

    fireEvent.click(within(flowPanel).getByRole('tab', { name: /Flow settings/i }));
    expect(within(flowPanel).getByRole('tab', { name: /Flow settings/i })).toHaveAttribute('aria-expanded', 'true');
    expect(within(flowPanel).getByRole('tab', { name: /Version settings/i })).toHaveAttribute('aria-expanded', 'false');
    expect(within(flowPanel).getByText('Coding agent *')).toBeInTheDocument();

    fireEvent.click(within(flowPanel).getByRole('tab', { name: /Outline/i }));
    expect(within(flowPanel).getByRole('tab', { name: /Flow settings/i })).toHaveAttribute('aria-expanded', 'false');
    expect(within(flowPanel).getByRole('tab', { name: /Outline/i })).toHaveAttribute('aria-expanded', 'true');
    expect(within(flowPanel).getByRole('button', { name: 'Select node approve' })).toBeInTheDocument();

    fireEvent.click(within(flowPanel).getByRole('tab', { name: /Node library/i }));
    expect(within(flowPanel).getByRole('tab', { name: /Outline/i })).toHaveAttribute('aria-expanded', 'false');
    expect(within(flowPanel).getByRole('tab', { name: /Node library/i })).toHaveAttribute('aria-expanded', 'true');
    expect(within(flowPanel).getByRole('button', { name: 'Add AI Executor' })).toBeInTheDocument();
  });

  it('exposes the center editor as a named region instead of nesting main landmarks', () => {
    useFlowEditorMock.mockReturnValue(createEditorState());
    renderPage();

    expect(screen.getByRole('region', { name: 'Flow canvas workspace' })).toBeInTheDocument();
  });
});
