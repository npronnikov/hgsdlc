import { render } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { MarkdownPreview } from './MarkdownPreview';

describe('MarkdownPreview', () => {
  it('рендерит таблицу внутри обёртки .markdown-table-scroll', () => {
    const markdown = '| Колонка A | Колонка B |\n| --- | --- |\n| 1 | 2 |\n';
    const { container } = render(<MarkdownPreview markdown={markdown} />);

    const wrapper = container.querySelector('.markdown-table-scroll');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.querySelector('table')).not.toBeNull();
    // Обёртка находится внутри корня .markdown-preview, а не снаружи.
    expect(container.querySelector('.markdown-preview')?.contains(wrapper)).toBe(true);
  });

  it('не создаёт обёртку .markdown-table-scroll без таблиц в Markdown', () => {
    const { container } = render(<MarkdownPreview markdown="Обычный текст без таблиц." />);
    expect(container.querySelector('.markdown-table-scroll')).toBeNull();
  });
});
