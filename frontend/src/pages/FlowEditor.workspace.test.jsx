import { fireEvent, render, screen } from '@testing-library/react';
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
    flowMeta: { scope: 'organization', canonicalName: 'my-flow@1.1', flowId: 'my-flow' },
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
    flowVersionLabel: 'draft',
    validationErrors: [],
    monacoTheme: 'vs',
    canEditCurrentDraft: true,
    canDeleteDraft: false,
    canManageCatalog: true,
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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/flows/my-flow']}>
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

  it('synchronizes outline selection and exposes Graph/YAML views', () => {
    const editor = createEditorState();
    useFlowEditorMock.mockReturnValue(editor);
    renderPage();

    expect(screen.getByRole('button', { name: 'Select node approve' })).toHaveAttribute('aria-current', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Select node analyze' }));
    expect(editor.setSelectedNodeId).toHaveBeenCalledWith('analyze');
    expect(editor.setContextMenu).toHaveBeenCalledWith(null);

    fireEvent.click(screen.getByRole('tab', { name: 'YAML' }));
    expect(editor.setShowYaml).toHaveBeenCalledWith(true);
  });

  it('uses Views to hide and restore the library panel', async () => {
    useFlowEditorMock.mockReturnValue(createEditorState());
    renderPage();

    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Views/i }));
    fireEvent.click(await screen.findByText('Library'));
    expect(screen.queryByRole('button', { name: 'Add AI Executor' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /Views/i }));
    fireEvent.click(await screen.findByText('Library'));
    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeInTheDocument();
  });

  it('disables node library actions when the flow is readonly', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({ isReadOnly: true }));
    renderPage();

    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeDisabled();
  });

  it('exposes the center editor as a named region instead of nesting main landmarks', () => {
    useFlowEditorMock.mockReturnValue(createEditorState());
    renderPage();

    expect(screen.getByRole('region', { name: 'Flow canvas workspace' })).toBeInTheDocument();
  });
});
