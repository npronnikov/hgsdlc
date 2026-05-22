import { describe, expect, it } from 'vitest';
import { metricsChips } from './MetricChips';

describe('metricsChips', () => {
  it('порядок: исходящие → входящие → кэш → время', () => {
    const chips = metricsChips({ tokIn: 531, tokOut: 1200, tokCached: 99000, durationMs: 65000 });
    expect(chips.map((c) => c.kind)).toEqual(['tokOut', 'tokIn', 'tokCached', 'dur']);
    expect(chips[0]).toMatchObject({ color: '#c41d7f', text: '1.2k' });
    expect(chips[1]).toMatchObject({ color: '#531dab', text: '531' });
    expect(chips[2]).toMatchObject({ color: '#08979c', text: '99.0k' });
    expect(chips[3]).toMatchObject({ color: '#475569', text: '1.1 мин' });
  });
});
