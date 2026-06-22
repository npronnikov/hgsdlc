import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  resolveFullscreenOverlayContainer,
  shouldRenderOverlaysInsideFullscreen,
} from './fullscreenOverlays.js';

describe('fullscreen overlay helpers', () => {
  it('prefers the active fullscreen element as overlay container', () => {
    const fullscreenElement = { nodeName: 'SECTION' };
    const body = { nodeName: 'BODY' };

    assert.equal(
      resolveFullscreenOverlayContainer({ fullscreenElement, body }),
      fullscreenElement,
    );
  });

  it('falls back to body outside fullscreen mode', () => {
    const body = { nodeName: 'BODY' };

    assert.equal(
      resolveFullscreenOverlayContainer({ fullscreenElement: null, body }),
      body,
    );
  });

  it('signals that overlays must stay inside the fullscreen subtree', () => {
    assert.equal(
      shouldRenderOverlaysInsideFullscreen({ fullscreenElement: { nodeName: 'SECTION' }, body: {} }),
      true,
    );
    assert.equal(
      shouldRenderOverlaysInsideFullscreen({ fullscreenElement: null, body: {} }),
      false,
    );
  });
});
