/// <reference types="vite/client" />

// Side-effect языковые контрибуции monaco: у вложенных путей нет .d.ts
declare module 'monaco-editor/esm/vs/basic-languages/yaml/yaml.contribution';
declare module 'monaco-editor/esm/vs/basic-languages/markdown/markdown.contribution';
declare module 'monaco-editor/esm/vs/basic-languages/shell/shell.contribution';
declare module 'monaco-editor/esm/vs/language/json/monaco.contribution';
declare module 'monaco-editor/esm/vs/editor/editor.all';
