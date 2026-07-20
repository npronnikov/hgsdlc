import { describe, it, expect, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router-dom';
import FlowEditor from './FlowEditor.jsx';

vi.mock('reactflow', () => ({
  ReactFlow: ({ children }) => <div>{children}</div>,
  Background: () => null,
  Controls: () => null,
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

function createEditorState(overrides = {}) {
  return {
    flowMeta: { scope: 'organization', canonicalName: 'my-flow@1.1', flowId: 'my-flow' },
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
    draftForMajor: null,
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
    buildFlowYaml: vi.fn(() => ''),
    ...overrides,
  };
}

function renderPage(initialEntry = '/flows/my-flow') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Routes>
        <Route path="/flows/:flowId" element={<FlowEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

function CreateModeTransitionHarness() {
  const navigate = useNavigate();

  return (
    <>
      <FlowEditor />
      <button type="button" onClick={() => navigate('/flows/my-flow', { replace: true })}>
        simulate first save
      </button>
    </>
  );
}

function renderCreateModeTransition() {
  return render(
    <MemoryRouter initialEntries={['/flows/create']}>
      <Routes>
        <Route path="/flows/:flowId" element={<CreateModeTransitionHarness />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('FlowEditor publication actions', () => {
  beforeEach(() => {
    useFlowEditorMock.mockReset();
    useFlowEditorMock.mockReturnValue(createEditorState());
  });

  it('does not show Request publication while editing a draft version', () => {
    renderPage();

    expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request publication' })).not.toBeInTheDocument();
  });

  it('does not show Create new version when a draft already exists', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({
      isEditing: false,
      currentStatus: 'published',
      nextDraftVersion: '1.1',
      draftForMajor: { value: '1.1', status: 'draft', publicationStatus: 'draft' },
    }));

    renderPage();

    expect(screen.queryByRole('button', { name: 'Create new version 1.1' })).not.toBeInTheDocument();
  });

  it('keeps Debug run hidden after first-save navigation from create mode', () => {
    useFlowEditorMock.mockReturnValue(createEditorState({ isEditing: false }));

    renderCreateModeTransition();

    expect(screen.queryByRole('button', { name: /Debug run/i })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'simulate first save' }));

    expect(screen.queryByRole('button', { name: /Debug run/i })).not.toBeInTheDocument();
  });
});
