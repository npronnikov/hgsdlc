import { createContext, useContext, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import type * as Monaco from 'monaco-editor';
import type { CodeSelectionContext } from '../model/types';

const ThreadNavigation = createContext<(() => void) | null>(null);

export function useInlineCodeThreadNavigation() {
  return useContext(ThreadNavigation);
}

/** Keeps transient highlighting separate from the editor's selection and review markers. */
export function InlineCodeThreadContent({ context, sourceEditor, targetEditor, afterLineNumber, showOriginalContext, children }: {
  context: CodeSelectionContext;
  sourceEditor: Monaco.editor.IStandaloneCodeEditor;
  targetEditor: Monaco.editor.IStandaloneCodeEditor;
  afterLineNumber: number;
  showOriginalContext?: boolean;
  children: ReactNode;
}) {
  const [hovered, setHovered] = useState(false);
  const [focused, setFocused] = useState(false);
  const [flashing, setFlashing] = useState(false);
  const flashTimer = useRef<ReturnType<typeof setTimeout>>();
  const originalSnippet = useRef<HTMLPreElement>(null);
  const pointerFocus = useRef(false);
  const active = hovered || focused || flashing;

  useLayoutEffect(() => {
    if (!active) return;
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
  }, [active, flashing, context, sourceEditor]);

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
    if (showOriginalContext) {
      // Monaco renders deleted inline rows itself. Our original snippet retains
      // the exact BASE selection instead of highlighting unrelated HEAD text.
      targetEditor.revealLineInCenter(afterLineNumber);
      originalSnippet.current?.focus({ preventScroll: true });
    } else {
      sourceEditor.setPosition({ lineNumber: context.range.startLineNumber, column: context.range.startColumn });
      sourceEditor.revealRangeInCenter(context.range);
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
      {showOriginalContext && <figure className="code-inline-original-context"
        aria-label={`BASE · ${context.range.startLineNumber}–${context.range.endLineNumber}`}>
        <figcaption>BASE · {context.range.startLineNumber}–{context.range.endLineNumber}</figcaption>
        <pre ref={originalSnippet} tabIndex={-1}><code>{context.selectedText}</code></pre>
      </figure>}
      {children}
    </div>
  </ThreadNavigation.Provider>;
}
