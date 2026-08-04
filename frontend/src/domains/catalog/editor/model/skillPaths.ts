/**
 * Хелперы путей для skill-редактора (SKILL.md + дерево ресурсов).
 *
 * Порт дословный из frontend/src/pages/SkillEditor.jsx. Чистые функции, БЕЗ React/api.
 */

import type { SkillFile } from '../model/types';

/** Нормализовать путь (заменить back-slash'и, убрать дублирующие слэши, trailing slash). */
export function normalizePath(raw = ''): string {
  return raw.trim().replace(/\\/g, '/').replace(/\/+/g, '/').replace(/\/$/, '');
}

/** Получить родительский путь ('a/b/c' → 'a/b'). */
export function getParentPath(path: string): string {
  const index = path.lastIndexOf('/');
  return index > 0 ? path.slice(0, index) : '';
}

/** Получить базовое имя ('a/b/c' → 'c'). */
export function getBaseName(path: string): string {
  const index = path.lastIndexOf('/');
  return index >= 0 ? path.slice(index + 1) : path;
}

function pathSegments(path: string): string[] {
  return path.split('/').filter(Boolean);
}

function hasForbiddenSegment(path: string): boolean {
  return pathSegments(path).some((segment) => segment === '.' || segment === '..' || segment === '.git' || segment === '.svn');
}

function isAllowedFilePath(path: string): boolean {
  return path === 'SKILL.md' || path.includes('/');
}

/** Проверка валидности пути (без ведущего /, без back-slash, без forbidden segments). */
export function isValidPath(path: string): boolean {
  return !!path && !path.startsWith('/') && !path.includes('\\') && !hasForbiddenSegment(path);
}

/** Проверка, что путь — допустимый файл (SKILL.md или внутри папки). */
export function isAllowedFile(path: string): boolean {
  return isAllowedFilePath(path);
}

/** Собрать список всех родительских папок из списка файлов. */
export function collectFoldersFromFiles(files: SkillFile[]): string[] {
  const folders = new Set<string>();
  files.forEach((item) => {
    let parent = getParentPath(item.path);
    while (parent) {
      folders.add(parent);
      parent = getParentPath(parent);
    }
  });
  return Array.from(folders).sort((a, b) => a.localeCompare(b));
}
