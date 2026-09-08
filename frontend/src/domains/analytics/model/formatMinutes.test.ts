import { describe, expect, it } from 'vitest';
import { formatMinutes } from './formatMinutes';

describe('formatMinutes', () => {
  it.each([
    [2.8, '2.48'], [2.1, '2.06'], [0, '0.00'], [7.5, '7.30'],
    [2.999, '3.00'], [65.5, '65.30'],
    [2 / 60, '0.02'], [169 / 60, '2.49'], [171 / 60, '2.51'],
    [null, '—'], [undefined, '—'], [NaN, '—'],
  ])('formats %s as %s', (value, expected) => {
    expect(formatMinutes(value)).toBe(expected);
  });
});
