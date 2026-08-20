/**
 * Пины механики drag-resize нижней info-панели (run-console + flow-debug):
 *   - drag клампит высоту в [220, container-260-10];
 *   - санкционированная дельта против v1: window-resize после drag'а пере-клампит
 *     текущую высоту (контейнер сжался → высота уменьшается);
 *   - клавиатура: Arrow±20 (Shift ±40), Home=min, End=container, Enter=reset;
 *   - высота персистится в localStorage по storageKey;
 *   - enabled=false — full no-op.
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import type {
  Dispatch,
  KeyboardEvent as ReactKeyboardEvent,
  MouseEvent as ReactMouseEvent,
  RefObject,
  SetStateAction,
} from 'react';
import { useInfoPanelResize } from './useInfoPanelResize';

const CONTAINER = 1000; // rawMax = 1000 - 260(graph) - 10(resizer) = 730
const MIN = 220;
const MAX = 730;

function makeRef(clientHeight: number): RefObject<HTMLDivElement> {
  return { current: { clientHeight } } as unknown as RefObject<HTMLDivElement>;
}

function dragStart(clientY: number, button = 0): ReactMouseEvent {
  return { button, clientY, preventDefault: vi.fn() } as unknown as ReactMouseEvent;
}

function key(key: string, shiftKey = false): ReactKeyboardEvent {
  return { key, shiftKey, preventDefault: vi.fn() } as unknown as ReactKeyboardEvent;
}

describe('useInfoPanelResize', () => {
  afterEach(() => {
    window.localStorage.clear();
    document.body.style.cursor = '';
    document.body.style.userSelect = '';
  });

  function setup(heightPx: number, clientHeight = CONTAINER, enabled = true) {
    const centerColumnRef = makeRef(clientHeight);
    let height: number | null = heightPx;
    const setHeightPx: Dispatch<SetStateAction<number | null>> = vi.fn((action) => {
      height = typeof action === 'function' ? action(height) : action;
    });
    const hook = renderHook(() => useInfoPanelResize({
      centerColumnRef,
      heightPx: height,
      setHeightPx,
      enabled,
      storageKey: 'test.panelHeight',
    }));
    return {
      centerColumnRef,
      setHeightPx,
      hook,
      height: () => height as number,
    };
  }

  it('persists initial height to localStorage under storageKey', () => {
    setup(400);
    expect(window.localStorage.getItem('test.panelHeight')).toBe('400');
  });

  it('mouse drag clamps height into [min, max] and cleans up on mouseup', () => {
    const { hook, height } = setup(400);

    act(() => {
      hook.result.current.startResize(dragStart(500));
    });
    expect(hook.result.current.isResizing).toBe(true);
    expect(document.body.style.cursor).toBe('row-resize');

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 560 }));
    });
    expect(height()).toBe(340); // 400 - 60

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 5000 }));
    });
    expect(height()).toBe(MIN);

    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: -5000 }));
    });
    expect(height()).toBe(MAX);

    act(() => {
      window.dispatchEvent(new MouseEvent('mouseup'));
    });
    expect(hook.result.current.isResizing).toBe(false);
    expect(document.body.style.cursor).not.toBe('row-resize');

    // после mouseup движения больше не двигают высоту
    act(() => {
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 900 }));
    });
    expect(height()).toBe(MAX);
  });

  it('ignores drag start for non-left mouse button', () => {
    const { hook, setHeightPx } = setup(400);

    act(() => {
      hook.result.current.startResize(dragStart(500, 2));
    });
    expect(hook.result.current.isResizing).toBe(false);
    // один вызов — только normalize на монтировании
    expect(setHeightPx).toHaveBeenCalledTimes(1);
  });

  it('window resize re-clamps current height when container shrinks', () => {
    const { centerColumnRef, height } = setup(400);

    act(() => {
      (centerColumnRef.current as { clientHeight: number }).clientHeight = 400; // rawMax=130
      window.dispatchEvent(new Event('resize'));
    });
    expect(height()).toBe(130);
  });

  it('keyboard: arrows step 20 (40 with shift), Home/End/Enter', () => {
    const { hook, height } = setup(400);
    const press = (event: ReactKeyboardEvent): void => {
      act(() => { hook.result.current.handleKeyDown(event); });
      act(() => { hook.rerender(); });
    };

    press(key('ArrowUp'));
    expect(height()).toBe(420);

    press(key('ArrowDown', true));
    expect(height()).toBe(380);

    press(key('Home'));
    expect(height()).toBe(MIN);

    press(key('End'));
    expect(height()).toBe(MAX);

    press(key('Enter'));
    expect(height()).toBe(340); // reset = 0.34 * 1000
  });

  it('enabled=false is a full no-op', () => {
    const { hook, setHeightPx } = setup(400, CONTAINER, false);

    act(() => {
      hook.result.current.startResize(dragStart(500));
      window.dispatchEvent(new MouseEvent('mousemove', { clientY: 560 }));
      window.dispatchEvent(new Event('resize'));
      hook.result.current.handleKeyDown(key('ArrowUp'));
    });
    expect(hook.result.current.isResizing).toBe(false);
    expect(setHeightPx).not.toHaveBeenCalled();
    expect(window.localStorage.getItem('test.panelHeight')).toBe('400');
  });
});
