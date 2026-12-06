/** Карточки быстрого старта: ключи i18n заголовка, описания и текста задачи. */
export interface QuickPrompt {
  id: string;
  titleKey: string;
  descriptionKey: string;
  textKey: string;
}

export const QUICK_PROMPTS: readonly QuickPrompt[] = ['explore', 'fixBug', 'plan', 'tests', 'mockup'].map((id) => ({
  id,
  titleKey: `repoChat.prompts.${id}.title`,
  descriptionKey: `repoChat.prompts.${id}.description`,
  textKey: `repoChat.prompts.${id}.text`,
}));

/** Первая непустая строка — заголовок чата в списке. */
export function chatDisplayTitle(title: string | null | undefined, fallback: string): string {
  const line = (title ?? '').split('\n').map((item) => item.trim()).find((item) => item.length > 0);
  return line || fallback;
}
