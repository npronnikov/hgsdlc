import type { ComponentPropsWithoutRef } from 'react';

type MarkdownTableProps = ComponentPropsWithoutRef<'table'> & { node?: unknown };

export function MarkdownTable({ node: _node, children, ...props }: MarkdownTableProps): JSX.Element {
  return (
    <div className="markdown-table-scroll">
      <table {...props}>{children}</table>
    </div>
  );
}
