import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/flows/my-flow']}>
      <Routes>
        <Route path="/flows/:flowId" element={<FlowEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('FlowEditor publication actions', () => {
  beforeEach(() => {
    useFlowEditorMock.mockReset();
    useFlowEditorMock.mockReturnValue({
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
    });
  });

  it('does not show Request publication while editing a draft version', () => {
    renderPage();

    expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request publication' })).not.toBeInTheDocument();
  });
});
