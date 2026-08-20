/**
 * base64-кодирование строки через UTF-8 байты (TextEncoder + btoa).
 * Перенос frontend/src/components/code/base64.js — 1:1.
 */
export function encodeBase64(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary);
}
