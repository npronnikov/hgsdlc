let justLoggedIn = false;

export function markJustLoggedIn() {
  justLoggedIn = true;
}

export function consumeJustLoggedIn() {
  const was = justLoggedIn;
  justLoggedIn = false;
  return was;
}
