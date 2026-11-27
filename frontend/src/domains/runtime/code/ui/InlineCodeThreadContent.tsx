import { createContext, useContext, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import type * as Monaco from 'monaco-editor';
import { selectionPath } from '../model/selectionContext';
import type { FileSelectionContext } from '../model/types';

const ThreadNavigation = createContext<(() => void) | null>(null);

export function useInlineCodeThreadNavigation() {
  return useContext(ThreadNavigation);
}

/** Keeps transient highlighting separate from the editor's selection and review markers. */
export function InlineCodeThreadContent({ context, sourceEditor, targetEditor, afterLineNumber, showOriginalContext, outdated, anchorRange, children }: {
  context: FileSelectionContext;
  sourceEditor: Monaco.editor.IStandaloneCodeEditor;
  targetEditor: Monaco.editor.IStandaloneCodeEditor;
  afterLineNumber: number;
  showOriginalContext?: boolean;
  outdated?: boolean;
  anchorRange?: FileSelectionContext['range'];
  children: (originalContext: ReactNode) => ReactNode;
}) {
  const [hovered, setHovered] = useState(false);
  const [focused, setFocused] = useState(false);
  const [flashing, setFlashing] = useState(false);
  const flashTimer = useRef<ReturnType<typeof setTimeout>>();
  const originalSnippet = useRef<HTMLPreElement>(null);
  const pointerFocus = useRef(false);
  const active = hovered || focused || flashing;

  useLayoutEffect(() => {
    if (!active || outdated) return;
    const model = sourceEditor.getModel();
    if (!model || model.isDisposed() || model.getValueInRange(context.range) !== context.selectedText) return;
    const ids = sourceEditor.deltaDecorations([], [{
      range: context.range,
      options: {
        inlineClassName: `code-thread-range-highlight${flashing ? ' is-flashing' : ''}`,
        stickiness: 1, // NeverGrowsWhenTypingAtEdges
      },
    }]);
    return () => {
      if (!model.isDisposed()) model.deltaDecorations(ids, []);
    };
  }, [active, flashing, context, sourceEditor, outdated]);

  useLayoutEffect(() => {
    const listener = targetEditor.onDidChangeHiddenAreas?.(() => {
      if (afterLineNumber > 1 && targetEditor.getBottomForLineNumber(afterLineNumber)
        === targetEditor.getBottomForLineNumber(afterLineNumber - 1)) {
        setHovered(false);
        setFocused(false);
        pointerFocus.current = false;
        setFlashing(false);
        clearTimeout(flashTimer.current);
      }
    });
    return () => { listener?.dispose(); clearTimeout(flashTimer.current); };
  }, [targetEditor, afterLineNumber]);

  const revealCode = () => {
    if (showOriginalContext || outdated) {
      // Reveal the saved snippet inside its discussion card, including when the
      // user has collapsed the original context.
      targetEditor.revealLineInCenter(afterLineNumber);
      const details = originalSnippet.current?.closest('details');
      if (details) details.open = true;
      originalSnippet.current?.focus({ preventScroll: true });
    } else {
      const range = anchorRange ?? context.range;
      sourceEditor.setPosition({ lineNumber: range.startLineNumber, column: range.startColumn });
      sourceEditor.revealRangeInCenter(range);
      sourceEditor.focus();
    }
    clearTimeout(flashTimer.current);
    setFlashing(true);
    flashTimer.current = setTimeout(() => setFlashing(false), 1200);
  };

  return <ThreadNavigation.Provider value={revealCode}>
    <div data-code-thread-highlight={active ? flashing ? 'flash' : 'active' : undefined}
      onMouseEnter={() => setHovered(true)} onMouseLeave={() => setHovered(false)}
      onPointerDownCapture={() => { pointerFocus.current = true; setFocused(false); }}
      onFocusCapture={event => setFocused(!pointerFocus.current && event.target.matches(':focus-visible'))}
      onKeyDownCapture={event => {
        if (!event.altKey && !event.ctrlKey && !event.metaKey && !['Shift', 'Control', 'Alt', 'Meta'].includes(event.key)) {
          pointerFocus.current = false;
          setFocused(true);
        }
      }}
      onBlurCapture={event => {
        if (!(event.relatedTarget instanceof Node) || !event.currentTarget.contains(event.relatedTarget)) {
          pointerFocus.current = false;
          setFocused(false);
        }
      }}
      onContextMenu={event => event.stopPropagation()}
      onMouseDown={event => event.stopPropagation()} onPointerDown={event => event.stopPropagation()}>
      {children((showOriginalContext || outdated) ? <figure className="code-inline-original-context"
        aria-label={`${context.contextType === 'RUN_ARTIFACT' ? selectionPath(context) : context.diffSide} · ${context.range.startLineNumber}–${context.range.endLineNumber}`}>
        <figcaption>{context.contextType === 'RUN_ARTIFACT' ? selectionPath(context) : context.diffSide} · {context.range.startLineNumber}–{context.range.endLineNumber}</figcaption>
        <pre ref={originalSnippet} tabIndex={-1}><code>{context.selectedText}</code></pre>
      </figure> : null)}
    </div>
  </ThreadNavigation.Provider>;
}
