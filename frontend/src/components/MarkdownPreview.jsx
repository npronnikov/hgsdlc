import { useMemo } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import MermaidBlock from './code/MermaidBlock.jsx';

export default function MarkdownPreview({ markdown = '', className = '' }) {
  const content = useMemo(() => String(markdown ?? ''), [markdown]);
  const classes = ['markdown-preview', className].filter(Boolean).join(' ');

  return (
    <div className={classes}>
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          code({ inline, node, className: codeClassName, children, ...props }) {
            const languageMatch = /language-([a-z0-9_-]+)/i.exec(codeClassName || '');
            const language = (languageMatch?.[1] || '').toLowerCase();
            const value = String(children ?? '').replace(/\n$/, '');
            const spansMultipleLines = !!(
              node?.position?.start?.line
              && node?.position?.end?.line
              && node.position.end.line > node.position.start.line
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
            return <code className={`human-gate-markdown-inline-code ${codeClassName || ''}`.trim()} {...props}>{value}</code>;
          },
          a({ href, children, ...props }) {
            return (
              <a href={href} target="_blank" rel="noreferrer" {...props}>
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
