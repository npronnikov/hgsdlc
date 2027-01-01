import { createContext, useCallback, useContext, useMemo, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { v4 as uuid } from 'uuid';
import { message, readLastRunId } from '@shared/index';
import { bindConversation } from '../api';
import { AssistantScreen, deriveContextKey, derivePageContext, type ChatChange, type DerivedPageContext } from '../model';
import { draftKey, readDraft, removeDraft, writeDraft } from './assistantThreadStore';

export interface AssistantPage {
  key: string;
  owner: string;
  gateId: string | null;
  gateClosed?: boolean;
  title: string;
  context: DerivedPageContext;
  selection?: ChatChange;
  onConversation: (id: string | null) => void;
}

type OnSaved = (id: string) => Promise<void>;
export const DraftSavedContext = createContext<OnSaved>(async () => {});
export const useAssistantDraftSave = () => useContext(DraftSavedContext);

const draftTargets = {
  [AssistantScreen.FlowEditor]: ['FLOW', 'flow-editor'],
  [AssistantScreen.SkillEditor]: ['SKILL', 'skill-editor'],
  [AssistantScreen.SubagentEditor]: ['SUBAGENT', 'subagent-editor'],
  [AssistantScreen.Benchmark]: ['BENCHMARK', 'benchmark'],
} as const;

export function useAssistantPage(owner: string, pageTitle: string, visibleGate: string | null, selection?: ChatChange) {
  const { t } = useTranslation();
  const { pathname, search, key: entry } = useLocation();
  const derived = useMemo(() => {
    const context = derivePageContext(pathname, search);
    if (context.screen === AssistantScreen.AuditRuntime && !context.entity_ids.some(e => e.type === 'RUN')) {
      const lastRun = readLastRunId();
      if (lastRun) context.entity_ids.push({ type: 'RUN', id: lastRun });
    }
    return context;
  }, [pathname, search]);
  const draft = useMemo(() => ({ owner, entry, id: uuid(), conversation: null as string | null }), [owner, entry]);
  const [saved, setSaved] = useState<{ draftId: string; entity: { type: string; id: string } }>();
  const onConversation = useCallback((id: string | null) => { draft.conversation = id; }, [draft]);

  // A successful save, not navigation between two editor URLs, proves that this is the same object.
  const onSaved = useCallback(async (id: string) => {
    if (!id || derived.mode !== 'create' || saved?.draftId === draft.id) return;
    const target = draftTargets[derived.screen as keyof typeof draftTargets];
    if (!target) return;
    const [type, prefix] = target;
    const previousKey = deriveContextKey(derived, draft.id);
    const nextKey = `${prefix}:${id}`;
    const { conversation, owner } = draft;
    try {
      if (conversation) await bindConversation(conversation, nextKey);
      if (previousKey) {
        const from = draftKey(owner, previousKey, conversation);
        const to = draftKey(owner, nextKey, conversation);
        const text = readDraft(from);
        if (text && !readDraft(to)) {
          writeDraft(to, text);
          removeDraft(from);
        }
      }
    } catch {
      // An existing personal conversation wins a conflict. Never replace or merge it.
      message.warning(t('assistant.bindFailed'));
    }
    setSaved({ draftId: draft.id, entity: { type, id } });
  }, [derived, draft, saved, t]);

  const context = useMemo(() => saved?.draftId === draft.id
    ? { ...derived, mode: 'edit' as const, entity_ids: [saved.entity] }
    : derived, [saved, draft, derived]);
  const gateId = context.screen === AssistantScreen.HumanGate
    ? context.entity_ids.find(entity => entity.type === 'GATE')?.id ?? null
    : visibleGate;
  const key = gateId ? `gate:${gateId}` : deriveContextKey(context, draft.id);
  const name = gateId ? t('route.humanGate') : pageTitle;
  const id = gateId || context.entity_ids.find(entity => entity.type === 'RUN')?.id || context.entity_ids.at(-1)?.id;
  const label = id && /^[0-9a-f]{8}-[0-9a-f-]{27}$/i.test(id) ? id.slice(0, 8) : id;
  const title = label ? `${name} · ${label}` : name || t('assistant.title');
  const page: AssistantPage | null = key ? { key, owner, gateId, context, title, selection, onConversation } : null;
  return { page, onSaved };
}
