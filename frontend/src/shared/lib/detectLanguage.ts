/**
 * Детектор языка файла по расширению. Перенесено из копий v1:
 * components/code/gateCodeDataSource.js,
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
  | 'xml'
  | 'html'
  | 'css'
  | 'scss'
  | 'sql'
  | 'shell'
  | 'go'
  | 'rust'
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
  if (p.endsWith('.xml') || p.endsWith('.svg')) return 'xml';
  if (p.endsWith('.html') || p.endsWith('.htm')) return 'html';
  if (p.endsWith('.css')) return 'css';
  if (p.endsWith('.scss')) return 'scss';
  if (p.endsWith('.sql')) return 'sql';
  if (p.endsWith('.sh')) return 'shell';
  if (p.endsWith('.go')) return 'go';
  if (p.endsWith('.rs')) return 'rust';
  return 'plaintext';
}
