/**
 * Чистые утилиты вида «дерево» и package для вида «список» панели изменённых файлов.
 * Дерево строится на клиенте из уже приходящего плоского набора CodeChange —
 * без бэкенда и без lazy-загрузки. Модель не зависит от API/React.
 */

import type { CodeChange } from './types';
import { normalizePath } from './codeReview';

/** Узел дерева изменённых файлов: каталог (с children) или лист-файл (с change). */
export interface ChangedTreeNode {
  /** Путь внутри репозитория (без алиас-префикса); для схлопнутой цепочки — путь deepest-каталога. */
  path: string;
  kind: 'dir' | 'file';
  /** Отображаемое имя: имя каталога (схлопнутые цепочки — через '/', напр. `src/main/java`) или имя файла. */
  name: string;
  /** Только для листьев — соответствующая запись изменения. */
  change?: CodeChange;
  children?: ChangedTreeNode[];
}

/** Путь файла внутри репозитория: repo_path либо path без алиас-префикса группы/репо. */
function repoRelativePath(change: CodeChange, groupAlias: string): string {
  const repoPath = typeof change.repo_path === 'string' ? normalizePath(change.repo_path).replace(/^\/+/, '') : '';
  if (repoPath) return repoPath;
  const alias = change.repo_alias || groupAlias || '';
  const prefix = alias ? `${alias}/` : '';
  const path = normalizePath(change.path || '');
  if (prefix && path.startsWith(prefix)) return path.slice(prefix.length);
  return path;
}

/**
 * «package» для режима «список»: каталог-происхождение файла внутри репозитория
 * (путь без имени файла, со слэсом на конце). Для файла в корне репо — пустая строка.
 */
export function changedFilePackage(change: CodeChange, groupAlias = ''): string {
  const rel = repoRelativePath(change, groupAlias);
  const idx = rel.lastIndexOf('/');
  return idx >= 0 ? rel.slice(0, idx + 1) : '';
}

interface MutableDir {
  path: string;
  name: string;
  dirs: Map<string, MutableDir>;
  files: Array<{ path: string; name: string; change: CodeChange }>;
}

function makeDir(path: string, name: string): MutableDir {
  return { path, name, dirs: new Map(), files: [] };
}

function compareNames(a: string, b: string): number {
  return a.toLowerCase().localeCompare(b.toLowerCase());
}

// Каталоги первыми (по алфавиту), затем файлы (по алфавиту) — как sortTreeNodes в CodeFileTree.
function toChildNodes(dir: MutableDir): ChangedTreeNode[] {
  const nodes: ChangedTreeNode[] = [];
  const dirs = [...dir.dirs.values()].sort((a, b) => compareNames(a.name, b.name));
  for (const child of dirs) {
    nodes.push(collapseDir(child));
  }
  const files = [...dir.files].sort((a, b) => compareNames(a.name, b.name));
  for (const file of files) {
    nodes.push({ path: file.path, kind: 'file', name: file.name, change: file.change });
  }
  return nodes;
}

// Схлопывание одноузловых цепочек каталогов (Bitbucket/IntelliJ-подобно): каталог,
// единственный содержимый элемент которого — другой каталог, объединяется с ним
// (напр. `src/main/java`). Цепочка останавливается на каталоге с файлами или ветвлением.
function collapseDir(dir: MutableDir): ChangedTreeNode {
  let name = dir.name;
  let current = dir;
  while (current.files.length === 0 && current.dirs.size === 1) {
    const only = [...current.dirs.values()][0];
    if (!only) break;
    name = `${name}/${only.name}`;
    current = only;
  }
  return { path: current.path, kind: 'dir', name, children: toChildNodes(current) };
}

/**
 * Плоский набор изменений → иерархия каталогов только из изменённых файлов:
 * промежуточные каталоги — лишь путь к листьям, неизменённых файлов в дереве нет,
 * каждый файл ровно в одном листе. Алиас-префикс и repo_path учитываются.
 */
export function buildChangedTree(changes: CodeChange[], groupAlias = ''): ChangedTreeNode[] {
  if (!Array.isArray(changes) || changes.length === 0) return [];
  const root = makeDir('', '');
  const seen = new Set<string>();
  for (const change of changes) {
    const rel = repoRelativePath(change, groupAlias);
    if (!rel || seen.has(rel)) continue;
    seen.add(rel);
    const segments = rel.split('/').filter(Boolean);
    if (segments.length === 0) continue;
    let dir = root;
    for (const segment of segments.slice(0, -1)) {
      let child = dir.dirs.get(segment);
      if (!child) {
        child = makeDir(`${dir.path ? `${dir.path}/` : ''}${segment}`, segment);
        dir.dirs.set(segment, child);
      }
      dir = child;
    }
    const fileName = segments[segments.length - 1];
    if (!fileName) continue;
    dir.files.push({ path: rel, name: fileName, change });
  }
  return toChildNodes(root);
}
