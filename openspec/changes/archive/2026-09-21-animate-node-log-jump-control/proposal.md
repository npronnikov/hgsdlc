## Why

The floating jump-to-end button currently appears and disappears abruptly, and its tooltip opens almost immediately on hover. A two-second tooltip delay and subtle transitions will make the control less distracting while users read node logs.

## What Changes

- Show the tooltip after two seconds of continuous hover, with a subtle entrance animation; cancel pending display when the pointer leaves or the control becomes unavailable.
- Animate button visibility with opacity and a 6px vertical offset over 160ms ease-out, following the supplied CSS example.
- Smooth background and border hover changes over 120ms, using colors appropriate to the active theme.
- Keep hidden controls noninteractive, preserve keyboard access while visible, and respect reduced-motion preferences.
- Preserve the existing 32px visual button, 40px click target, scrollbar-relative placement, and scrolling behavior.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `node-log-following`: define delayed tooltip presentation and animated visibility for the existing floating jump control.

## Impact

- Frontend: `NodeLogViewer.tsx`, scoped styles in `styles.css`, component tests and `e2e/ui-tests/node-log-following.spec.ts`.
- Uses the installed Ant Design tooltip; no new dependencies, backend changes, or API changes.
- Builds on the completed, unarchived `fix-node-log-scroll-intent` change already present in the working tree. Its delta should be synced before this change is synced; this proposal adds requirements without replacing that delta.
