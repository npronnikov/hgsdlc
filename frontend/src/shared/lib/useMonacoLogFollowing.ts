import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { OnMount, Monaco } from '@monaco-editor/react';
import type { editor } from 'monaco-editor';

type Owner = { editor: editor.IStandaloneCodeEditor; monaco: Monaco };

export interface MonacoLogFollowingOptions {
  /** Смена лога (нода/источник): сбрасывает following и геометрию. Опущен — один бесконечный лог. */
  identity?: string;
  /**
   * false — завершённый лог: прыжок к концу однократный, доскролл до дна не
   * возобновляет слежение (нечего ждать). По умолчанию true — живой стрим.
   */
  followWhile?: boolean;
}

/**
 * Follow-tail монако-вьюера лога: слежение за концом, пока пользователь у дна,
 * пауза при скролле вверх, возобновление только у самого дна, jumpToLatest и
 * showJump по геометрии редактора.
 *
 * @monaco-editor/react заменяет readonly-контент в дочернем passive-effect
 * (каждый аппенд меняет value): вью-стейт снимается до замены и
 * восстанавливается после, а синтетические scroll-события замены
 * игнорируются — интент пользователя отделён от геометрии setValue.
 */
export function useMonacoLogFollowing(value: string, options: MonacoLogFollowingOptions = {}) {
  const identity = options.identity;
  const followWhile = options.followWhile !== false;
  const [owner, setOwner] = useState<Owner | null>(null);
  const currentOwner = useRef<Owner | null>(null);
  const currentIdentity = useRef(identity);
  const followingRef = useRef(true);
  const runningRef = useRef(followWhile);
  const [showJump, setShowJump] = useState(false);
  const [scrollbarWidth, setScrollbarWidth] = useState(0);
  const updating = useRef(false);
  const moving = useRef(false);
  const frame = useRef<number | null>(null);
  const snapshot = useRef<editor.ICodeEditorViewState | null>(null);
  const previousScrollTop = useRef(0);

  useLayoutEffect(() => { runningRef.current = followWhile; }, [followWhile]);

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
        // Открытие/прыжок в завершённом логе — движение однократное.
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
        // Даже игнорируемые программные события задают точку отсчёта следующего движения.
        previousScrollTop.current = top;
        updateGeometry();
        const layout = instance.getLayoutInfo();
        const resized = layout.height !== previousLayout.height || layout.width !== previousLayout.width;
        previousLayout = layout;
        // Сбросы модели и клампинг от layout — не ручной скролл. Публичный scroll-event
        // монако не сообщает heightChanged вьюпорта.
        if (resized || updating.current || moving.current || event.scrollHeightChanged || !event.scrollTopChanged) return;
        const height = layout.height;
        if (height <= 0 || delta === 0) return;
        // Доскролл до самого конца может возобновить слежение, но никогда не прыгает.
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
        // Layout и его клампнутый скролл приходят одним батчем. Держим старые
        // размеры до конца батча, но не до следующего скролла пользователя.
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

  // @monaco-editor/react заменяет readonly-контент в дочернем passive-effect.
  // Снимаем вью-стейт до, восстанавливаем после, синтетический скролл игнорируем.
  useLayoutEffect(() => {
    cancel();
    if (identity !== undefined && currentIdentity.current !== identity) {
      currentIdentity.current = identity;
      previousScrollTop.current = currentOwner.current?.editor.getScrollTop() ?? 0;
      followingRef.current = true;
      setShowJump(false);
    }
    updating.current = true;
    snapshot.current = !followingRef.current ? currentOwner.current?.editor.saveViewState() ?? null : null;
  }, [identity, value, owner, followWhile, cancel]);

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
  }, [identity, value, owner, followWhile, requestTail, updateGeometry]);

  const focusEditor = useCallback(() => { currentOwner.current?.editor.focus(); }, []);

  const jumpToLatest = useCallback(() => {
    followingRef.current = true;
    currentOwner.current?.editor.focus();
    requestTail();
  }, [requestTail]);

  return { onMount, showJump, scrollbarWidth, jumpToLatest, focusEditor };
}
