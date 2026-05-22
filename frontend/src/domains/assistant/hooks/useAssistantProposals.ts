import { useSyncExternalStore } from 'react';
import {
  getAssistantProposals,
  subscribeAssistantProposals,
} from '../model';

/** Reactive snapshot of all known assistant proposals (module store), oldest first. */
export function useAssistantProposals() {
  return useSyncExternalStore(subscribeAssistantProposals, getAssistantProposals);
}
