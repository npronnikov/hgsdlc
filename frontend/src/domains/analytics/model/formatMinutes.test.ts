import { describe, expect, it } from 'vitest';
import { formatMinutes } from './formatMinutes';

describe('formatMinutes', () => {
  it.each([
    [2.8, '00:02:48'], [2.1, '00:02:06'], [0, '00:00:00'], [7.5, '00:07:30'],
    [2.999, '00:03:00'], [65.5, '01:05:30'],
    [2 / 60, '00:00:02'], [169 / 60, '00:02:49'], [171 / 60, '00:02:51'],
    [1500, '25:00:00'], [59.999, '01:00:00'], [-1, '—'], [null, '—'], [undefined, '—'], [NaN, '—'],
  ])('formats %s as %s', (value, expected) => {
    expect(formatMinutes(value)).toBe(expected);
  });
});
