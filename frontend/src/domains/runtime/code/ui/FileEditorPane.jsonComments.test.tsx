import { useEffect, useRef } from 'react';
import { act, fireEvent, render as renderComponent, screen, within } from '@testing-library/react';
import type { ReactElement, ReactNode } from 'react';
import { ThemeModeProvider } from '@shared/theme/ThemeContext';
import { describe, expect, it, vi } from 'vitest';
import FileEditorPane from './FileEditorPane';
import type { FileEditorPaneProps } from './FileEditorPane';
import type { FileSelectionContext } from '../model/types';

vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));

// Keep the pane, questionnaire and discussion components real; replace Monaco's DOM API.
const editorSelection = vi.hoisted(() => ({ empty: false }));

vi.mock('@monaco-editor/react', () => ({
  default: function Editor({ value, onChange, onMount, options }: {
    value: string;
    onChange?: (value: string) => void;
    onMount: (editor: unknown) => void;
    options: { readOnly: boolean };
  }) {
    const host = useRef<HTMLDivElement>(null);
    const text = useRef(value);
    text.current = value;
    const mount = useRef(onMount);
    useEffect(() => {
      const zones = new Map<string, HTMLElement>();
      mount.current({
        getModel: () => ({
          isDisposed: () => false,
          validateRange: (range: unknown) => range,
          getValueInRange: () => text.current.slice(0, 3),
        }),
        getSelection: () => ({
          startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4,
          isEmpty: () => editorSelection.empty,
        }),
        onDidBlurEditorText: () => ({ dispose() {} }),
        setSelection() {}, revealRangeInCenter() {}, focus() {},
        changeViewZones: (callback: (accessor: unknown) => void) => callback({
          addZone: ({ domNode }: { domNode: HTMLElement }) => {
            const id = String(zones.size);
            zones.set(id, domNode);
            host.current?.appendChild(domNode);
            return id;
          },
          removeZone: (id: string) => { zones.get(id)?.remove(); zones.delete(id); },
          layoutZone() {},
        }),
      });
    }, []);
    return <div>
      <textarea aria-label="JSON source" value={value} readOnly={options.readOnly}
        onChange={event => onChange?.(event.target.value)} />
      <div ref={host} />
    </div>;
  },
}));

const path = '.hgsdlc/nodes/input/attempt-1/questions.json';
const content = JSON.stringify({ kind: 'human-form', title: 'Questions', fields: [] });
const artifactContext = { workspace_path: path, content_sha256: 'a'.repeat(64) };
const selection: FileSelectionContext = {
  contextType: 'RUN_ARTIFACT', sourceKey: 'gate:input', artifactContext,
  diffSide: 'HEAD', selectedText: '{"k',
  range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
};
const props: FileEditorPaneProps = {
  selectedPath: path, viewMode: 'file', diffMode: 'side-by-side', onDiffModeChange() {},
  editMode: 'buffered', forms: true, dataSource: {} as FileEditorPaneProps['dataSource'],
  viewData: { content, isForm: true, language: 'json', artifact_context: artifactContext, sourceKey: 'gate:input' },
  contextMenuLabel: 'Add review comment',
};
const render = (ui: ReactElement) => renderComponent(ui, { wrapper: ThemeModeProvider });

