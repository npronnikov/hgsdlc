import { useEffect, useState } from 'react';
import { buildChatContext, fetchConversationContext, previewContext } from '../api';
import { AssistantScreen, buildFlowEditorChanges, buildFlowDebugChanges, type ChatChange, type ContextItem, type DerivedPageContext } from '../model';
import { buildBenchmarkChanges } from '../model/benchmarkLiveState';
import type { AssistantPage } from './useAssistantPage';

// Read unsaved edits at the instant of preview/send. Historic turns always come from snapshots.
export function currentContext(page: DerivedPageContext, text: string, model?: string, selection?: ChatChange) {
  const changes = page.screen === AssistantScreen.RunConsole && selection ? [selection]
    : page.screen === AssistantScreen.FlowEditor ? buildFlowEditorChanges(page)
      : page.screen === AssistantScreen.FlowDebug ? buildFlowDebugChanges(page)
        : page.screen === AssistantScreen.Benchmark ? buildBenchmarkChanges(page) : [];
  return buildChatContext(text, page, changes, model || undefined);
}

type Result = { items: ContextItem[]; preview?: string } | { error: true };

export function useAssistantContext(page: AssistantPage, id: string | null, draft: string, model: string,
  readOnly: boolean, selectedDiff: string, typing: boolean) {
  const [result, setResult] = useState<Result>();
  const [attempt, setAttempt] = useState(0);
  const { context, gateId, selection } = page;
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setResult(undefined);
    const load = async (): Promise<Result> => {
      const { items } = id ? await fetchConversationContext(id, signal) : { items: [] };
      if (items.length || readOnly || typing) return { items };
      const { prompt } = await previewContext(currentContext(context, draft, model, selection), gateId, signal, selectedDiff);
      return { items, preview: prompt };
    };
    void load().then(data => {
      if (!signal.aborted) setResult(data);
    }).catch(() => {
      if (!signal.aborted) setResult({ error: true });
    });
    return () => controller.abort();
  }, [id, context, gateId, draft, model, selection, readOnly, selectedDiff, typing, attempt]);
  return { result, retry: () => setAttempt(n => n + 1) };
}
