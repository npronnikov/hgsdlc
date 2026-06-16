import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildGateDeltaSummary,
  buildGateSummary,
  buildWaitSummary,
  buildWaitTotalSummary,
} from './autonomyTableCopy.js';

describe('autonomy table copy helpers', () => {
  it('formats gate summary copy for one row', () => {
    assert.equal(
      buildGateSummary(0, 0.67),
      'Per run: 0 input, 0.67 approvals',
    );
  });

  it('formats gate delta copy for one row', () => {
    assert.equal(
      buildGateDeltaSummary('0', '+0.67'),
      'Vs previous: 0 input, +0.67 approvals',
    );
  });

  it('formats wait summary copy for one row', () => {
    assert.equal(
      buildWaitSummary('0 min', '6 h 50.67 min'),
      'Per run: 0 min input, 6 h 50.67 min approvals',
    );
  });

  it('formats wait totals copy for one row', () => {
    assert.equal(
      buildWaitTotalSummary('0 min', '61 h 36 min'),
      'Total: 0 min input, 61 h 36 min approvals',
    );
  });
});
