/** Widths reserve editor space and use the actual surface, including compact containers. */
export function discussionPaneWidth(available: number, requested: number, filesVisible: boolean): number {
  if (available < 900) return available;
  const maximum = Math.max(0, available - 280 - (filesVisible ? 180 : 0) - 10);
  return Math.min(Math.max(260, requested), 600, maximum);
}
export function filePaneWidth(available: number, requested: number): number {
  const maximum = Math.max(0, available - 240 - 5);
  return Math.min(Math.max(Math.min(180, maximum), requested), 640, maximum);
}
