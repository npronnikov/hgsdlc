import { useCallback, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import type * as Monaco from 'monaco-editor';
import type { CodeSelectionContext } from '../model/types';
import { matchesRevision } from '../model/selectionContext';
import './inlineCodeThreads.css';

/** React content anchored to an exact revision and selection in a Monaco side. */
export interface InlineCodeThread {
  id: string;
  context: CodeSelectionContext;
  content: ReactNode;
}

type Editor = Monaco.editor.IStandaloneCodeEditor;
interface ThreadZone {
  thread: InlineCodeThread;
  editor: Editor;
  id: string;
  zone: Monaco.editor.IViewZone;
  contentNode: HTMLDivElement;
  observer?: ResizeObserver;
  accessibilityContainer?: HTMLElement;
  showOriginalContext?: boolean;
}

function sameAnchor(first: CodeSelectionContext, second: CodeSelectionContext): boolean {
  return matchesRevision(first, second) && first.diffSide === second.diffSide && first.selectedText === second.selectedText
    && first.range.startLineNumber === second.range.startLineNumber && first.range.startColumn === second.range.startColumn
    && first.range.endLineNumber === second.range.endLineNumber && first.range.endColumn === second.range.endColumn;
}

/** Owns Monaco resources; portals retain the providers of the calling viewer. */
export function useInlineCodeThreads(
  threads: InlineCodeThread[] | undefined,
  enabled: boolean,
  editors: React.MutableRefObject<Partial<Record<'BASE' | 'HEAD', Editor>>>,
  matchesModel: (context: CodeSelectionContext, side: 'BASE' | 'HEAD', editor: Editor) => boolean,
  placement: (context: CodeSelectionContext, editor: Editor) => { editor: Editor; afterLineNumber: number; showOriginalContext?: boolean } | null,
) {
  const live = useRef({ threads, enabled, matchesModel, placement });
  live.current = { threads, enabled, matchesModel, placement };
  const accessibilityContainers = useRef(new Map<HTMLElement, { original: string | null; count: number }>());
  const zonesRef = useRef<ThreadZone[]>([]);
  const [zones, setZones] = useState<ThreadZone[]>([]);
  const releaseAccessibility = useCallback((entry: ThreadZone) => {
    const container = entry.accessibilityContainer;
    if (!container) return;
    const saved = accessibilityContainers.current.get(container);
    if (!saved || --saved.count > 0) return;
    if (saved.original === null) container.removeAttribute('aria-hidden');
    else container.setAttribute('aria-hidden', saved.original);
    accessibilityContainers.current.delete(container);
  }, []);
  const removeZones = useCallback((removePortals = true) => {
    const previous = zonesRef.current;
    zonesRef.current = [];
    if (removePortals && previous.length) setZones([]);
    for (const entry of previous) {
      entry.observer?.disconnect();
      releaseAccessibility(entry);
      try { entry.editor.changeViewZones(accessor => accessor.removeZone(entry.id)); }
      catch { /* The wrapper may already have disposed this editor. */ }
    }
  }, [releaseAccessibility]);
  const refreshThreads = useCallback((force = false) => {
    const previous = zonesRef.current;
    const next: ThreadZone[] = [];
    if (live.current.enabled) for (const thread of live.current.threads ?? []) {
      const side = thread.context.diffSide;
      const sourceEditor = editors.current[side];
      if (!sourceEditor || !live.current.matchesModel(thread.context, side, sourceEditor)) continue;
      const target = live.current.placement(thread.context, sourceEditor);
      if (!target?.editor.changeViewZones) continue;
      const { editor, afterLineNumber } = target;
      const existing = !force && previous.find(entry => entry.thread.id === thread.id && entry.editor === editor
        && sameAnchor(entry.thread.context, thread.context));
      if (existing) {
        existing.thread = thread;
        existing.showOriginalContext = target.showOriginalContext;
        if (existing.zone.afterLineNumber !== afterLineNumber) {
          existing.zone.afterLineNumber = afterLineNumber;
          try { editor.changeViewZones(accessor => accessor.layoutZone(existing.id)); }
          catch { /* The replaced editor will be refreshed on its model event. */ }
        }
        next.push(existing);
        continue;
      }
      const domNode = document.createElement('div');
      domNode.className = 'code-inline-thread-zone';
      const contentNode = document.createElement('div');
      contentNode.className = 'code-inline-thread-content';
      domNode.appendChild(contentNode);
      const zone: Monaco.editor.IViewZone = {
        afterLineNumber,
        heightInPx: 80,
        domNode,
        suppressMouseDown: false,
        showInHiddenAreas: true,
        ordinal: 10000,
      };
      try {
        let id = '';
        editor.changeViewZones(accessor => { id = accessor.addZone(zone); });
        // Monaco marks every view-zone container aria-hidden, including custom
        // form controls. Expose it only while our interactive threads are mounted.
        const accessibilityContainer = domNode.closest<HTMLElement>('.view-zones') ?? undefined;
        if (accessibilityContainer) {
          const saved = accessibilityContainers.current.get(accessibilityContainer)
            ?? { original: accessibilityContainer.getAttribute('aria-hidden'), count: 0 };
          saved.count += 1;
          accessibilityContainers.current.set(accessibilityContainer, saved);
          accessibilityContainer.removeAttribute('aria-hidden');
        }
        next.push({ thread, editor, id, zone, contentNode, accessibilityContainer, showOriginalContext: target.showOriginalContext });
      } catch { /* The model can be replaced while Monaco lays out. */ }
    }
    for (const entry of previous) if (!next.includes(entry)) {
      entry.observer?.disconnect();
      releaseAccessibility(entry);
      try { entry.editor.changeViewZones(accessor => accessor.removeZone(entry.id)); }
      catch { /* A replaced editor no longer owns the zone. */ }
    }
    zonesRef.current = next;
    if (previous.length || next.length) setZones(next);
  }, [editors, releaseAccessibility]);
  useLayoutEffect(() => {
    let frame: number | undefined;
    const centerCollapsedGroups = () => {
      frame = undefined;
      const groups = new Map<Editor, Map<number, ThreadZone[]>>();
      for (const entry of zonesRef.current) {
        const byLine = groups.get(entry.editor) ?? new Map<number, ThreadZone[]>();
        const group = byLine.get(entry.zone.afterLineNumber) ?? [];
        group.push(entry);
        byLine.set(entry.zone.afterLineNumber, group);
        groups.set(entry.editor, byLine);
      }
      for (const [editor, byLine] of groups) for (const [line, entries] of byLine) {
        let offset = 0;
        const collapsed = entries.some(entry => entry.contentNode.querySelector('[data-code-thread-collapsed="true"]'));
        const lineCount = editor.getModel()?.getLineCount?.();
        if (collapsed && lineCount !== undefined && line < lineCount
          && entries.every(entry => entry.zone.domNode.getClientRects().length > 0)) {
          // The diff editor can add alignment whitespace after our zones. Move
          // the whole group together so stacked threads never overlap. Both
          // measurements use viewport coordinates: Monaco rebases DOM offsets
          // in long files, so offsetTop cannot be compared with model positions.
          const next = editor.getScrolledVisiblePosition({ lineNumber: line + 1, column: 1 });
          const editorTop = editor.getDomNode()?.getBoundingClientRect().top;
          const bottom = Math.max(...entries.map(entry => entry.zone.domNode.getBoundingClientRect().bottom));
          if (next && editorTop !== undefined) offset = Math.max(0, (editorTop + next.top - bottom) / 2);
        }
        for (const entry of entries) entry.contentNode.style.transform = offset ? `translateY(${offset}px)` : '';
      }
    };
    const scheduleCenter = () => {
      if (frame !== undefined) cancelAnimationFrame(frame);
      frame = requestAnimationFrame(() => { frame = requestAnimationFrame(centerCollapsedGroups); });
    };
    const layoutContent = () => {
      for (const entry of zonesRef.current) {
        const layout = entry.editor.getLayoutInfo?.();
        if (layout) {
          // View zones span the longest code line, not the visible viewport.
          // Leave room for the scrollbar and the zone's 12px side padding.
          entry.contentNode.style.width = `${Math.max(0, layout.contentWidth - layout.verticalScrollbarWidth - 24)}px`;
          entry.contentNode.style.left = `${entry.editor.getScrollLeft()}px`;
        }
      }
      scheduleCenter();
    };
    const listeners = [...new Set(zones.map(entry => entry.editor))]
      .flatMap(editor => [editor.onDidChangeViewZones?.(scheduleCenter), editor.onDidScrollChange?.(layoutContent),
        editor.onDidLayoutChange?.(layoutContent)]);
    layoutContent();
    for (const entry of zones) {
      const resize = () => {
        if (!zonesRef.current.includes(entry)) return;
        const height = Math.max(40, Math.ceil(entry.contentNode.getBoundingClientRect().height) + 16);
        if (height === entry.zone.heightInPx) { scheduleCenter(); return; }
        entry.zone.heightInPx = height;
        try { entry.editor.changeViewZones(accessor => accessor.layoutZone(entry.id)); }
        catch { /* A disposed model no longer needs layout. */ }
        scheduleCenter();
      };
      entry.observer = new ResizeObserver(resize);
      entry.observer.observe(entry.contentNode);
      resize();
    }
    scheduleCenter();
    return () => {
      if (frame !== undefined) cancelAnimationFrame(frame);
      listeners.forEach(listener => listener?.dispose());
      for (const entry of zones) entry.observer?.disconnect();
    };
  }, [zones]);
  useLayoutEffect(() => () => removeZones(false), [removeZones]);
  return {
    refreshThreads,
    removeThreadZones: removeZones,
    threadPortals: zones.flatMap(entry => {
      // Zone resources update in an effect, but controlled inputs must receive
      // current parent props in this commit or React restores stale input values.
      const thread = threads?.find(item => item.id === entry.thread.id && sameAnchor(item.context, entry.thread.context));
      if (!enabled || !thread) return [];
      return [createPortal(<div onContextMenu={event => event.stopPropagation()}
        onMouseDown={event => event.stopPropagation()} onPointerDown={event => event.stopPropagation()}>
        {entry.showOriginalContext && <figure className="code-inline-original-context"
          aria-label={`BASE · ${thread.context.range.startLineNumber}–${thread.context.range.endLineNumber}`}>
          <figcaption>BASE · {thread.context.range.startLineNumber}–{thread.context.range.endLineNumber}</figcaption>
          <pre><code>{thread.context.selectedText}</code></pre>
        </figure>}
        {thread.content}
      </div>, entry.contentNode, thread.id)];
    }),
  };
}
