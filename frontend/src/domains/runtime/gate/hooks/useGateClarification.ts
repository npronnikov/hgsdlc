import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { idempotencyHeader, isHumanForm, useRunPolling, validateHumanForm } from '@shared/index';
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
) {
  const { t } = useTranslation();
  const [gate, setGate] = useState<GateClarification | null>(null);
  const [readError, setReadError] = useState<Error | null>(null);
  const [submitError, setSubmitError] = useState<Error | string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [draft, setDraft] = useState<string | null>(null);
  const [refresh, setRefresh] = useState(0);
  const mounted = useRef(false);
  const busy = useRef(false);
  const accepted = useRef(false);
  const request = useRef<{ signature: string; id: string }>();
  const originalForm = isHumanForm(gate?.form);
  const canAnswer = gate?.can_answer === true && !readError && !accepted.current;
  const form = canAnswer && draft ? isHumanForm(draft) : originalForm;

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  useRunPolling(async (signal) => {
    try {
      const next = await loadGateClarification(gateId, signal);
      if (next.gate_id !== gateId || next.gate_kind !== 'ai_clarification' || (runId && next.run_id !== runId)) {
        throw new Error('Clarification identity does not match');
      }
      if (signal.aborted || (accepted.current && next.status === 'awaiting_input')) return;
      setGate(next);
      setReadError(null);
    } catch (error) {
      if (!signal.aborted) setReadError(error as Error);
    }
  }, [gateId, runId, refresh], { intervalMs: 2000, enabled: active });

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
    busy.current = true;
    setSubmitting(true);
    setSubmitError(null);
    try {
      const receipt = await answerGateClarification(gateId, {
        expected_gate_version: gate.gate_version,
        request_id: request.current.id,
        answers,
      });
      if (!mounted.current) return;
      accepted.current = true;
      setGate({
        ...gate,
        status: 'submitted',
        can_answer: false,
        form,
        continuation_queued: receipt.run_status === 'queued',
      });
      setDraft(null);
      setRefresh((value) => value + 1);
      onAnswered?.();
    } catch (error) {
      if (!mounted.current) return;
      setSubmitError(error as Error);
      setRefresh((value) => value + 1);
    } finally {
      busy.current = false;
      if (mounted.current) setSubmitting(false);
    }
  }

  return { gate, form, canAnswer, readError, submitError, submitting, updateDraft, submit };
}
