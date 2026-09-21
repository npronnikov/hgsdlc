import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
import { FlowVersionPanel } from './FlowMetaPanel';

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
