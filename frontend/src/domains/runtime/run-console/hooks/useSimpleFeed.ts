import { useLayoutEffect, useRef } from 'react';

// The summary and the new log arrive separately. Reserve only the distance already
// scrolled so a shorter intermediate layout cannot clamp the viewport to the top.
export function useSimpleFeed(enabled: boolean, sharedFeed?: React.RefObject<HTMLDivElement>) {
  const localFeed = useRef<HTMLDivElement>(null);
  const feed = sharedFeed ?? localFeed;
  const column = useRef<HTMLDivElement>(null);
  const reading = useRef(0);

  useLayoutEffect(() => {
    const viewport = feed.current;
    const content = column.current;
    if (!enabled || !viewport || !content) return;

    let applied = viewport.scrollTop;
    let showingMessages = false;
    const reserve = (top: number) => viewport.style.setProperty('--reading-offset', top + 'px');
    const onScroll = () => {
      if (viewport.scrollTop === applied) return;
      applied = reading.current = Math.max(0, viewport.scrollTop);
      if (!showingMessages) reserve(applied);
    };
    const restore = () => {
      if (!viewport.clientHeight) return;
      // The chat uses the natural height of the feed. A new message may already
      // have scrolled it in this frame, before the scroll event is delivered.
      if (content.querySelector('.simple-history:not([hidden]) .assistant-messages[data-has-messages]')) {
        if (!showingMessages && viewport.scrollTop === applied) viewport.scrollTop = reading.current;
        if (!showingMessages) reserve(0);
        showingMessages = true;
        applied = reading.current = viewport.scrollTop;
        return;
      }
      if (showingMessages) {
        // Switching to an empty thread must not reserve the old chat's height.
        showingMessages = false;
        reading.current = viewport.scrollTop;
      }
      // If the new screen is much shorter, keep its last few lines in view
      // instead of showing an empty page. Retain the requested offset as it grows.
      const top = Math.min(reading.current, Math.max(0, content.offsetHeight - 64));
      reserve(top);
      if (viewport.scrollTop !== top) viewport.scrollTop = top;
      applied = viewport.scrollTop;
    };

    restore();
    const observer = new ResizeObserver(restore);
    observer.observe(content);
    observer.observe(viewport);
    viewport.addEventListener('scroll', onScroll);
    return () => {
      observer.disconnect();
      viewport.removeEventListener('scroll', onScroll);
    };
  }, [enabled, feed]);

  return { feed, column };
}
