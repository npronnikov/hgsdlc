/**
 * parse/serialize markdown-frontmatter для SKILL.md.
 * Перенос из SkillEditor.jsx: монако-предпросмотр использует splitMarkdownFrontmatter
 * (общий lib-хелпер) для разделения frontmatter и тела; здесь — editor-specific адаптеры.
 *
 * parseEditorPreview(markdown) → { frontmatter, body } — используется в превью Monaco.
 * wrapFrontmatterBlock(frontmatter) → строка вида "---\n…\n---" для блока <pre>.
 *
 * Чистые функции, БЕЗ React/api.
 */

import { splitMarkdownFrontmatter, type SplitFrontmatterResult } from '../../lib/frontmatter';

/** Обёрнуть фронтматтер в YAML-блок "---\n…\n---" (для превью). Порт `\`---\n${frontmatter}\n---\``. */
export function wrapFrontmatterBlock(frontmatter: string | null): string | null {
  if (!frontmatter) return null;
  return `---\n${frontmatter}\n---`;
}

/** Распарсить markdown на frontmatter + body для редактора SKILL.md. */
export function parseEditorPreview(markdown: string): SplitFrontmatterResult {
  return splitMarkdownFrontmatter(markdown);
}
