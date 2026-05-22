/**
 * Общая механика drag-resize нижней info-панели (run-console + flow-debug):
 * clamp/reset/mouse-drag/keyboard/window-resize/persist.
 * Осознанная дельта против v1 flow-debug: window-resize после drag'а пере-клампит
 * текущую высоту (functional update), семантика как в run-console.
 */

import { useCallback, useEffect, useState } from 'react';
import type {
  Dispatch,
  KeyboardEvent as ReactKeyboardEvent,
  MouseEvent as ReactMouseEvent,
  RefObject,
  SetStateAction,
} from 'react';
import {
  GRAPH_PANEL_MIN_HEIGHT_PX,
  INFO_PANEL_DEFAULT_HEIGHT_RATIO,
  INFO_PANEL_MIN_HEIGHT_PX,
  PANEL_RESIZER_HEIGHT_PX,
  storeInfoPanelHeight,
} from './infoPanelHeight';

export interface UseInfoPanelResizeArgs {
  centerColumnRef: RefObject<HTMLDivElement>;
  heightPx: number | null;
  setHeightPx: Dispatch<SetStateAction<number | null>>;
  enabled: boolean;
  storageKey: string;
}

export interface InfoPanelResizeController {
  isResizing: boolean;
  startResize: (event: ReactMouseEvent) => void;
  resetHeight: () => void;
  handleKeyDown: (event: ReactKeyboardEvent) => void;
}

export function useInfoPanelResize({
  centerColumnRef,
  heightPx,
  setHeightPx,
  enabled,
  storageKey,
}: UseInfoPanelResizeArgs): InfoPanelResizeController {
  const [isResizing, setIsResizing] = useState(false);

  const clampInfoPanelHeight = useCallback((height: number): number => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    if (!Number.isFinite(height)) {
      return INFO_PANEL_MIN_HEIGHT_PX;
    }
    if (containerHeight <= 0) {
      return Math.max(INFO_PANEL_MIN_HEIGHT_PX, Math.round(height));
    }
    const rawMax = containerHeight - GRAPH_PANEL_MIN_HEIGHT_PX - PANEL_RESIZER_HEIGHT_PX;
    const minHeight = Math.min(INFO_PANEL_MIN_HEIGHT_PX, Math.max(120, rawMax));
    const maxHeight = Math.max(minHeight, rawMax);
    return Math.min(maxHeight, Math.max(minHeight, Math.round(height)));
  }, [centerColumnRef]);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    const normalizeInfoHeight = (): void => {
      setHeightPx((prev) => {
        const fallback = (centerColumnRef.current?.clientHeight || 0) * INFO_PANEL_DEFAULT_HEIGHT_RATIO;
        const nextValue = Number.isFinite(prev) && (prev ?? 0) > 0 ? prev : fallback;
        return clampInfoPanelHeight(nextValue ?? fallback);
      });
    };
    normalizeInfoHeight();
    window.addEventListener('resize', normalizeInfoHeight);
    return () => {
      window.removeEventListener('resize', normalizeInfoHeight);
    };
  }, [centerColumnRef, clampInfoPanelHeight, enabled, setHeightPx]);

  useEffect(() => {
    if (heightPx == null || !Number.isFinite(heightPx) || heightPx <= 0) {
      return;
    }
    storeInfoPanelHeight(storageKey, heightPx);
  }, [heightPx, storageKey]);

  const startResize = useCallback((event: ReactMouseEvent) => {
    if (!enabled || heightPx == null || !Number.isFinite(heightPx)) {
      return;
    }
    if (event.button !== 0) {
      return;
    }
    event.preventDefault();
    const startY = event.clientY;
    const startHeight = heightPx;
    setIsResizing(true);
    const previousCursor = document.body.style.cursor;
    const previousUserSelect = document.body.style.userSelect;
    document.body.style.cursor = 'row-resize';
    document.body.style.userSelect = 'none';

    const handleMouseMove = (moveEvent: MouseEvent): void => {
      const delta = moveEvent.clientY - startY;
      setHeightPx(clampInfoPanelHeight(startHeight - delta));
    };

    const stopResize = (): void => {
      document.body.style.cursor = previousCursor;
      document.body.style.userSelect = previousUserSelect;
      setIsResizing(false);
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', stopResize);
    };

    window.addEventListener('mousemove', handleMouseMove);
    window.addEventListener('mouseup', stopResize);
  }, [clampInfoPanelHeight, enabled, heightPx, setHeightPx]);

  const resetHeight = useCallback((): void => {
    const containerHeight = centerColumnRef.current?.clientHeight || 0;
    const defaultHeight = containerHeight > 0
      ? containerHeight * INFO_PANEL_DEFAULT_HEIGHT_RATIO
      : INFO_PANEL_MIN_HEIGHT_PX;
    setHeightPx(clampInfoPanelHeight(defaultHeight));
  }, [centerColumnRef, clampInfoPanelHeight, setHeightPx]);

  const handleKeyDown = useCallback((event: ReactKeyboardEvent) => {
    if (!enabled || heightPx == null || !Number.isFinite(heightPx)) {
      return;
    }
    if (event.key === 'Home') {
      event.preventDefault();
      setHeightPx(clampInfoPanelHeight(INFO_PANEL_MIN_HEIGHT_PX));
      return;
    }
    if (event.key === 'End') {
      event.preventDefault();
      const containerHeight = centerColumnRef.current?.clientHeight || 0;
      setHeightPx(clampInfoPanelHeight(containerHeight));
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      resetHeight();
      return;
    }
    const step = event.shiftKey ? 40 : 20;
    if (event.key === 'ArrowUp') {
      event.preventDefault();
      setHeightPx(clampInfoPanelHeight(heightPx + step));
    } else if (event.key === 'ArrowDown') {
      event.preventDefault();
      setHeightPx(clampInfoPanelHeight(heightPx - step));
    }
  }, [centerColumnRef, clampInfoPanelHeight, enabled, heightPx, resetHeight, setHeightPx]);

  return { isResizing, startResize, resetHeight, handleKeyDown };
}