describe('questionnaire JSON discussions', () => {
  it.each(['buffered', 'readonly'] as const)('shows file discussions in the %s form and opens JSON without losing edits', editMode => {
    const onEdit = vi.fn();
    const onSave = vi.fn();
    const edited = content.replace('Questions', 'Answered questions');
    const threads = [
      { id: 'current', context: selection, retainOnChange: true, content: <p>Current discussion</p> },
      { id: 'outdated', context: { ...selection,
        artifactContext: { ...artifactContext, content_sha256: 'b'.repeat(64) } },
      retainOnChange: true, content: <p>Earlier discussion</p> },
      { id: 'another-file', context: { ...selection,
        artifactContext: { ...artifactContext, workspace_path: '.hgsdlc/nodes/other/attempt-1/questions.json' } },
      content: <p>Another file discussion</p> },
      { id: 'another-gate', context: { ...selection, sourceKey: 'gate:other' }, content: <p>Another gate discussion</p> },
    ];
    render(<FileEditorPane {...props} editMode={editMode} inlineThreads={threads}
      isDirty editedContent={edited} onEdit={onEdit} onSave={onSave} />);
    const toolbar = screen.getByTitle(path).parentElement!.parentElement!;
    expect(within(toolbar).getByRole('radio', { name: 'Form' })).toBeChecked();
    expect(within(toolbar).getByRole('radio', { name: 'JSON' })).toBeInTheDocument();
    expect(screen.getByText('Comments: 2')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Show in JSON' }));
    expect(screen.getByRole('radio', { name: 'JSON' })).toBeChecked();
    expect(screen.getByRole('textbox', { name: 'JSON source' })).toHaveValue(editMode === 'readonly' ? content : edited);
    expect(screen.getByText('Current discussion')).toBeInTheDocument();
    expect(screen.getByText('Earlier discussion')).toBeInTheDocument();
    expect(screen.queryByText('Another file discussion')).not.toBeInTheDocument();
    expect(screen.queryByText('Another gate discussion')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Show in JSON' })).not.toBeInTheDocument();
    expect(onEdit).not.toHaveBeenCalled();
    expect(onSave).not.toHaveBeenCalled();
  });

  it('keeps whole-file rework available for dirty Source while selection comments remain disabled', () => {
    const onContext = vi.fn();
    render(<FileEditorPane {...props} forms={false} isDirty editedContent="draft"
      contextMenu={onContext} fullFileContextMenuLabel="Request rework" />);
    editorSelection.empty = true;
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'JSON source' }));
    editorSelection.empty = false;
    fireEvent.click(screen.getByRole('button', { name: 'Request rework' }));
    expect(onContext).toHaveBeenCalledWith(expect.objectContaining({ path, selectedText: '' }));
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'JSON source' }));
    expect(screen.queryByRole('button', { name: 'Add review comment' })).not.toBeInTheDocument();
  });

  it('shows saved readonly Source while preserving the draft for restored edit permission', () => {
    const onVisibleDiffContext = vi.fn();
    const { rerender } = render(<FileEditorPane {...props} forms={false} isDirty editedContent="draft"
      onVisibleDiffContext={onVisibleDiffContext} />);
    rerender(<FileEditorPane {...props} forms={false} editMode="readonly" isDirty editedContent="draft"
      onVisibleDiffContext={onVisibleDiffContext} />);
    expect(screen.getByRole('textbox', { name: 'JSON source' })).toHaveValue(content);
    expect(onVisibleDiffContext).toHaveBeenLastCalledWith(expect.objectContaining({ modifiedContent: content }));
    rerender(<FileEditorPane {...props} forms={false} isDirty editedContent="draft" />);
    expect(screen.getByRole('textbox', { name: 'JSON source' })).toHaveValue('draft');
  });

  it('updates the form notice when a discussion arrives and hides it for a different file', () => {
    const { rerender } = render(<FileEditorPane {...props} />);
    expect(screen.queryByRole('button', { name: 'Show in JSON' })).not.toBeInTheDocument();
    const threads = [{ id: 'new', context: selection, retainOnChange: true, content: <p>New discussion</p> }];
    rerender(<FileEditorPane {...props} inlineThreads={threads} />);
    expect(screen.getByText('Comments: 1')).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: 'Form' })).toBeChecked();
    const otherPath = '.hgsdlc/nodes/input/attempt-1/other.json';
    rerender(<FileEditorPane {...props} inlineThreads={threads} selectedPath={otherPath}
      viewData={{ ...props.viewData, artifact_context: { ...artifactContext, workspace_path: otherPath } }} />);
    expect(screen.queryByRole('button', { name: 'Show in JSON' })).not.toBeInTheDocument();
  });

  it.each(['buffered', 'readonly'] as const)('creates a comment from saved %s JSON and exposes its visible Source', editMode => {
    const onComment = vi.fn();
    const onVisibleDiffContext = vi.fn();
    render(<FileEditorPane {...props} editMode={editMode} contextMenu={onComment} onVisibleDiffContext={onVisibleDiffContext} />);
    expect(onVisibleDiffContext).toHaveBeenLastCalledWith(null);
    fireEvent.click(screen.getByRole('radio', { name: 'JSON' }));
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'JSON source' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add review comment' }));
    expect(onComment).toHaveBeenCalledWith(expect.objectContaining({ path, selectionContext: selection }));
    expect(onVisibleDiffContext).toHaveBeenLastCalledWith(expect.objectContaining({
      artifactContext, modifiedContent: content, visibleSides: ['HEAD'],
    }));
    fireEvent.click(screen.getByRole('radio', { name: 'Form' }));
    expect(onVisibleDiffContext).toHaveBeenLastCalledWith(null);
  });

  it('keeps saved discussions and replies after a local JSON edit while disabling new roots', () => {
    const onComment = vi.fn();
    const onEdit = vi.fn();
    const onSave = vi.fn();
    const thread = { id: 'saved', context: selection, retainOnChange: true,
      content: ({ outdated, originalContext }: { outdated: boolean; originalContext: ReactNode }) => <>
        <p>Saved reply</p>{outdated && <span>Saved context is outdated</span>}{originalContext}
      </> };
    const { rerender } = render(<FileEditorPane {...props} contextMenu={onComment} onEdit={onEdit}
      onSave={onSave} inlineThreads={[thread]} />);
    fireEvent.click(screen.getByRole('radio', { name: 'JSON' }));
    expect(screen.getByText('Saved reply')).toBeInTheDocument();
    const edited = ` ${content.replace('Questions', 'Updated questions')}`;
    fireEvent.change(screen.getByRole('textbox', { name: 'JSON source' }), { target: { value: edited } });
    expect(onEdit).toHaveBeenCalledWith(edited);
    rerender(<FileEditorPane {...props} contextMenu={onComment} onEdit={onEdit} onSave={onSave}
      inlineThreads={[thread]} isDirty editedContent={edited} />);
    expect(screen.getByRole('textbox', { name: 'JSON source' })).toHaveValue(edited);
    expect(screen.getByText('Saved reply')).toBeInTheDocument();
    expect(screen.getByText('Saved context is outdated')).toBeInTheDocument();
    expect(screen.getByText('{"k', { selector: 'code' })).toBeInTheDocument();
    expect(screen.queryByRole('note')).not.toBeInTheDocument();
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'JSON source' }));
    expect(screen.queryByRole('button', { name: 'Add review comment' })).not.toBeInTheDocument();
    expect(onComment).not.toHaveBeenCalled();
    expect(onSave).not.toHaveBeenCalled();
  });

  it('opens JSON when navigating to a saved discussion without overriding later manual mode changes', () => {
    const { rerender } = render(<FileEditorPane {...props} jumpTo={selection} />);
    expect(screen.getByRole('radio', { name: 'JSON' })).toBeChecked();
    fireEvent.click(screen.getByRole('radio', { name: 'Form' }));
    act(() => rerender(<FileEditorPane {...props} jumpTo={selection} />));
    expect(screen.getByRole('radio', { name: 'Form' })).toBeChecked();
    rerender(<FileEditorPane {...props} jumpTo={{ ...selection }} />);
    expect(screen.getByRole('radio', { name: 'JSON' })).toBeChecked();
  });

  it('opens project questionnaire discussions in JSON Source', () => {
    const codeSelection: FileSelectionContext = { repositoryAlias: 'project', filePath: 'questions.json',
      baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40), diffSide: 'HEAD',
      range: selection.range, selectedText: selection.selectedText };
    render(<FileEditorPane {...props} selectedPath="project/questions.json" jumpTo={codeSelection}
      viewData={{ content, isForm: true, repository_alias: 'project', file_path: 'questions.json',
        base_sha: codeSelection.baseSha, head_sha: codeSelection.headSha }} />);
    expect(screen.getByRole('radio', { name: 'JSON' })).toBeChecked();
  });

  it('validates shared JSON edits before allowing the questionnaire view', () => {
    const onEdit = vi.fn();
    const { rerender } = render(<FileEditorPane {...props} onEdit={onEdit} />);
    fireEvent.click(screen.getByRole('radio', { name: 'JSON' }));
    const editor = screen.getByRole('textbox', { name: 'JSON source' });
    fireEvent.change(editor, { target: { value: '{ invalid' } });
    rerender(<FileEditorPane {...props} onEdit={onEdit} isDirty editedContent="{ invalid" />);
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: 'Form' }));
    expect(screen.getByRole('radio', { name: 'JSON' })).toBeChecked();
    fireEvent.change(editor, { target: { value: content } });
    rerender(<FileEditorPane {...props} onEdit={onEdit} isDirty editedContent={content} />);
    fireEvent.blur(editor);
    expect(screen.queryByText(/invalid json/i)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: 'Form' }));
    expect(screen.getByRole('radio', { name: 'Form' })).toBeChecked();
  });

  it('clears JSON validation errors when the enclosing gate reverts the draft', () => {
    const onEdit = vi.fn();
    const { rerender } = render(<FileEditorPane {...props} onEdit={onEdit} />);
    fireEvent.click(screen.getByRole('radio', { name: 'JSON' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'JSON source' }), { target: { value: '{ invalid' } });
    rerender(<FileEditorPane {...props} onEdit={onEdit} isDirty editedContent="{ invalid" />);
    fireEvent.blur(screen.getByRole('textbox', { name: 'JSON source' }));
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    rerender(<FileEditorPane {...props} onEdit={onEdit} />);
    expect(screen.queryByText(/invalid json/i)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: 'Form' }));
    expect(screen.getByRole('radio', { name: 'Form' })).toBeChecked();
  });
});
