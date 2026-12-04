const workerNames = new Map([
  ["dc1/run-0", "worker1"],
  ["dc1/run-1", "worker2"],
  ["dc1/run-2", "worker3"],
  ["dc2/run-0", "worker4"],
  ["dc2/run-1", "worker5"],
  ["dc2/run-2", "worker6"],
]);

export function workerName(id) {
  return workerNames.get(id) ?? id;
}
