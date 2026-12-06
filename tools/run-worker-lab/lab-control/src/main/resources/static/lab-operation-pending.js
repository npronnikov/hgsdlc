// Persist original command bytes outside sessionStorage's small string quota.
const database = new Promise((resolve, reject) => {
  const request = indexedDB.open("worker-lab-pending-commands", 1);
  request.onupgradeneeded = () => request.result.createObjectStore("commands", {keyPath: "fingerprint"});
  request.onsuccess = () => resolve(request.result);
  request.onerror = () => reject(request.error);
});

export async function readPending() {
  const db = await database;
  return new Promise((resolve, reject) => {
    const request = db.transaction("commands").objectStore("commands").getAll();
    request.onsuccess = () => resolve(request.result
      .sort((a, b) => a.value.createdAt - b.value.createdAt).map(({fingerprint, value}) => [fingerprint, value]));
    request.onerror = () => reject(request.error);
  });
}

export async function writePending(entries) {
  const db = await database;
  return new Promise((resolve, reject) => {
    const transaction = db.transaction("commands", "readwrite");
    const commands = transaction.objectStore("commands");
    commands.clear();
    for (const [fingerprint, value] of entries) commands.put({fingerprint, value});
    transaction.oncomplete = () => resolve();
    transaction.onabort = () => reject(transaction.error);
    transaction.onerror = () => reject(transaction.error);
  });
}
