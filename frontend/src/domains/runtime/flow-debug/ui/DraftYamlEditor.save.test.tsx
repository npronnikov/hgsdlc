import { beforeEach, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { DraftYamlEditor } from './DraftYamlEditor';
import { useDraftYaml } from '../hooks/useDraftYaml';

vi.mock('../hooks/useDraftYaml', () => ({ useDraftYaml: vi.fn() }));
vi.mock('@shared/ui/MonacoEditor', () => ({ MonacoEditor: () => <div>yaml editor</div> }));

const save = vi.fn();
const editorProps = { baseFlowId: 'flow-1', draftVersion: { version: '1.1' }, monacoTheme: 'vs', onSaved: vi.fn() };

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(useDraftYaml).mockReturnValue({
    flowData: { flow_yaml: 'a: b' }, yaml: 'a: edited', savedYaml: 'a: b', loading: false,
    saving: false, setYaml: vi.fn(), save,
  });
});

it('shows unsaved changes and enables Save only when YAML differs from the saved version', () => {
  const view = render(<DraftYamlEditor {...editorProps} />);
  const saveButton = screen.getByRole('button', { name: /^save$/i });
  expect(screen.getByRole('status')).toHaveTextContent('Unsaved changes');
  expect(saveButton).toBeEnabled();
  expect(saveButton).toHaveClass('ant-btn-primary');

  vi.mocked(useDraftYaml).mockReturnValue({
    flowData: { flow_yaml: 'a: edited' }, yaml: 'a: edited', savedYaml: 'a: edited', loading: false,
    saving: false, setYaml: vi.fn(), save,
  });
  view.rerender(<DraftYamlEditor {...editorProps} />);
  expect(screen.queryByRole('status')).not.toBeInTheDocument();
  expect(saveButton).toBeDisabled();
});

it('does not refresh compatibility or flow metadata after failed save', async () => {
  save.mockResolvedValue({ success: false });
  render(<DraftYamlEditor {...editorProps} />);
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(save).toHaveBeenCalledOnce());
  expect(editorProps.onSaved).not.toHaveBeenCalled();
});

it('passes the confirmed resource version to compatibility refresh after successful save', async () => {
  save.mockResolvedValue({ success: true, resourceVersion: 7 });
  render(<DraftYamlEditor {...editorProps} />);
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(editorProps.onSaved).toHaveBeenCalledWith(7));
});
