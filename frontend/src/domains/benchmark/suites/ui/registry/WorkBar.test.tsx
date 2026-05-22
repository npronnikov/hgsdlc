/**
 * Смоук WorkBar hero-режима: квадрат кликабелен и доступен с клавиатуры, но
 * нативного title на нём нет — единственный слой подсказки это AntD Tooltip
 * сегмента (двойной тултип уже чинился в AxStrip).
 */

import { fireEvent, render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { WorkBar } from './WorkBar';
import type { SuiteShape } from '../../model/types';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

const SHAPE: SuiteShape = { variants: 2, tasks: 3 };

describe('WorkBar', () => {
  it('квадрат без нативного title, клик открывает клетку', () => {
    const onSquareClick = vi.fn();
    const { container } = render(
      <WorkBar
        status="running"
        shape={SHAPE}
        byCand={[2, 1]}
        doneCount={3}
        onSquareClick={onSquareClick}
        squareTitle={(_ordinal, taskIndex) => `task-${taskIndex}`}
      />,
    );

    const squares = container.querySelectorAll('.sq');
    expect(squares.length).toBe(SHAPE.variants * SHAPE.tasks);
    const sq = squares[4]! as HTMLElement;
    expect(sq.getAttribute('title')).toBeNull();
    expect(sq.getAttribute('aria-label')).toBe('task-1');
    fireEvent.click(sq);
    expect(onSquareClick).toHaveBeenCalledWith(1, 1);
  });
});
