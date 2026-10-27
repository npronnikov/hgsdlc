/**
 * MonacoEditor / MonacoDiffEditor — обёртки над @monaco-editor/react.
 *
 * Каждая ждёт ensureMonaco() и только потом монтирует Editor: loader.config с
 * локальным бандлом обязан сработать до первого loader.init(), иначе редактор
 * уйдёт на CDN. Placeholder держит высоту, чтобы монтирование не прыгало
 * layout'ом. Все редакторы приложения идут через эти обёртки — прямой импорт
 * '@monaco-editor/react' в доменах запрещён.
 */

import { useEffect, useState } from 'react';

import Editor, { DiffEditor } from '@monaco-editor/react';

import { ensureMonaco, isMonacoReady } from '@shared/lib/monacoBootstrap';

type EditorProps = React.ComponentProps<typeof Editor>;
type DiffEditorProps = React.ComponentProps<typeof DiffEditor>;

function useMonacoReady(): boolean {
  // Первый рендер может пройти до загрузки чанка: подписка на обещание
  // переворачивает состояние, пока показан placeholder той же высоты
  const [, forceUpdate] = useState(0);
  useEffect(() => {
    let cancelled = false;
    void ensureMonaco().then(() => {
      if (!cancelled && !isMonacoReady()) {
        forceUpdate((n) => n + 1);
      }
    });
    return () => {
      cancelled = true;
    };
  }, []);
  return isMonacoReady();
}

function MonacoPlaceholder({ height }: { height?: string | number }): JSX.Element {
  return <div className="mono" style={{ height: height ?? 300 }} aria-hidden="true" />;
}

export function MonacoEditor(props: EditorProps): JSX.Element {
  const ready = useMonacoReady();
  if (!ready) {
    return <MonacoPlaceholder height={props.height} />;
  }
  return <Editor {...props} />;
}

export function MonacoDiffEditor(props: DiffEditorProps): JSX.Element {
  const ready = useMonacoReady();
  if (!ready) {
    return <MonacoPlaceholder height={props.height} />;
  }
  return <DiffEditor {...props} />;
}
