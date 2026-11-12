import { useCallback, useEffect, useRef, useState } from 'react';
import { validateFlowYaml, type FlowValidationResponse } from '../api/flowApi';

const VALIDATION_DEBOUNCE_MS = 600;

interface ValidationState {
  scope: string;
  identity: string;
  checking?: boolean;
  result?: FlowValidationResponse;
  previousResult?: FlowValidationResponse;
  error?: string;
}

function pendingState(previous: ValidationState, scope: string, identity: string, checking: boolean): ValidationState {
  return { scope, identity, checking,
    previousResult: previous.scope === scope ? previous.result ?? previous.previousResult : undefined };
}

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
  const scope = JSON.stringify([owner, version, enabled]);
  const identity = JSON.stringify([owner, version, yaml, retryRevision, enabled]);
  const currentIdentity = useRef(identity);
  currentIdentity.current = identity;
  const epoch = useRef(0);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; epoch.current += 1; };
  }, []);
  const [state, setState] = useState<ValidationState>({ scope: '', identity: '' });
  const previousRequest = useRef<{ scope: string; retryRevision: number }>();
  const debounceTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    const requestEpoch = ++epoch.current;
    let active = true;
    const ownsRequest = () => active && currentIdentity.current === identity && epoch.current === requestEpoch;
    const shouldDebounce = previousRequest.current?.scope === scope
      && previousRequest.current.retryRevision === retryRevision;
    previousRequest.current = { scope, retryRevision };
    setState(previous => pendingState(previous, scope, identity, false));
    if (!enabled) return () => { active = false; };
    const validate = () => {
      if (!ownsRequest()) return;
      debounceTimer.current = null;
      setState(previous => pendingState(previous, scope, identity, true));
      void validateFlowYaml(yaml).then(result => {
        if (!ownsRequest()) return;
        checkResponse(result);
        setState({ scope, identity, result });
      }).catch(error => {
        if (ownsRequest()) setState(previous => ({ ...pendingState(previous, scope, identity, false),
          error: error instanceof Error ? error.message : String(error) }));
      });
    };
    // Opening a flow and an explicit retry are immediate; typing is debounced.
    const timer = shouldDebounce ? setTimeout(validate, VALIDATION_DEBOUNCE_MS) : null;
    debounceTimer.current = timer;
    if (!shouldDebounce) validate();
    return () => {
      active = false;
      if (timer) clearTimeout(timer);
      if (debounceTimer.current === timer) debounceTimer.current = null;
    };
  }, [enabled, identity, scope, retryRevision, yaml]);

  const ensureValid = useCallback(async (draftYaml: string): Promise<boolean> => {
    if (!enabled || !mounted.current || currentIdentity.current !== identity) return false;
    if (state.identity === identity && state.result?.valid === true && draftYaml === yaml) return true;
    const requestIdentity = identity;
    const requestEpoch = ++epoch.current;
    const ownsRequest = () => mounted.current && currentIdentity.current === requestIdentity && epoch.current === requestEpoch;
    if (debounceTimer.current) clearTimeout(debounceTimer.current);
    debounceTimer.current = null;
    setState(previous => pendingState(previous, scope, identity, true));
    try {
      const result = await validateFlowYaml(draftYaml);
      if (!ownsRequest()) return false;
      checkResponse(result);
      // A snapshot supplied by a save caller may differ from the visible draft.
      // Its result authorizes only that save, never the current editor projection.
      if (draftYaml === yaml) setState({ scope, identity, result });
      else setRetryRevision(revision => revision + 1);
      return result.valid === true;
    } catch (error) {
      if (ownsRequest()) setState(previous => ({ ...pendingState(previous, scope, identity, false),
        error: error instanceof Error ? error.message : String(error) }));
      return false;
    }
  }, [enabled, identity, scope, state, yaml]);

  const ownedState = state.identity === identity ? state : undefined;
  // Previous errors are display-only. Save authorization and normalized roles
  // always require a response for the exact current draft identity.
  const displayResult = enabled && state.scope === scope ? state.result ?? state.previousResult : undefined;
  return {
    ensureValid,
    valid: ownedState?.result?.valid === true,
    loading: enabled && !ownedState?.result && !ownedState?.error,
    checking: enabled && ownedState?.checking === true,
    hasResult: Boolean(displayResult),
    errors: displayResult?.errors ?? [],
    error: enabled ? ownedState?.error ?? null : null,
    normalizedAssignments: enabled && ownedState?.result?.valid ? ownedState.result.normalized_assignments : {},
    retry: useCallback(() => setRetryRevision(revision => revision + 1), []),
  };
}
