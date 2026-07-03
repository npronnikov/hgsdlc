import { describe, it, expect } from 'vitest';
import { encodeBase64 } from './base64.js';

describe('encodeBase64', () => {
  it('кодирует ASCII', () => {
    expect(encodeBase64('hello')).toBe(btoa('hello'));
  });
  it('кодирует UTF-8 (кириллица) без потерь', () => {
    const src = 'Привет, мир\n';
    // декодируем обратно через TextDecoder на байтах atob
    const bytes = Uint8Array.from(atob(encodeBase64(src)), (c) => c.charCodeAt(0));
    expect(new TextDecoder().decode(bytes)).toBe(src);
  });
});
