import { useCallback, useEffect, useState } from 'react';

// Браузерный fullscreen для одного элемента (через ref).
// Возвращает [isFullscreen, toggle]. Вынесено из дублей в
// FlowEditor / FlowDebugger / RunDetailView (H4): один и тот же
// fullscreenchange-листенер + toggle копировались по файлам.
export function useFullscreen(ref) {
  const [isFullscreen, setIsFullscreen] = useState(false);

  useEffect(() => {
    const handleChange = () => {
      setIsFullscreen(Boolean(ref.current) && document.fullscreenElement === ref.current);
    };
    document.addEventListener('fullscreenchange', handleChange);
    return () => {
      document.removeEventListener('fullscreenchange', handleChange);
    };
  }, [ref]);

  const toggle = useCallback(async () => {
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
