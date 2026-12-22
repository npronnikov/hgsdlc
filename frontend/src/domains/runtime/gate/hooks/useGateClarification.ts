import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { idempotencyHeader, isHumanForm, useRunSectionRefresh, validateHumanForm } from '@shared/index';
import { answerGateClarification, loadGateClarification } from '../api/gateApi';
import type { GateClarification } from '../model/types';

function hasAnswerText(value: unknown): boolean {
  return typeof value === 'string' && /\P{White_Space}/u.test(value);
}

function hasAnswerValue(value: unknown): boolean {
  return Array.isArray(value) ? value.some(hasAnswerText) : hasAnswerText(value);
}

export function useGateClarification(
  gateId: string,
  runId: string | null | undefined,
  active: boolean,
  onAnswered?: () => void,
  onSubmitted?: () => void,
) {
  const { t } = useTranslation();
  const [gate, setGate] = useState<GateClarification | null>(null);
  const [observedStatus, setObservedStatus] = useState<string>();
  const authorizationEpoch = useRef(0);
  const [readError, setReadError] = useState<Error | null>(null);
  const [submitError, setSubmitError] = useState<Error | string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [draft, setDraft] = useState<string | null>(null);
  const mounted = useRef(false);
  const selection = JSON.stringify([gateId, runId]);
  const selectionRef = useRef(selection);
  selectionRef.current = selection;
  const busy = useRef(false);
  const accepted = useRef(false);
  const request = useRef<{ signature: string; id: string }>();
  const originalForm = isHumanForm(gate?.gate_id === gateId ? gate.form : undefined);
  const canAnswer = gate?.gate_id === gateId && gate.can_answer === true && !readError && !accepted.current;
  const form = canAnswer && draft ? isHumanForm(draft) : originalForm;

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  useEffect(() => {
    setGate(null); setObservedStatus(undefined); setDraft(null); setReadError(null); setSubmitError(null); setSubmitting(false);
    accepted.current = false; busy.current = false; request.current = undefined;
  }, [selection]);

  const refresh = useRunSectionRefresh(async (signal) => {
    try {
      const next = await loadGateClarification(gateId, signal);
      if (next.gate_id !== gateId || next.gate_kind !== 'ai_clarification' || (runId && next.run_id !== runId)) {
        throw new Error('Clarification identity does not match');
      }
      if (signal.aborted || (accepted.current && next.status === 'awaiting_input')) return;
      setGate(next);
      setObservedStatus(next.status);
      setReadError(null);
    } catch (error) {
      if (!signal.aborted) setReadError(error as Error);
      throw error;
    }
  }, { runId: runId ?? gate?.run_id, section: 'gate', resourceKey: gateId, intervalMs: 5000, enabled: active,
    repeat: !observedStatus || observedStatus === 'awaiting_input',
    onInvalidate: () => { ++authorizationEpoch.current; setGate(null); setObservedStatus(undefined); setReadError(null); } });

  function updateDraft(next: string): void {
    setDraft(next);
    setSubmitError(null);
  }

  async function submit(): Promise<void> {
    if (!gate || !form || !canAnswer || busy.current) return;
    const missing = validateHumanForm(form, hasAnswerValue);
    if (missing) {
      setSubmitError(missing);
      return;
    }
    const fields = form.fields ?? [];
    if (!fields.some(({ value }) => hasAnswerValue(value))) {
      setSubmitError(t('clarification.answerRequired'));
      return;
    }
    const answers = Object.fromEntries(fields.map(({ id, value }) => [id, value ?? null]));
    const signature = JSON.stringify([gate.gate_version, answers]);
    if (request.current?.signature !== signature) {
      request.current = { signature, id: idempotencyHeader() };
    }
    const submittedSelection = selection;
    const submittedAuthorization = authorizationEpoch.current;
    busy.current = true;
    setSubmitting(true);
    setSubmitError(null);
    try {
      const receipt = await answerGateClarification(gateId, {
        expected_gate_version: gate.gate_version,
        request_id: request.current.id,
        answers,
      });
      if (receipt.gate_id === gateId && submittedAuthorization === authorizationEpoch.current) onSubmitted?.();
      if (!mounted.current || selectionRef.current !== submittedSelection || submittedAuthorization !== authorizationEpoch.current) return;
      accepted.current = true;
      setGate({
        ...gate,
        status: 'submitted',
        can_answer: false,
        form,
        continuation_queued: receipt.run_status === 'queued',
      });
      setDraft(null);
      void refresh();
      onAnswered?.();
    } catch (error) {
      if (!mounted.current || selectionRef.current !== submittedSelection || submittedAuthorization !== authorizationEpoch.current) return;
      setSubmitError(error as Error);
      void refresh();
    } finally {
      if (selectionRef.current === submittedSelection) {
        busy.current = false;
        if (mounted.current) setSubmitting(false);
      }
    }
  }

  return { gate, form, canAnswer, readError, submitError, submitting, updateDraft, submit };
}
