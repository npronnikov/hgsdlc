# Spec Delta

## ADDED Requirements

### Requirement: Jump control tooltip waits for sustained hover

The floating jump-to-end control SHALL begin displaying its tooltip after two seconds of continuous hover and SHALL reveal it with a subtle entrance animation. Its accessible name and keyboard activation SHALL remain available immediately while the control is visible.

#### Scenario: Sustained hover reveals the tooltip
- **WHEN** the pointer remains over the visible control
- **THEN** the tooltip remains hidden for the first two seconds
- **AND** after that delay its entrance animation begins

#### Scenario: Leaving cancels pending display
- **WHEN** the pointer leaves before the two-second delay expires
- **THEN** the tooltip does not appear from that hover
- **AND** a subsequent hover starts a fresh two-second delay

#### Scenario: Unavailable control cancels tooltip display
- **WHEN** the control hides, is activated, its log identity changes, or the log viewer closes
- **THEN** its open tooltip closes and any pending appearance is cancelled
- **AND** that pending appearance cannot open a tooltip for a hidden control or another log

### Requirement: Jump control visibility transitions are subtle and reversible

The floating jump-to-end control SHALL animate between opacity zero at a 6px downward offset and opacity one at its resting position over 160ms with ease-out timing. It SHALL animate background and border color changes over 120ms with ease-out timing. These effects SHALL preserve its existing visual size, click target, scrollbar-relative placement, editor viewport size, and log-following behavior in the run console and debugger.

#### Scenario: Leaving and reaching the log end
- **WHEN** the user moves away from the end of a scrollable log
- **THEN** the control fades and slides into its resting position
- **WHEN** the user reaches the actual end again
- **THEN** the control fades and slides out without snapping or animating the log scroll position

#### Scenario: A hiding control cannot intercept input
- **WHEN** the control starts hiding
- **THEN** it immediately stops accepting pointer and keyboard activation and leaves the Tab order
- **AND** after the transition it is visually hidden
- **AND** activating the visible control retains the existing return of focus to the log editor

#### Scenario: Rapid visibility reversals settle on current log position
- **WHEN** scrolling reverses the visibility condition before an animation finishes
- **THEN** the transition proceeds from the current visual state toward the latest requested state
- **AND** no stale animation completion hides a control that should be visible

#### Scenario: Hover styling works in both themes
- **WHEN** the visible control is hovered in the light or dark theme
- **THEN** background and border colors transition smoothly with a restrained green accent
- **AND** the arrow and keyboard focus indicator remain distinguishable

### Requirement: Jump control presentation respects reduced motion

When reduced motion is requested, the control and its tooltip SHALL change visibility without motion or fades while retaining the two-second tooltip delay and the same scrolling and interaction behavior.

#### Scenario: Reduced motion preference
- **WHEN** reduced motion is enabled and the control visibility changes or a tooltip delay expires
- **THEN** the requested visual state takes effect without a transition
- **AND** hidden controls and cancelled tooltips remain unavailable
