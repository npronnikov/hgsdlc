import { describe, it } from 'vitest';

// В v1 (frontend/src/utils/fullscreenOverlays.js) существовали чистые функции
//   resolveFullscreenOverlayContainer({ fullscreenElement, body })
//   shouldRenderOverlaysInsideFullscreen({ fullscreenElement, body })
// В v2 их НЕ перенесли как отдельный модуль: единственный потребитель (useFullscreen)
// инлайн-читает document.fullscreenElement напрямую, без посредников.
// Тест-кейсы перенесены как test.skip для сохранения истории и явной фиксации разрыва.
// Если позже resurrect'нут отдельный fullscreenOverlays.ts — снять skip и проверить assertions.

describe.skip('fullscreen overlay helpers (в v1 было, в v2 не перенесено)', () => {
  it('prefers the active fullscreen element as overlay container', () => {
    // resolveFullscreenOverlayContainer({ fullscreenElement, body }) === fullscreenElement
  });

  it('falls back to body outside fullscreen mode', () => {
    // resolveFullscreenOverlayContainer({ fullscreenElement: null, body }) === body
  });

  it('signals that overlays must stay inside the fullscreen subtree', () => {
    // shouldRenderOverlaysInsideFullscreen({ fullscreenElement: {...}, body: {} }) === true
    // shouldRenderOverlaysInsideFullscreen({ fullscreenElement: null, body: {} }) === false
  });
});
