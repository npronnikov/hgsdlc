/**
 * Срез 3/3 useBenchmarkLab: «verdict + line comments».
 *
 *   - reviewPanelOpen / submittingVerdict / reviewComment state
 *   - submitVerdict: POST /benchmark/runs/:id/verdict (через api.submitVerdict, idempotencyHeader)
 *   - lineComments state + sync с selectedRun.line_comments_json
 *   - contextMenuState + close + window-listener (click/scroll/Esc)
 *   - decorations эффекта монако для line-comments в Results editors (A/B)
 *   - registerEditor / onResultEditorMount (контекстное меню + onMouseDown dispose)
 *   - openLineCommentDraft / saveLineCommentDraft / removeLineComment / focusLineComment
 *
 * Принимает «примитивы» от useBenchmarkLabState (selectedRun/setSelectedRun/setRuns/...),
 * берёт ровно то, что нужно для verdict-флоу. Чисто action/state-слой для verdict/комментариев.
 *
 * Сетевые вызовы делегированы в api/benchmarkLabApi.ts (R5).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  type AnyRecord,
  type LabBenchRun,
  type LabCommentGroup,
  type LabContextMenuState,
  type LabLineComment,
  type LabLineCommentDraft,
  type LabResultFile,
  type LabSide,
  isCommentForRun,
  parseLineCommentsJson,
  toLineCommentsJson,
} from '../model';
import { submitVerdict as apiSubmitVerdict } from '../api';
import {
  type DecorationIdsRegistry,
  type EditorHandleRegistry,
  type MonacoEditor,
  type MonacoHandleRegistry,
  type MonacoNS,
} from './types';

interface EditorListener {
  dispose: () => void;
}

export interface UseBenchmarkVerdictArgs {
  selectedRun: LabBenchRun | null;
  setSelectedRun: React.Dispatch<React.SetStateAction<LabBenchRun | null>>;
  setRuns: React.Dispatch<React.SetStateAction<LabBenchRun[]>>;
  // centerTab switcher — focusLineComment прыгает в results
  setCenterTab: React.Dispatch<React.SetStateAction<'graph' | 'results' | 'edit-a' | 'edit-b'>>;
  setResultsSelectedFilePath: React.Dispatch<React.SetStateAction<string | null>>;
  resultsSelectedFilePath: string | null;
  selectedResultFile: (LabResultFile & { __different: boolean }) | null;
  // refs
  editorRefs: EditorHandleRegistry;
  monacoRefs: MonacoHandleRegistry;
  decorationIdsRef: DecorationIdsRegistry;
  selectedFilePathRef: React.MutableRefObject<string | null>;
  runStatusRef: React.MutableRefObject<string>;
  // derived from compositor
  runIdBySide: { A: string | null; B: string | null };
  canEditReview: boolean;
}

export interface UseBenchmarkVerdictResult {
  // review state
  reviewPanelOpen: boolean;
  setReviewPanelOpen: (value: boolean) => void;
  submittingVerdict: boolean;
  reviewComment: string;
  setReviewComment: (value: string) => void;
  // line comments
  lineComments: LabLineComment[];
  setLineComments: React.Dispatch<React.SetStateAction<LabLineComment[]>>;
  lineCommentDraft: LabLineCommentDraft | null;
  setLineCommentDraft: React.Dispatch<React.SetStateAction<LabLineCommentDraft | null>>;
  commentGroups: LabCommentGroup[];
  // actions
  submitVerdict: (verdict: string) => Promise<void>;
  openLineCommentDraft: (side: LabSide, line: number, path: string) => void;
  saveLineCommentDraft: () => void;
  removeLineComment: (comment: LabLineComment) => void;
  focusLineComment: (comment: LabLineComment, attempt?: number) => void;
  // context menu
  contextMenuState: LabContextMenuState;
  setContextMenuState: React.Dispatch<React.SetStateAction<LabContextMenuState>>;
  closeContextMenu: () => void;
  // editor mount
  registerEditor: (side: LabSide, editor: MonacoEditor | null, monaco: MonacoNS | null) => void;
  onResultEditorMount: (
    side: LabSide,
  ) => (editor: MonacoEditor, monaco: MonacoNS) => void;
}

export function useBenchmarkVerdict(args: UseBenchmarkVerdictArgs): UseBenchmarkVerdictResult {
  const { t } = useTranslation();
  const {
    selectedRun,
    setSelectedRun,
    setRuns,
    setCenterTab,
    setResultsSelectedFilePath,
    resultsSelectedFilePath,
    selectedResultFile,
    editorRefs,
    monacoRefs,
    decorationIdsRef,
    selectedFilePathRef,
    runStatusRef,
    runIdBySide,
    canEditReview,
  } = args;

  const [reviewPanelOpen, setReviewPanelOpen] = useState(false);
  const [submittingVerdict, setSubmittingVerdict] = useState(false);
  const [reviewComment, setReviewComment] = useState('');
  const [lineComments, setLineComments] = useState<LabLineComment[]>([]);
  const [lineCommentDraft, setLineCommentDraft] = useState<LabLineCommentDraft | null>(null);
  const [contextMenuState, setContextMenuState] = useState<LabContextMenuState>({
    open: false, x: 0, y: 0, side: null, line: null, path: null,
  });

  // Listeners disposed on unmount: holds { dispose } returned by monaco editor.
  const contextMenuListenerRef = useRef<{ A: EditorListener | null; B: EditorListener | null }>({
    A: null, B: null,
  });
  const mouseDownListenerRef = useRef<{ A: EditorListener | null; B: EditorListener | null }>({
    A: null, B: null,
  });

  // ───────── Sync from selectedRun ─────────

  useEffect(() => {
    setReviewComment(String(selectedRun?.review_comment || ''));
    setLineComments(parseLineCommentsJson(selectedRun?.line_comments_json));
    setContextMenuState((prev) => (prev.open ? { ...prev, open: false } : prev));
    setLineCommentDraft(null);
  }, [selectedRun?.id, selectedRun?.status, selectedRun?.review_comment, selectedRun?.line_comments_json]);

  // ───────── Submit verdict ─────────

  const submitVerdict = useCallback(
    async (verdict: string): Promise<void> => {
      if (!selectedRun?.id) return;
      setSubmittingVerdict(true);
      try {
        const data = await apiSubmitVerdict(selectedRun.id, {
          verdict,
          review_comment: reviewComment.trim() || null,
          line_comments_json: toLineCommentsJson(lineComments),
          decision_scores_json: selectedRun.decision_scores_json ?? null,
        });
        setSelectedRun(data);
        setRuns((prev) => prev.map((item) => (item.id === data.id ? data : item)));
        message.success(t('benchmark.toastVerdictSaved'));
      } catch (err) {
        message.errorFrom(err as Error, t('benchmark.toastVerdictFailed'));
      } finally {
        setSubmittingVerdict(false);
      }
    },
    [selectedRun, reviewComment, lineComments, setSelectedRun, setRuns, t],
  );

  // ───────── Context menu ─────────

  const closeContextMenu = useCallback(() => {
    setContextMenuState((prev) => (prev.open ? { ...prev, open: false } : prev));
  }, []);

  useEffect(() => {
    if (!canEditReview) closeContextMenu();
  }, [canEditReview, closeContextMenu]);

  useEffect(() => {
    closeContextMenu();
  }, [resultsSelectedFilePath, closeContextMenu]);

  useEffect(() => {
    if (!contextMenuState.open) return undefined;
    const onClick = () => closeContextMenu();
    const onEsc = (event: KeyboardEvent) => {
      if (event.key === 'Escape') closeContextMenu();
    };
    window.addEventListener('click', onClick);
    window.addEventListener('scroll', onClick, true);
    window.addEventListener('keydown', onEsc);
    return () => {
      window.removeEventListener('click', onClick);
      window.removeEventListener('scroll', onClick, true);
      window.removeEventListener('keydown', onEsc);
    };
  }, [contextMenuState.open, closeContextMenu]);

  // Apply decorations for line comments in Results editors.
  useEffect(() => {
    (['A', 'B'] as LabSide[]).forEach((side) => {
      const editor = editorRefs.current[side];
      const monaco = monacoRefs.current[side];
      if (!editor || !monaco) return;
      const path = selectedResultFile?.path;
      const runRef = runIdBySide[side] || null;
      const relevant = path
        ? lineComments.filter(
          (item) => item.path === path
            && item.side === side
            && isCommentForRun(item.run_id, runRef, selectedRun?.id),
        )
        : [];
      const RangeCtor = (monaco as { Range?: { new (...args: number[]): unknown } }).Range;
      if (!RangeCtor) return;
      const decorations = relevant.map((comment) => ({
        range: new RangeCtor(comment.line, 1, comment.line, 1),
        options: {
          isWholeLine: true,
          glyphMarginClassName: 'benchmark-line-comment-glyph',
          className: 'benchmark-line-comment-line',
          glyphMarginHoverMessage: [{ value: comment.text }],
        },
      }));
      const deltaDecorations = (editor as {
        deltaDecorations?: (oldIds: unknown[], newDecorations: unknown[]) => unknown[];
      }).deltaDecorations;
      if (!deltaDecorations) return;
      const current = decorationIdsRef.current[side] || [];
      decorationIdsRef.current[side] = deltaDecorations(current, decorations);
    });
  }, [lineComments, selectedResultFile?.path, runIdBySide, selectedRun?.id, editorRefs, monacoRefs, decorationIdsRef]);

  // Dispose context-menu/mouse listeners on unmount.
  useEffect(
    () => () => {
      (['A', 'B'] as LabSide[]).forEach((side) => {
        contextMenuListenerRef.current[side]?.dispose();
        mouseDownListenerRef.current[side]?.dispose();
      });
    },
    [],
  );

  // ───────── Editor mount / registerEditor ─────────

  const registerEditor = useCallback(
    (side: LabSide, editor: MonacoEditor | null, monaco: MonacoNS | null): void => {
      editorRefs.current[side] = editor;
      monacoRefs.current[side] = monaco;
    },
    [editorRefs, monacoRefs],
  );

  const onResultEditorMount = useCallback(
    (side: LabSide) => (editor: MonacoEditor, monaco: MonacoNS): void => {
      registerEditor(side, editor, monaco);
      // Configure monaco theme via dynamic import to keep hook ui-agnostic.
      // The actual theme application happens in LabWorkbenchTab via configureMonacoThemes;
      // here we only register context menu + mouse handlers.
      if (contextMenuListenerRef.current[side]) {
        contextMenuListenerRef.current[side]?.dispose();
      }
      if (mouseDownListenerRef.current[side]) {
        mouseDownListenerRef.current[side]?.dispose();
      }
      const onContextMenu = (editor as {
        onContextMenu?: (cb: (event: AnyRecord) => void) => EditorListener;
      }).onContextMenu;
      const onMouseDown = (editor as {
        onMouseDown?: (cb: () => void) => EditorListener;
      }).onMouseDown;
      if (onContextMenu) {
        contextMenuListenerRef.current[side] = onContextMenu((event) => {
          if (runStatusRef.current !== 'WAITING_COMPARISON') {
            return;
          }
          const getPosition = (editor as { getPosition?: () => { lineNumber: number } }).getPosition;
          const position =
            (event?.target?.position as { lineNumber: number } | undefined) || getPosition?.call(editor);
          if (!position) return;
          const browserEvent = event?.event?.browserEvent as
            | { preventDefault?: () => void; clientX?: number; clientY?: number }
            | undefined;
          browserEvent?.preventDefault?.();
          const path = selectedFilePathRef.current;
          if (!path) return;
          setContextMenuState({
            open: true,
            x: Number(browserEvent?.clientX || 0),
            y: Number(browserEvent?.clientY || 0),
            side,
            line: position.lineNumber,
            path,
          });
        });
      }
      if (onMouseDown) {
        mouseDownListenerRef.current[side] = onMouseDown(() => {
          closeContextMenu();
        });
      }
    },
    [registerEditor, closeContextMenu, runStatusRef, selectedFilePathRef],
  );

  // ───────── Line comment actions ─────────

  const openLineCommentDraft = useCallback(
    (side: LabSide, line: number, path: string): void => {
      const runRef = runIdBySide[side] || null;
      const existing = lineComments.find(
        (item) => item.path === path
          && item.side === side
          && item.line === line
          && isCommentForRun(item.run_id, runRef, selectedRun?.id),
      );
      setLineCommentDraft({
        id: existing?.id || null,
        benchmark_run_id: selectedRun?.id || null,
        run_id: runRef,
        path,
        side,
        line,
        text: existing?.text || '',
      });
    },
    [lineComments, runIdBySide, selectedRun?.id],
  );

  const saveLineCommentDraft = useCallback((): void => {
    if (!lineCommentDraft || !canEditReview) return;
    const text = String(lineCommentDraft.text || '').trim();
    const keyMatch = (item: LabLineComment): boolean => (
      item.benchmark_run_id === lineCommentDraft.benchmark_run_id
      && item.run_id === lineCommentDraft.run_id
      && item.path === lineCommentDraft.path
      && item.side === lineCommentDraft.side
      && item.line === lineCommentDraft.line
    );
    setLineComments((prev) => {
      const idx = prev.findIndex(keyMatch);
      if (!text) {
        if (idx === -1) return prev;
        const next = [...prev];
        next.splice(idx, 1);
        return next;
      }
      const prevItem = idx >= 0 ? prev[idx] : null;
      const nextItem: LabLineComment = {
        id: prevItem?.id
          ?? `${lineCommentDraft.benchmark_run_id || selectedRun?.id}:${lineCommentDraft.run_id || lineCommentDraft.side}:${lineCommentDraft.path}:${lineCommentDraft.line}`,
        benchmark_run_id: lineCommentDraft.benchmark_run_id || selectedRun?.id || null,
        run_id: lineCommentDraft.run_id || null,
        path: lineCommentDraft.path,
        side: lineCommentDraft.side,
        line: lineCommentDraft.line,
        text,
        created_at: prevItem?.created_at || new Date().toISOString(),
      };
      if (idx >= 0) {
        const next = [...prev];
        next[idx] = nextItem;
        return next;
      }
      return [...prev, nextItem];
    });
    setLineCommentDraft(null);
  }, [lineCommentDraft, canEditReview, selectedRun?.id]);

  const removeLineComment = useCallback(
    (comment: LabLineComment): void => {
      if (!canEditReview) return;
      setLineComments((prev) => prev.filter((item) => !(
        item.benchmark_run_id === comment.benchmark_run_id
        && item.run_id === comment.run_id
        && item.path === comment.path
        && item.side === comment.side
        && item.line === comment.line
      )));
    },
    [canEditReview],
  );

  const focusLineComment = useCallback(
    (comment: LabLineComment, attempt = 0): void => {
      if (selectedFilePathRef.current !== comment.path) {
        setCenterTab('results');
        setResultsSelectedFilePath(comment.path);
      }
      const editor = editorRefs.current[comment.side];
      if (!editor) {
        if (attempt < 8) {
          setTimeout(() => focusLineComment(comment, attempt + 1), 80);
        }
        return;
      }
      const reveal = (editor as {
        revealLineInCenter?: (line: number) => void;
        setPosition?: (pos: { lineNumber: number; column: number }) => void;
        focus?: () => void;
      });
      reveal.revealLineInCenter?.(comment.line);
      reveal.setPosition?.({ lineNumber: comment.line, column: 1 });
      reveal.focus?.();
    },
    [selectedFilePathRef, setCenterTab, setResultsSelectedFilePath, editorRefs],
  );

  const commentGroups = useMemo<LabCommentGroup[]>(() => {
    const sorted = [...lineComments].sort((a, b) => {
      if ((a.run_id || '') !== (b.run_id || '')) return (a.run_id || '').localeCompare(b.run_id || '');
      if (a.path !== b.path) return a.path.localeCompare(b.path);
      if (a.side !== b.side) return a.side.localeCompare(b.side);
      return a.line - b.line;
    });
    const groups = new Map<string, LabCommentGroup>();
    sorted.forEach((item) => {
      const sideRunId = item.side === 'A' ? runIdBySide.A : runIdBySide.B;
      const runRef =
        isCommentForRun(item.run_id, sideRunId, selectedRun?.id) && item.run_id
          ? item.run_id
          : sideRunId || item.run_id || 'unknown';
      const key = `${runRef}::${item.path}::${item.side}`;
      if (!groups.has(key)) {
        groups.set(key, { key, side: item.side, path: item.path, runRef, comments: [] });
      }
      groups.get(key)?.comments.push(item);
    });
    return Array.from(groups.values()).sort((a, b) => a.key.localeCompare(b.key));
  }, [lineComments, runIdBySide, selectedRun?.id]);

  return {
    reviewPanelOpen,
    setReviewPanelOpen,
    submittingVerdict,
    reviewComment,
    setReviewComment,
    lineComments,
    setLineComments,
    lineCommentDraft,
    setLineCommentDraft,
    commentGroups,
    submitVerdict,
    openLineCommentDraft,
    saveLineCommentDraft,
    removeLineComment,
    focusLineComment,
    contextMenuState,
    setContextMenuState,
    closeContextMenu,
    registerEditor,
    onResultEditorMount,
  };
}
