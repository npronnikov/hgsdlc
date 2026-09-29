import { fireEvent, render, screen, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import { NodeTransitions } from './NodeTransitions';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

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
