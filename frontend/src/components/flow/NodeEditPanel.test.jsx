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
    mcpServerOptions: [],
    mcpServersCatalog: [],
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
  it('opens General and assigns general, context, instruction, and runtime sections', () => {
    render(<NodeEditPanel editor={createEditor()} />);

    expect(screen.getByRole('tab', { name: 'Context' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'General' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tab', { name: 'Instruction' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Runtime' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Analyze request' })).toBeInTheDocument();
    const heading = screen.getByRole('heading', { name: 'Analyze request' }).closest('.node-inspector-heading');
    expect(within(heading).getByText('analyze')).toBeInTheDocument();
    expect(within(heading).getByText('AI Executor')).toBeInTheDocument();

    const content = screen.getByTestId('node-inspector-tab-content');
    expect(content).toHaveAttribute('role', 'tabpanel');
    expect(content).toHaveAttribute('aria-label', 'General node settings');
    expect(content).toHaveAttribute('data-active-tab', 'general');
    expect(screen.getByText('Execution context').closest('[data-inspector-tab-section="context"]')).not.toBeNull();
    expect(screen.getByText('Expected outputs').closest('[data-inspector-tab-section="context"]')).not.toBeNull();
    expect(screen.getByTitle('Instruction for the AI node.').closest('[data-inspector-tab-section="instruction"]')).not.toBeNull();
    expect(screen.getByTitle('Unique node identifier within the flow.').closest('[data-inspector-tab-section="general"]')).not.toBeNull();

    fireEvent.click(screen.getByRole('tab', { name: 'Runtime' }));
    expect(within(content).getByText('Model (optional)')).toBeInTheDocument();
    expect(within(content).getByText('Linked skills')).toBeInTheDocument();
    expect(within(content).getByText('Linked subagents')).toBeInTheDocument();
  });

  it('shows configured MCP servers as AI node mcp_refs options', async () => {
    const editor = createEditor();
    editor.mcpServerOptions = [{ value: 'github', label: 'github · STDIO' }];
    editor.mcpServersCatalog = [{ canonical: 'github', description: 'Repository context' }];
    render(<NodeEditPanel editor={editor} />);

    fireEvent.click(screen.getByRole('tab', { name: 'Runtime' }));
    const block = screen.getByText('MCP refs').closest('.linked-block');
    fireEvent.mouseDown(within(block).getByRole('combobox'));

    expect(await screen.findByText('github · STDIO')).toBeInTheDocument();
  });

  it('keeps fields mounted while switching and resets to General for another node', async () => {
    const { rerender } = render(<NodeEditPanel editor={createEditor()} />);

    fireEvent.click(screen.getByRole('tab', { name: 'Instruction' }));
    expect(screen.getByTestId('node-inspector-tab-content')).toHaveAttribute('data-active-tab', 'instruction');
    expect(screen.getByTitle('Instruction for the AI node.')).toBeInTheDocument();

    const nextEditor = createEditor(createNode('review'));
    rerender(<NodeEditPanel editor={nextEditor} />);

    await waitFor(() => {
      expect(screen.getByRole('tab', { name: 'General' })).toHaveAttribute('aria-selected', 'true');
    });
    expect(within(screen.getByTestId('node-inspector-tab-content')).getByTitle('Instruction for the AI node.')).toBeInTheDocument();
  });

  it('marks node instruction textareas as the inspector fill editor', () => {
    render(<NodeEditPanel editor={createEditor()} />);

    fireEvent.click(screen.getByRole('tab', { name: 'Instruction' }));

    expect(screen.getByTitle('Instruction for the AI node.')).toHaveClass('node-inspector-instruction-editor');
    expect(screen.getByTitle('Instruction for the AI node.').closest('.node-inspector-instruction-field')).not.toBeNull();
  });

  it('explains when a node type has no runtime settings', () => {
    const terminalNode = createNode('complete');
    terminalNode.data.nodeKind = 'terminal';
    terminalNode.data.type = 'terminal';
    const editor = createEditor(terminalNode);
    editor.selectedNodeKind = 'terminal';

    render(<NodeEditPanel editor={editor} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Runtime' }));

    expect(screen.getByText('No runtime settings for this node type.')).toBeInTheDocument();
  });

  it('configures dynamic ai success and rework routes only through dynamic handlers', () => {
    const dynamicNode = createNode('route-work');
    dynamicNode.data.routingType = 'dynamic';
    dynamicNode.data.onSuccess = 'complete';
    dynamicNode.data.onRework = {
      transition: 'revise',
      maxLoopCount: 2,
      keepChanges: true,
      sessionPolicy: 'resume_previous_session',
    };

    render(<NodeEditPanel editor={createEditor(dynamicNode)} />);

    expect(screen.queryByTitle('Transition node when route=on_success.')).not.toBeInTheDocument();
    expect(screen.queryByTitle('Transition node when route=on_rework.')).not.toBeInTheDocument();
    expect(screen.getByDisplayValue('on_success')).toBeInTheDocument();
    expect(screen.getByDisplayValue('on_rework')).toBeInTheDocument();
    expect(screen.queryByText('System handler name is not allowed for dynamic routes.')).not.toBeInTheDocument();
  });

  it('does not synthesize dynamic ai success and rework routes when yaml omits them', () => {
    const dynamicNode = createNode('route-work');
    dynamicNode.data.routingType = 'dynamic';

    render(<NodeEditPanel editor={createEditor(dynamicNode)} />);

    expect(screen.queryByDisplayValue('on_success')).not.toBeInTheDocument();
    expect(screen.queryByDisplayValue('on_rework')).not.toBeInTheDocument();
  });

  it('lets human input gates exclude auto-managed context artifacts from editable input', () => {
    const gateNode = createNode('answer-questions');
    gateNode.data.nodeKind = 'human_input';
    gateNode.data.type = 'human_input';
    gateNode.data.title = 'Answer questions';
    gateNode.data.instruction = 'Open questions.md';
    gateNode.data.executionContext = [
      {
        type: 'artifact_ref',
        required: true,
        scope: 'run',
        transfer_mode: 'by_ref',
        node_id: 'ai-clarifying-questions',
        path: 'questions.md',
        modifiable: true,
      },
    ];
    const updateSelectedNodeList = vi.fn();
    const removeSelectedNodeListItem = vi.fn();
    const editor = {
      ...createEditor(gateNode),
      selectedNodeKind: 'human_input',
      nodes: [createNode('ai-clarifying-questions'), gateNode],
      nodeIdOptions: [{ value: 'ai-clarifying-questions', label: 'ai-clarifying-questions' }],
      updateSelectedNodeList,
      removeSelectedNodeListItem,
    };

    const { rerender } = render(<NodeEditPanel editor={editor} />);

    expect(screen.getByDisplayValue('questions.md')).toBeInTheDocument();
    const removeButton = screen.getByTitle('Exclude this artifact from editable human input.');
    expect(removeButton).not.toBeDisabled();
    fireEvent.click(removeButton);

    expect(updateSelectedNodeList).toHaveBeenCalledWith('executionContext', 0, {
      required: false,
      modifiable: false,
    });
    expect(removeSelectedNodeListItem).not.toHaveBeenCalled();

    gateNode.data.executionContext = [
      {
        ...gateNode.data.executionContext[0],
        required: false,
        modifiable: false,
      },
    ];
    rerender(<NodeEditPanel editor={editor} />);

    expect(screen.queryByDisplayValue('questions.md')).not.toBeInTheDocument();
  });
});
