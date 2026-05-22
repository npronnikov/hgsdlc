import { fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { NodeLinkedResources } from './NodeLinkedResources';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

function createEditor(): UseFlowEditorResult {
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

  it('does not add an MCP ref that is absent from the filtered options', async () => {
    const editor = createEditor();
    const user = userEvent.setup();
    render(<NodeLinkedResources editor={editor} />);

    const block = screen.getByText('MCP refs').closest('.linked-block');
    expect(block).not.toBeNull();
    const input = within(block as HTMLElement).getByRole('combobox');
    await user.click(input);
    await user.type(input, 'qwe');

    expect(screen.queryByRole('option', { name: 'qwe' })).not.toBeInTheDocument();
    await user.keyboard('{Enter}');
    expect(editor.updateSelectedNode).not.toHaveBeenCalled();
  });
});
