import { useLayoutEffect, useState } from 'react';
import { useAssistantSplit } from '@domains/assistant';

export function useSimpleSplit(username?: string, gateVisible = false) {
  const split = useAssistantSplit(username, 'simple');
  // A Gate or a narrow viewport starts with the task visible. Opening the
  // sidebar here must not overwrite the user's wide summary preference.
  const [temporaryOpen, setTemporaryOpen] = useState(false);
  useLayoutEffect(() => { setTemporaryOpen(false); }, [gateVisible, split.wide, username]);
  const temporary = gateVisible || !split.wide;
  return {
    ...split,
    hidden: temporary ? !temporaryOpen : split.hidden,
    centeredWidth: !temporary && split.hidden ? split.centeredWidth : undefined,
    toggle: temporary ? () => setTemporaryOpen(open => !open) : split.toggle,
  };
}
