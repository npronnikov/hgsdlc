export function resolveFullscreenOverlayContainer(doc = typeof document !== 'undefined' ? document : null) {
  if (!doc) {
    return null;
  }
  return doc.fullscreenElement || doc.body || null;
}

export function shouldRenderOverlaysInsideFullscreen(doc = typeof document !== 'undefined' ? document : null) {
  return Boolean(doc?.fullscreenElement);
}
