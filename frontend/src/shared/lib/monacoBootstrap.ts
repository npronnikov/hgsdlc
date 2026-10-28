/**
 * Инициализация Monaco: локальный ленивый бандл вместо CDN. Инсталляции HGSDLC
 * живут за корпоративными прокси без доступа к jsdelivr — редакторы не должны
 * зависеть от внешнего CDN; версионный дрейф editor/worker невозможен.
 *
 * MonacoEnvironment задаётся при загрузке модуля (до первого воркера), сам
 * monaco-editor грузится динамически в ensureMonaco() — он попадает в отдельный
 * чанк и не утяжеляет входной бандл. loader.config вызывается ДО первого
 * loader.init() у Editor (обёртки MonacoEditor/MonacoDiffEditor ждут готовности).
 */

import { loader } from '@monaco-editor/react';
import editorWorker from 'monaco-editor/editor/editor.worker.js?worker';
import jsonWorker from 'monaco-editor/languages/features/json/json.worker.js?worker';
import yamlWorker from '../workers/yamlWorker?worker';

// 'yaml' обслуживает monaco-yaml (схемы адаптеров — settings/lib).
self.MonacoEnvironment = {
  getWorker(_moduleId: string, label: string): Worker {
    if (label === 'yaml') {
      return new yamlWorker();
    }
    if (label === 'json') {
      return new jsonWorker();
    }
    return new editorWorker();
  },
};

// Точечный импорт вместо корня 'monaco-editor': корень тянет все языки.
// Приложению нужны editor + editor features и языки просмотра файлов.
type MonacoModule = typeof import('monaco-editor/editor');

let monacoPromise: Promise<MonacoModule> | null = null;

let monacoReady = false;

/** Синхронная готовность: обёртки рендерят Editor без placeholder-такта. */
export function isMonacoReady(): boolean {
  return monacoReady;
}

/** Гарантирует сконфигурированный локальный monaco (один инстанс на страницу). */
export function ensureMonaco(): Promise<MonacoModule> {
  monacoPromise ??= Promise.all([
    import('monaco-editor/editor'),
    // editor-контрибуции (suggest/hover/find/folding…) подключаются явно.
    import('monaco-editor/features/register.all'),
    import('monaco-editor/languages/definitions/yaml/register'),
    import('monaco-editor/languages/definitions/markdown/register'),
    import('monaco-editor/languages/definitions/shell/register'),
    import('monaco-editor/languages/definitions/javascript/register'),
    import('monaco-editor/languages/definitions/typescript/register'),
    import('monaco-editor/languages/definitions/java/register'),
    import('monaco-editor/languages/definitions/python/register'),
    import('monaco-editor/languages/definitions/xml/register'),
    import('monaco-editor/languages/definitions/html/register'),
    import('monaco-editor/languages/definitions/css/register'),
    import('monaco-editor/languages/definitions/scss/register'),
    import('monaco-editor/languages/definitions/sql/register'),
    import('monaco-editor/languages/definitions/go/register'),
    import('monaco-editor/languages/definitions/rust/register'),
    import('monaco-editor/languages/features/json/register.js'),
  ]).then(([monaco]) => {
    // Встроенные языки 0.56 уже передают подготовленный worker. Путь для
    // monaco-yaml через monaco-worker-manager@2 всё ещё передаёт label и
    // createData, поэтому для него создаём и инициализируем worker здесь.
    const coreCreateWebWorker = monaco.editor.createWebWorker.bind(monaco.editor);
    monaco.editor.createWebWorker = ((options: {
      worker?: Promise<Worker>;
      label?: string;
      createData?: unknown;
      host?: unknown;
      keepIdleModels?: boolean;
    }) => coreCreateWebWorker({
      worker: options.worker ?? Promise.resolve(
        self.MonacoEnvironment!.getWorker!('workerMain.js', options.label ?? 'monaco-editor-worker') as Worker,
      ).then((worker) => {
        const live = worker as Worker;
        live.postMessage('ignore');
        live.postMessage(options.createData);
        return live;
      }),
      host: options.host,
      keepIdleModels: options.keepIdleModels,
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
    } as any)) as typeof monaco.editor.createWebWorker;

    loader.config({ monaco });
    // window.monaco — как в AMD-эпохе: консольная отладка (модели, маркеры)
    // и совместимость с плагинами, ожидающими глобальный инстанс
    (self as { monaco?: unknown }).monaco = monaco;
    monacoReady = true;
    return monaco;
  });
  return monacoPromise;
}
