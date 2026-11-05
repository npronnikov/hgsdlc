import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import {
  decideAssistantProposal,
  dismissAssistantProposal,
  flowEditPayloadOf,
  useAssistantProposals,
} from '@domains/assistant';
import type { AssistantProposal, FlowEditPayload } from '@domains/assistant';
import { applyFlowDelta } from '../../lib/applyFlowDelta';
import type { UseFlowEditorResult } from './useFlowEditor';

// FEAT-1 (flow-editor side): live-preview the assistant's flow_edit proposal as
// an UNSAVED draft — applied on arrival so the change is visible immediately.
// Nothing here persists anything: the user saves explicitly (authz stays on the
// save endpoint); decide only records the decision. Decline discards the draft.
export interface FlowEditProposalBanner {
  open: boolean;
  title: string;
  description: string | null;
  deciding: boolean;
  canAccept: boolean;
  accept: () => void;
  decline: () => void;
}

export function useFlowEditProposal(
  editor: UseFlowEditorResult,
  routeFlowId: string | undefined,
  isCreateMode = false,
): FlowEditProposalBanner {
  const { t } = useTranslation();
  const proposals = useAssistantProposals();
  const [deciding, setDeciding] = useState(false);

  // Fresh editor handles for the effect below (its deps stay narrow).
  const editorRef = useRef(editor);
  useEffect(() => {
    editorRef.current = editor;
  });

  // Create screen has no flow id yet (routeFlowId is the 'create' route param);
  // the proposals skill tells the agent to target a NEW flow with flowId "new".
  const openFlowId = isCreateMode ? 'new' : (editor.flowMeta.flowId || routeFlowId || null);

  // Newest flow_edit proposal TARGETING THE OPEN FLOW — not the globally newest one:
  // with several PENDING proposals each editor instance must track its own (F13).
  const record = useMemo(() => {
    if (!openFlowId) return null;
    let latest: { p: AssistantProposal; edit: FlowEditPayload } | null = null;
    for (const p of proposals) {
      const edit = flowEditPayloadOf(p);
      if (edit && edit.flowId === openFlowId) latest = { p, edit };
    }
    return latest;
  }, [proposals, openFlowId]);
  const recordRef = useRef(record);
  recordRef.current = record;

  const appliedIdRef = useRef<string | null>(null);
  // Mirror of appliedIdRef for render (Accept must stay disabled until the
  // preview import actually succeeded).
  const [appliedId, setAppliedId] = useState<string | null>(null);
  const markApplied = useCallback((id: string | null): void => {
    appliedIdRef.current = id;
    setAppliedId(id);
  }, []);
  // One warning and one apply attempt per proposal: refused deltas and failed
  // imports must not re-fire on every proposals-store emission.
  const warnedIdRef = useRef<string | null>(null);
  // Pre-proposal editing state (restored on decline) + whether we flipped the
  // editor into edit mode ourselves (then decline exits editing entirely).
  // One baseline per preview chain: a follow-up proposal for the same flow
  // must not overwrite it with the previous preview's yaml (R5).
  const preProposalYamlRef = useRef<string | null>(null);
  const enteredEditRef = useRef(false);

  // The preview chain is over (accepted anywhere): a later same-flow proposal
  // must start a fresh chain and snapshot the current state as baseline.
  const endChain = useCallback((): void => {
    markApplied(null);
    preProposalYamlRef.current = null;
    enteredEditRef.current = false;
  }, [markApplied]);

  const discardPreview = useCallback((): void => {
    const e = editorRef.current;
    markApplied(null);
    if (enteredEditRef.current) {
      enteredEditRef.current = false;
      preProposalYamlRef.current = null;
      void e.cancelEdit();
      return;
    }
    const restore = preProposalYamlRef.current;
    preProposalYamlRef.current = null;
    if (restore != null) e.importFlowYaml(restore, { silent: true });
  }, [markApplied]);

  useEffect(() => {
    if (!record) return;
    const e = editorRef.current;
    if (!e.canManageCatalog) return;
    const { p, edit } = record;

    if (p.status === 'DECLINED') {
      // Decided on another surface (chat card / second tab) — undo the preview.
      if (appliedIdRef.current === p.id) discardPreview();
      dismissAssistantProposal(p.id);
      return;
    }
    if (p.status === 'ACCEPTED') {
      // Accepted on another surface (chat card): the preview stays as the
      // unsaved draft and the chain ends exactly like a banner accept.
      if (appliedIdRef.current === p.id) endChain();
      dismissAssistantProposal(p.id);
      return;
    }

    if (appliedIdRef.current === p.id || warnedIdRef.current === p.id) return;
    void (async () => {
      // Resolve the proposed yaml BEFORE touching the editor. A delta always applies
      // to buildFlowYaml() — the exact currentYaml the editor page publishes in
      // FLOW_UNSAVED (view mode included), i.e. the text the agent counted against.
      // A refused delta must leave NO trace: no baseline snapshot, no edit-mode flip,
      // one warning — decline then has nothing to restore.
      let proposed: string | null = null;
      if (edit.yaml) {
        proposed = edit.yaml;
      } else if (edit.delta) {
        const applied = applyFlowDelta(e.buildFlowYaml(), edit.delta);
        if (!applied.ok) {
          warnedIdRef.current = p.id;
          message.warning(t(applied.reason === 'bad-range'
            ? 'flowEditor.assistantProposalDeltaBadRange'
            : 'flowEditor.assistantProposalDeltaStale'));
          return;
        }
        proposed = applied.text;
      }
      if (proposed === null) return;
      // R5: snapshot the baseline only when a preview of this chain is actually
      // being applied — a second same-flow proposal keeps the user's original
      // draft as baseline.
      if (appliedIdRef.current === null) preProposalYamlRef.current = e.buildFlowYaml();
      if (!e.isEditing) {
        enteredEditRef.current = true;
        if (e.currentStatus === 'draft') {
          await e.beginEditDraft();
        } else if (e.latestPublishedVersion) {
          await e.startDraftFromPublished();
        } else {
          e.setIsEditing(true);
        }
        // A decision (or a newer proposal) may land while the edit-mode entry
        // is awaited — the re-run effect has handled it; importing now would
        // apply a decided-away proposal over the reverted editor.
        const current = recordRef.current;
        if (current?.p.id !== p.id || current.p.status !== 'PENDING') return;
      }
      const ok = editorRef.current.importFlowYaml(proposed);
      if (!ok) {
        warnedIdRef.current = p.id;
        message.error(t('flowEditor.assistantProposalApplyFailed'));
        return;
      }
      markApplied(p.id);
    })();
  }, [record, discardPreview, endChain, markApplied, t]);

  const accept = useCallback((): void => {
    const current = recordRef.current;
    // R6: deciding without an applied preview would record an irreversible
    // ACCEPTED while the edit was never imported into the editor.
    if (!current || current.p.status !== 'PENDING' || appliedIdRef.current !== current.p.id) return;
    const id = current.p.id;
    setDeciding(true);
    void decideAssistantProposal(id, 'accept')
      .then(() => {
        // The draft stays for an explicit user save; the record must not
        // resurrect the preview on a later editor remount. The chain ends here:
        // a later same-flow proposal snapshots the accepted state as baseline.
        endChain();
        dismissAssistantProposal(id);
      })
      .catch((err: unknown) => message.errorFrom(err as Error, t('assistant.proposalDecideFailed')))
      .finally(() => setDeciding(false));
  }, [endChain, t]);

  const decline = useCallback((): void => {
    const current = recordRef.current;
    if (!current || current.p.status !== 'PENDING') return;
    const id = current.p.id;
    discardPreview();
    dismissAssistantProposal(id);
    setDeciding(true);
    void decideAssistantProposal(id, 'decline')
      .catch((err: unknown) => message.errorFrom(err as Error, t('assistant.proposalDecideFailed')))
      .finally(() => setDeciding(false));
  }, [discardPreview, t]);

  // The banner may only claim a live applied preview: a refused or failed
  // proposal must not render "applied as draft" with a permanently dead Accept.
  const active = record != null && record.p.status === 'PENDING'
    && editor.canManageCatalog && appliedId === record.p.id;

  return {
    open: active,
    title: record?.p.title ?? '',
    description: record?.p.description ?? null,
    deciding,
    canAccept: active,
    accept,
    decline,
  };
}
