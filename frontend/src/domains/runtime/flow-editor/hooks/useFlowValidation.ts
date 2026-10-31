import { useCallback, useEffect, useRef, useState } from 'react';
import { validateFlowYaml, type FlowValidationResponse } from '../api/flowApi';

function checkResponse(result: FlowValidationResponse): FlowValidationResponse {
  if (!result || typeof result.valid !== 'boolean' || !Array.isArray(result.errors)
    || !result.errors.every(error => typeof error === 'string') || !result.normalized_assignments
    || typeof result.normalized_assignments !== 'object' || Array.isArray(result.normalized_assignments)) {
    throw new Error('Invalid validation response');
  }
  return result;
}

/** Every request belongs to one flow, version and draft revision, even on A → B → A. */
export function useFlowValidation({ owner, version, yaml, enabled = true }: { owner: string; version: string; yaml: string; enabled?: boolean }) {
  const [retryRevision, setRetryRevision] = useState(0);
  const identity = JSON.stringify([owner, version, yaml, retryRevision, enabled]);
  const currentIdentity = useRef(identity);
  currentIdentity.current = identity;
  const epoch = useRef(0);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; epoch.current += 1; };
  }, []);
  const [state, setState] = useState<{ identity: string; result?: FlowValidationResponse; error?: string }>({ identity: '' });

  useEffect(() => {
    const requestEpoch = ++epoch.current;
    let active = true;
    const ownsRequest = () => active && currentIdentity.current === identity && epoch.current === requestEpoch;
    setState({ identity });
    if (!enabled) return () => { active = false; };
    void validateFlowYaml(yaml).then(result => {
      if (!ownsRequest()) return;
      checkResponse(result);
      setState({ identity, result });
    }).catch(error => {
      if (ownsRequest()) setState({ identity, error: error instanceof Error ? error.message : String(error) });
    });
    return () => { active = false; };
  }, [enabled, identity, yaml]);

  const ensureValid = useCallback(async (draftYaml: string): Promise<boolean> => {
    if (!enabled) return false;
    if (state.identity === identity && state.result?.valid === true && draftYaml === yaml) return true;
    const requestIdentity = identity;
    const requestEpoch = ++epoch.current;
    const ownsRequest = () => mounted.current && currentIdentity.current === requestIdentity && epoch.current === requestEpoch;
    setState({ identity });
    try {
      const result = await validateFlowYaml(draftYaml);
      if (!ownsRequest()) return false;
      checkResponse(result);
      // A snapshot supplied by a save caller may differ from the visible draft.
      // Its result authorizes only that save, never the current editor projection.
      if (draftYaml === yaml) setState({ identity, result });
      else setRetryRevision(revision => revision + 1);
      return result.valid === true;
    } catch (error) {
      if (ownsRequest()) setState({ identity, error: error instanceof Error ? error.message : String(error) });
      return false;
    }
  }, [enabled, identity, state, yaml]);

  const ownedState = state.identity === identity ? state : undefined;
  return {
    ensureValid,
    valid: ownedState?.result?.valid === true,
    loading: enabled && !ownedState?.result && !ownedState?.error,
    errors: enabled ? ownedState?.result?.errors ?? [] : [],
    error: enabled ? ownedState?.error ?? null : null,
    normalizedAssignments: enabled && ownedState?.result?.valid ? ownedState.result.normalized_assignments : {},
    retry: useCallback(() => setRetryRevision(revision => revision + 1), []),
  };
}
