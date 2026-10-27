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
import editorWorker from 'monaco-editor/esm/vs/editor/editor.worker.js?worker';
import jsonWorker from 'monaco-editor/esm/vs/language/json/json.worker.js?worker';
import yamlWorker from '../workers/yamlWorker?worker';

// Приложение использует языки: yaml (flow/адаптеры/draft), json (настройки
// рантайма, артефакты), markdown/shell/plaintext (без языковых воркеров).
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

// Точечный импорт вместо корня 'monaco-editor': корень тянет все языковые
// контрибуции (~13 МБ чанк, включая ts.worker). Приложению нужны editor.api +
// базовая подсветка yaml/markdown/shell + json-воркер для json-редакторов.
type MonacoModule = typeof import('monaco-editor/esm/vs/editor/editor.api');

let monacoPromise: Promise<MonacoModule> | null = null;

let monacoReady = false;

/** Синхронная готовность: обёртки рендерят Editor без placeholder-такта. */
export function isMonacoReady(): boolean {
  return monacoReady;
}

/** Гарантирует сконфигурированный локальный monaco (один инстанс на страницу). */
export function ensureMonaco(): Promise<MonacoModule> {
  monacoPromise ??= Promise.all([
    import('monaco-editor/esm/vs/editor/editor.api'),
    // editor-контрибуции (suggest/hover/find/folding…): editor.api их не
    // включает, а без suggestController не откроется автодополнение
    import('monaco-editor/esm/vs/editor/editor.all'),
    import('monaco-editor/esm/vs/basic-languages/yaml/yaml.contribution'),
    import('monaco-editor/esm/vs/basic-languages/markdown/markdown.contribution'),
    import('monaco-editor/esm/vs/basic-languages/shell/shell.contribution'),
    import('monaco-editor/esm/vs/language/json/monaco.contribution'),
  ]).then(([monaco]) => {
    // editor.api не содержит обёртку createWebWorker из editor.main (не тянем
    // все языковые контрибуции ради неё). ESM-воркеры (monaco-worker-manager и
    // языковые) ждут праймер: 'ignore' + createData — воспроизводим 1:1
    // (см. editor.main.js в monaco-editor@0.54)
    const coreCreateWebWorker = monaco.editor.createWebWorker.bind(monaco.editor);
    monaco.editor.createWebWorker = ((options: {
      label?: string;
      createData?: unknown;
      host?: unknown;
      keepIdleModels?: boolean;
    }) => coreCreateWebWorker({
      worker: Promise.resolve(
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
