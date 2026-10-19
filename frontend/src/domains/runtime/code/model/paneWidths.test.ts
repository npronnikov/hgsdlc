import { describe, expect, it } from 'vitest';
import { discussionPaneWidth, filePaneWidth } from './paneWidths';
describe('bounded gate auxiliary panes', () => {
  it('reserves usable code and file widths at every desktop resize limit', () => {
    for (const available of [900, 1000, 1440]) {
      const discussion = discussionPaneWidth(available, 600, true);
      const files = filePaneWidth(available - discussion, 640);
      expect(available - discussion - files).toBeGreaterThanOrEqual(240);
      expect(files).toBeGreaterThanOrEqual(180);
    }
  });
  it('uses the measured narrow container width for a bounded discussion overlay', () => {
    expect(discussionPaneWidth(390, 600, true)).toBe(390);
    expect(discussionPaneWidth(720, 600, true)).toBe(720);
  });
});
