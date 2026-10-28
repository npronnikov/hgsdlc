import { act, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';

import { MonacoEditor } from './MonacoEditor';

const monacoState = vi.hoisted(() => ({
  ready: false,
  resolveReady: undefined as (() => void) | undefined,
}));

vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => new Promise<void>((resolve) => {
    monacoState.resolveReady = resolve;
  }),
  isMonacoReady: () => monacoState.ready,
}));

vi.mock('@monaco-editor/react', () => ({
  default: ({ value }: { value?: string }) => <div data-testid="monaco-editor">{value}</div>,
  DiffEditor: () => <div data-testid="monaco-diff-editor" />,
}));

describe('MonacoEditor', () => {
  it('mounts the editor when Monaco becomes ready after the first render', async () => {
    monacoState.ready = false;
    monacoState.resolveReady = undefined;

    render(<MonacoEditor value="template content" height="90px" />);

    expect(screen.queryByTestId('monaco-editor')).not.toBeInTheDocument();

    await act(async () => {
      monacoState.ready = true;
      monacoState.resolveReady?.();
    });

    expect(screen.getByTestId('monaco-editor')).toHaveTextContent('template content');
  });
});
