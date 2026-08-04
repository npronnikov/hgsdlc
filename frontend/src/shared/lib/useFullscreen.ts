import { useCallback, useEffect, useState, type RefObject } from 'react';

/**
 * Перенос frontend/src/hooks/useFullscreen.js: браузерный fullscreen для одного
 * элемента (через ref). 3 потребителя v1: FlowEditor/FlowDebugger/RunDetailView.
 * Контракт 1:1.
 */
export function useFullscreen<T extends Element = Element>(
  ref: RefObject<T | null>,
): [boolean, () => Promise<void>] {
  const [isFullscreen, setIsFullscreen] = useState(false);

  useEffect(() => {
    const handleChange = (): void => {
      setIsFullscreen(Boolean(ref.current) && document.fullscreenElement === ref.current);
    };
    document.addEventListener('fullscreenchange', handleChange);
    return () => {
      document.removeEventListener('fullscreenchange', handleChange);
    };
  }, [ref]);

  const toggle = useCallback(async (): Promise<void> => {
    const target = ref.current;
    if (!target) {
      return;
    }
    try {
      if (document.fullscreenElement === target) {
        await document.exitFullscreen();
        return;
      }
      if (!document.fullscreenElement && target.requestFullscreen) {
        await target.requestFullscreen();
      }
    } catch {
      // Ignore fullscreen API failures (browser policy or user cancellation).
    }
  }, [ref]);

  return [isFullscreen, toggle];
}
