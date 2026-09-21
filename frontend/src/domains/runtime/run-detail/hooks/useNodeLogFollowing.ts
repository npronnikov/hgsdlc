import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { OnMount, Monaco } from '@monaco-editor/react';
import type { editor } from 'monaco-editor';

type Owner = { editor: editor.IStandaloneCodeEditor; monaco: Monaco };

/** Keep user intent separate from the geometry changed by readonly setValue. */
export function useNodeLogFollowing(identity: string, value: string, running: boolean) {
  const [owner, setOwner] = useState<Owner | null>(null);
  const currentOwner = useRef<Owner | null>(null);
  const currentIdentity = useRef(identity);
  const followingRef = useRef(true);
  const runningRef = useRef(running);
  const [showJump, setShowJump] = useState(false);
  const [scrollbarWidth, setScrollbarWidth] = useState(0);
  const updating = useRef(false);
  const moving = useRef(false);
  const frame = useRef<number | null>(null);
  const snapshot = useRef<editor.ICodeEditorViewState | null>(null);
  const previousScrollTop = useRef(0);

  useLayoutEffect(() => { runningRef.current = running; }, [running]);

  const updateGeometry = useCallback(() => {
    const instance = currentOwner.current?.editor;
    if (!instance) return;
    const { height, width, verticalScrollbarWidth } = instance.getLayoutInfo();
    setShowJump(height > 0 && width > 0 && instance.getScrollHeight() - instance.getScrollTop() - height > 0);
    setScrollbarWidth(verticalScrollbarWidth);
  }, []);

  const cancel = useCallback(() => {
    if (frame.current !== null) cancelAnimationFrame(frame.current);
    frame.current = null;
  }, []);

  const requestTail = useCallback(() => {
    if (!followingRef.current || frame.current !== null) return;
    const expectedOwner = currentOwner.current;
    const expectedIdentity = currentIdentity.current;
    if (!expectedOwner) return;
    frame.current = requestAnimationFrame(() => {
      frame.current = null;
      if (!followingRef.current || currentOwner.current !== expectedOwner
        || currentIdentity.current !== expectedIdentity) return;
      const { editor: instance, monaco } = expectedOwner;
      const { height, width } = instance.getLayoutInfo();
      if (height <= 0 || width <= 0 || !instance.getModel()) return;
      const bottom = Math.max(0, instance.getScrollHeight() - height);
      moving.current = true;
      try {
        instance.setScrollTop(bottom, monaco.editor.ScrollType.Immediate);
      } finally {
        previousScrollTop.current = instance.getScrollTop();
        moving.current = false;
        updateGeometry();
        // Opening or jumping in a completed log is a one-time movement.
        if (!runningRef.current) followingRef.current = false;
      }
    });
  }, [updateGeometry]);

  const onMount = useCallback<OnMount>((instance, monaco) => {
    setOwner({ editor: instance, monaco });
  }, []);

  useLayoutEffect(() => {
    if (!owner) return;
    currentOwner.current = owner;
    const instance = owner.editor;
    previousScrollTop.current = instance.getScrollTop();
    let previousLayout = instance.getLayoutInfo();
    const subscriptions = [
      instance.onDidScrollChange(event => {
        const top = instance.getScrollTop();
        const delta = top - previousScrollTop.current;
        // Even ignored programmatic events establish the next movement's origin.
        previousScrollTop.current = top;
        updateGeometry();
        const layout = instance.getLayoutInfo();
        const resized = layout.height !== previousLayout.height || layout.width !== previousLayout.width;
        previousLayout = layout;
        // Model resets and layout-induced clamping are not a manual scroll.
        // Monaco's public scroll event omits viewport heightChanged.
        if (resized || updating.current || moving.current || event.scrollHeightChanged || !event.scrollTopChanged) return;
        const height = layout.height;
        if (height <= 0 || delta === 0) return;
        // Reaching the actual end may resume live following, but never snaps.
        const follow = runningRef.current && delta > 0 && instance.getScrollHeight() - top - height <= 0;
        followingRef.current = follow;
        cancel();
      }),
      instance.onDidContentSizeChange(event => {
        updateGeometry();
        if (event.contentHeightChanged || event.contentWidthChanged) requestTail();
      }),
      instance.onDidLayoutChange(() => {
        updateGeometry();
        requestTail();
        // Layout and its clamped scroll are delivered in the same batch. Keep
        // the old dimensions until that batch ends, but not until the next user scroll.
        queueMicrotask(() => {
          if (currentOwner.current === owner) {
            previousLayout = instance.getLayoutInfo();
            previousScrollTop.current = instance.getScrollTop();
            updateGeometry();
          }
        });
      }),
      instance.onDidDispose(() => {
        if (currentOwner.current === owner) {
          currentOwner.current = null;
          cancel();
        }
      }),
    ];
    return () => {
      subscriptions.forEach(subscription => subscription.dispose());
      cancel();
      if (currentOwner.current === owner) currentOwner.current = null;
    };
  }, [owner, cancel, requestTail, updateGeometry]);

  // @monaco-editor/react replaces readonly content in a child passive effect.
  // Capture before it, restore after it, and ignore its synthetic scroll events.
  useLayoutEffect(() => {
    cancel();
    if (currentIdentity.current !== identity) {
      currentIdentity.current = identity;
      previousScrollTop.current = currentOwner.current?.editor.getScrollTop() ?? 0;
      followingRef.current = true;
      setShowJump(false);
    }
    updating.current = true;
    snapshot.current = !followingRef.current ? currentOwner.current?.editor.saveViewState() ?? null : null;
  }, [identity, value, owner, running, cancel]);

  useEffect(() => {
    try {
      if (snapshot.current && currentOwner.current === owner) owner?.editor.restoreViewState(snapshot.current);
    } finally {
      previousScrollTop.current = currentOwner.current?.editor.getScrollTop() ?? 0;
      snapshot.current = null;
      updating.current = false;
      updateGeometry();
    }
    requestTail();
  }, [identity, value, owner, running, requestTail, updateGeometry]);

  const focusEditor = useCallback(() => { currentOwner.current?.editor.focus(); }, []);

  const jumpToLatest = useCallback(() => {
    followingRef.current = true;
    currentOwner.current?.editor.focus();
    requestTail();
  }, [requestTail]);

  return { onMount, showJump, scrollbarWidth, jumpToLatest, focusEditor };
}
