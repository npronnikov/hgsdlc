/**
 * useGateActions — thin wrapper над gate-submit/approve API calls,
 * чтобы UI (RunStage) не импортировал api напрямую (lint rule).
 */

import { useCallback } from 'react';
import { submitGateInput, approveGate, type GateSubmitInputArtifact } from '../api';

export interface UseGateActionsResult {
  submitInput: (
    gateId: string,
    payload: {
      expected_gate_version: number;
      artifacts: GateSubmitInputArtifact[];
      comment: string;
    },
  ) => Promise<void>;
  approve: (
    gateId: string,
    payload: {
      expected_gate_version: number;
      comment: string;
      reviewed_artifact_version_ids: string[];
    },
    idempotencyKey: string,
  ) => Promise<void>;
}

export function useGateActions(): UseGateActionsResult {
  const submitInput = useCallback(
    async (
      gateId: string,
      payload: {
        expected_gate_version: number;
        artifacts: GateSubmitInputArtifact[];
        comment: string;
      },
    ): Promise<void> => {
      await submitGateInput(gateId, payload);
    },
    [],
  );

  const approve = useCallback(
    async (
      gateId: string,
      payload: {
        expected_gate_version: number;
        comment: string;
        reviewed_artifact_version_ids: string[];
      },
      idempotencyKey: string,
    ): Promise<void> => {
      await approveGate(gateId, payload, idempotencyKey);
    },
    [],
  );

  return { submitInput, approve };
}
