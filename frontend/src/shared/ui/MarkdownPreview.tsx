import { useMemo, type ComponentPropsWithoutRef, type ReactNode } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { MermaidBlock } from './MermaidBlock';
import { MarkdownTable } from './MarkdownTable';

/**
 * Перенос frontend/src/components/MarkdownPreview.jsx. MermaidBlock подключается
 * через shared (ленивая инициализация mermaid preserved). Контракт 1:1.
 */

interface CodeProps extends Omit<ComponentPropsWithoutRef<'code'>, 'children'> {
  inline?: boolean;
  node?: { position?: { start?: { line?: number }; end?: { line?: number } } };
  children?: ReactNode;
}

export interface MarkdownPreviewProps {
  markdown?: string;
  className?: string;
}

export function MarkdownPreview({ markdown = '', className = '' }: MarkdownPreviewProps): JSX.Element {
  const content = useMemo(() => String(markdown ?? ''), [markdown]);
  const classes = ['markdown-preview', className].filter(Boolean).join(' ');

  return (
    <div className={classes}>
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          code({ inline, node, className: codeClassName, children, ...props }: CodeProps) {
            const languageMatch = /language-([a-z0-9_-]+)/i.exec(codeClassName || '');
            const language = (languageMatch?.[1] || '').toLowerCase();
            const value = String(children ?? '').replace(/\n$/, '');
            const spansMultipleLines = Boolean(
              node?.position?.start?.line
                && node?.position?.end?.line
                && node.position.end.line > node.position.start.line,
            );
            const isInlineCode = inline === true || (inline == null && !codeClassName && !spansMultipleLines);

            if (!isInlineCode && language === 'mermaid') {
              return <MermaidBlock chart={value} />;
            }
            if (!isInlineCode) {
              return (
                <pre className="human-gate-markdown-code">
                  <code className={codeClassName} {...props}>{value}</code>
                </pre>
              );
            }
            return (
              <code
                className={`human-gate-markdown-inline-code ${codeClassName || ''}`.trim()}
                {...props}
              >
                {value}
              </code>
            );
          },
          table: MarkdownTable,
          // eslint-disable-next-line @typescript-eslint/no-explicit-any
          a({ href, children, ...props }: any) {
            return (
              <a href={href} target="_blank" rel="noreferrer" {...props as ComponentPropsWithoutRef<'a'>}>
                {children}
              </a>
            );
          },
        }}
      >
        {content}
      </ReactMarkdown>
    </div>
  );
}
