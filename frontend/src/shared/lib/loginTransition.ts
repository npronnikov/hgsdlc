/**
 * Перенос frontend/src/loginTransition.js: модульная глобальная переменная
 * just-logged-in. Используется LoginPage (mark) и AppShell (consume, для
 * «entering»-анимации после логина). Контракт 1:1.
 */
let justLoggedIn = false;

export function markJustLoggedIn(): void {
  justLoggedIn = true;
}

export function consumeJustLoggedIn(): boolean {
  const was = justLoggedIn;
  justLoggedIn = false;
  return was;
}
