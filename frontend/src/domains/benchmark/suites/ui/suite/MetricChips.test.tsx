import { render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { MetricChips, metricsChips } from './MetricChips';

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('../wizard/wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

describe('metricsChips', () => {
  it('порядок: время → исходящие → входящие → кэш', () => {
    const chips = metricsChips({ tokIn: 531, tokOut: 1200, tokCached: 99000, durationMs: 65000 });
    expect(chips.map((c) => c.kind)).toEqual(['dur', 'tokOut', 'tokIn', 'tokCached']);
    expect(chips[0]).toMatchObject({ color: '#475569', text: '00:01:05' });
    expect(chips[1]).toMatchObject({ color: '#c41d7f', text: '1.20k' });
    expect(chips[2]).toMatchObject({ color: '#531dab', text: '531' });
    expect(chips[3]).toMatchObject({ color: '#08979c', text: '99.00k' });
  });

  it('тогл «Токены» выключен — остаётся только чип времени', () => {
    const { container } = render(
      <MetricChips metrics={{ tokIn: 531, tokOut: 1200, tokCached: 99000, durationMs: 65000 }} tokens={false} />,
    );
    const chips = container.querySelectorAll('.mchip');
    expect(chips).toHaveLength(1);
    expect(chips[0]!.textContent).toBe('00:01:05');
  });
});
