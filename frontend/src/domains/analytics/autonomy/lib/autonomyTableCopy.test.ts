import { describe, it, expect } from 'vitest';

import {
  buildGateDeltaSummary,
  buildGateSummary,
  buildWaitSummary,
  buildWaitTotalSummary,
} from './autonomyTableCopy';

describe('autonomy table copy helpers', () => {
  it('formats gate summary copy for one row', () => {
    expect(buildGateSummary('0', '0.67')).toBe('Per run: 0 input, 0.67 approvals');
  });

  it('formats gate delta copy for one row', () => {
    expect(buildGateDeltaSummary('0', '+0.67')).toBe('Vs previous: 0 input, +0.67 approvals');
  });

  it('formats wait summary copy for one row', () => {
    expect(buildWaitSummary('0 min', '6 h 50.67 min')).toBe(
      'Per run: 0 min input, 6 h 50.67 min approvals',
    );
  });

  it('formats wait totals copy for one row', () => {
    expect(buildWaitTotalSummary('0 min', '61 h 36 min')).toBe(
      'Total: 0 min input, 61 h 36 min approvals',
    );
  });
});
