/**
 * Детектор языка файла по расширению. Перенесено из 4 копий v1:
 * utils/benchmarkLabFormat.js, components/code/gateCodeDataSource.js,
 * components/ArtifactViewer.jsx (мёртвый), components/run/NodeDetailPanel.jsx.
 * Чистая функция — без React и без сети.
 */
export type DetectedLanguage =
  | 'markdown'
  | 'yaml'
  | 'json'
  | 'javascript'
  | 'typescript'
  | 'java'
  | 'python'
  | 'plaintext';

export function detectLanguage(path: string | null | undefined): DetectedLanguage {
  const p = String(path || '').toLowerCase();
  if (p.endsWith('.md') || p.endsWith('.markdown')) return 'markdown';
  if (p.endsWith('.yml') || p.endsWith('.yaml')) return 'yaml';
  if (p.endsWith('.json')) return 'json';
  if (p.endsWith('.js') || p.endsWith('.jsx')) return 'javascript';
  if (p.endsWith('.ts') || p.endsWith('.tsx')) return 'typescript';
  if (p.endsWith('.java')) return 'java';
  if (p.endsWith('.py')) return 'python';
  return 'plaintext';
}
