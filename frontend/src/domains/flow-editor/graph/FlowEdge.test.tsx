/**
 * Перенос frontend/src/components/flow/FlowEdge.test.jsx.
 *
 * v1-контракт 1:1: для двух параллельных backward-рёбер (parallelEdgeIndex 0/1)
 * компонент должен рендерить два разных пути (loop-back geometry), не одинаковых.
 *
 * ReactFlow здесь замокирован заглушками, чтобы тестировать только нашу логику
 * построения пути (buildLoopBackPath) — без реального DOM-react-flow.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import type { FC, ReactNode } from 'react';
import { Position } from 'reactflow';

import { FlowEdge } from './FlowEdge';

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  type BaseEdgeProps = { id?: string; path?: string };
  type EdgeLabelRendererProps = { children?: ReactNode };
  const BaseEdge: FC<BaseEdgeProps> = ({ id, path }) => (
    <span data-testid={id} data-path={path} />
  );
  const EdgeLabelRenderer: FC<EdgeLabelRendererProps> = ({ children }) => <>{children}</>;
  return {
    ...actual,
    BaseEdge,
    EdgeLabelRenderer,
    getSmoothStepPath: () => ['M 0,0 L 1,1', 0, 0],
  };
});

function renderBackwardEdge(id: string, parallelEdgeIndex: number): void {
  render(
    <FlowEdge
      id={id}
      source="node-a"
      target="node-b"
      sourceX={360}
      sourceY={120}
      targetX={120}
      targetY={120}
      sourcePosition={Position.Right}
      targetPosition={Position.Left}
      markerEnd="url(#arrow)"
      data={{
        label: id,
        parallelEdgeIndex,
        parallelEdgeCount: 2,
      }}
    />,
  );
}

describe('FlowEdge', () => {
  it('renders parallel backward loops with separate paths', () => {
    renderBackwardEdge('first-loop', 0);
    renderBackwardEdge('second-loop', 1);

    const firstPath = screen.getByTestId('first-loop').dataset.path;
    const secondPath = screen.getByTestId('second-loop').dataset.path;

    expect(firstPath).toBeTruthy();
    expect(secondPath).toBeTruthy();
    expect(secondPath).not.toBe(firstPath);
  });
});
