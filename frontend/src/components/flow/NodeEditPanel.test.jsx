import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { NodeEditPanel } from './NodeEditPanel.jsx';

vi.mock('@monaco-editor/react', () => ({
  default: () => <div data-testid="monaco-editor" />,
}));

function createNode(id) {
  return {
    id,
    data: {
      title: 'Analyze request',
      description: 'Analyze the incoming request',
      nodeKind: 'ai',
      type: 'ai',
      instruction: 'Analyze carefully',
      model: '',
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
      retryPolicy: null,
      routingType: 'static',
      customHandlers: [],
      onSuccess: '',
      onRework: { transition: '', maxLoopCount: null },
      skillRefs: [],
      subagentRefs: [],
    },
  };
}

function createEditor(selectedNode = createNode('analyze')) {
  return {
    selectedNode,
    selectedNodeKind: 'ai',
    showExecutionContextEditor: true,
    nodeIdDraft: selectedNode.id,
    setNodeIdDraft: vi.fn(),
    canEditNodeId: true,
    nodes: [selectedNode],
    isReadOnly: false,
    nodeIdOptions: [],
    skillOptions: [],
    skillsCatalog: [],
    subagentOptions: [],
    subagentsCatalog: [],
    monacoTheme: 'vs-dark',
    flowVersion: '',
    versionOptions: [],
    handleVersionSelect: vi.fn(),
    isEditing: true,
    flowMeta: { flowId: '', multirepository: false },
    updateSelectedNode: vi.fn(),
    renameSelectedNodeId: vi.fn(),
    updateSelectedNodeList: vi.fn(),
    addSelectedNodeListItem: vi.fn(),
    removeSelectedNodeListItem: vi.fn(),
  };
}

describe('NodeEditPanel tabs', () => {
  it('opens Config and assigns context, config, and instruction sections', () => {
    render(<NodeEditPanel editor={createEditor()} />);

    expect(screen.getByRole('tab', { name: 'Context' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Config' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tab', { name: 'Instruction' })).toBeInTheDocument();

    const content = screen.getByTestId('node-inspector-tab-content');
    expect(content).toHaveAttribute('data-active-tab', 'config');
    expect(screen.getByText('Execution context').closest('[data-inspector-tab-section="context"]')).not.toBeNull();
    expect(screen.getByText('Expected outputs').closest('[data-inspector-tab-section="context"]')).not.toBeNull();
    expect(screen.getByTitle('Instruction for the AI node.').closest('[data-inspector-tab-section="instruction"]')).not.toBeNull();
    expect(screen.getByTitle('Unique node identifier within the flow.').closest('[data-inspector-tab-section="config"]')).not.toBeNull();
  });

  it('keeps fields mounted while switching and resets to Config for another node', async () => {
    const { rerender } = render(<NodeEditPanel editor={createEditor()} />);

    fireEvent.click(screen.getByRole('tab', { name: 'Instruction' }));
    expect(screen.getByTestId('node-inspector-tab-content')).toHaveAttribute('data-active-tab', 'instruction');
    expect(screen.getByTitle('Instruction for the AI node.')).toBeInTheDocument();

    const nextEditor = createEditor(createNode('review'));
    rerender(<NodeEditPanel editor={nextEditor} />);

    await waitFor(() => {
      expect(screen.getByRole('tab', { name: 'Config' })).toHaveAttribute('aria-selected', 'true');
    });
    expect(within(screen.getByTestId('node-inspector-tab-content')).getByTitle('Instruction for the AI node.')).toBeInTheDocument();
  });
});
