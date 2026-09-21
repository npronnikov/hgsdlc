# Design

## Context

See `proposal.md` for motivation. `NodeLogViewer.tsx` currently renders the Ant Design tooltip and button only when `showJump` is true. Removing the element immediately prevents an exit transition. The tooltip uses the library's default hover delay (0.1s) and `zoom-big-fast` motion. Installed tooltip sources expose controlled visibility and motion customization.

The existing hook already supplies actual-end visibility and scrollbar width. The button has a 32px face inside a 40px target; `right: scrollbarWidth + 12`, bottom 12px and 4px padding leave the face 16px from the scrollbar and bottom. Controls are portaled to the node tab row.

The completed `fix-node-log-scroll-intent` delta is not yet synced. It defines the current floating control and corrected scroll intent; the main spec still describes the earlier behavior. This change adds presentation requirements on top of that work.

## Goals / Non-Goals

**Goals:** Keep animation state independent of log following, and make tooltip delay and cancellation deterministic across visibility and identity changes.

**Non-Goals:** Alter scroll-following decisions, animate scrolling, redesign the toolbar, or change tooltip behavior elsewhere in the app.

## Decisions

### Retain the button and drive visibility through CSS

Replace conditional presence with a stable control whose visible class follows `showJump`. Transition opacity and translateY using 160ms ease-out. Use delayed `visibility: hidden` on exit and immediate visibility on entry; remove pointer events, keyboard activation, and Tab access immediately on logical hide. Exclude the hidden control from accessibility exposure. If the control itself holds focus when hidden, move focus to the log editor; otherwise do not steal focus. Existing click-to-editor behavior remains intact.

CSS transitions can reverse from the current interpolated state without React timers or stale transition-end callbacks. Immediate unmount was rejected because it cuts off exit animation; timer-based unmount adds unnecessary lifecycle races. The hidden element must not intercept the editor or scrollbar.

### Scope tooltip timing and animation to this control

Keep the existing hover trigger; interpreting the requested delay as continuous mouse hover is a minor assumption. Keyboard naming, focus indication, and activation remain immediate. Use the installed tooltip with controlled open state and a cancellable two-second hover timer owned by the control. Disable the library's additional enter delay when using the owned timer, avoiding two consecutive waits.

Clear the pending timer and close the popup on hover leave, logical hide, activation, run/node/source change, and unmount. Guard callbacks with the current visibility and identity so an obsolete timer cannot reopen it. Fresh hover starts a fresh delay. Preserve the tooltip library's popup-hover handling so the tooltip remains hoverable once open, and allow Escape to dismiss it without retriggering until a fresh hover.

Use a local tooltip motion/class with a restrained opacity/scale entrance around 160ms. Scope overrides to this tooltip's popup, including its portal. Merely setting `mouseEnterDelay={2}` was considered, but retained hidden controls also require explicit cancellation and gating; the owned timer makes those lifecycle rules testable.

### Apply the CSS example within existing geometry and themes

Animate the outer target and apply 120ms background/border transitions to the face. Preserve the 40px target, 32px face, rounded corners, dynamic scrollbar offset, and existing resting position. Treat the example's fixed right offset as illustrative: copying it literally would lose scrollbar-aware placement. Use existing theme tokens for the dark translucent surface and green hover treatment, with an equivalent readable light-theme treatment. Keep the focus-visible outline and active feedback.

Under `prefers-reduced-motion: reduce`, disable button and tooltip motion, including delayed visibility switching; keep the two-second hover delay. This avoids making visibility depend on transition events that may never fire.

## Risks / Trade-offs

- A retained transparent element could block input or remain focusable → disable interaction immediately on hide and assert pointer/Tab behavior during exit as well as afterward.
- Tooltip timers may outlive a log or a visible button → cancel on every lifecycle boundary and test stale callbacks with fake timers.
- Transitioning translation affects position assertions → wait for the resting transform before checking the existing 16px geometry; test intermediate animation states separately in a real browser.
- Tooltip library motion and local CSS may conflict → use one scoped motion path and verify its portal in both themes and reduced-motion mode.
- The main spec predates the floating control → sync the `fix-node-log-scroll-intent` delta before syncing this additive delta; do not overwrite either change's planning artifacts.

## Migration Plan

Implement in the current frontend after the scroll-intent changes, then run focused component and real-Monaco browser tests plus frontend typecheck, lint, and build. Capture the control and tooltip in both themes. No data migration is required. Rollback consists of reverting this change's presentation code while retaining the prior scroll-intent implementation.
