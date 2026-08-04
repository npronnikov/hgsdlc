/**
 * Перенос frontend/src/utils/ensureCryptoRandomUUID.js: polyfill crypto.randomUUID
 * на случай отсутствия нативной реализации. Контракт 1:1.
 */
type CryptoWithRandomUUID = typeof crypto & { randomUUID?: () => string };

function fallbackUuidFromGetRandomValues(cryptoObject: CryptoWithRandomUUID): () => string {
  const bytes = new Uint8Array(16);
  const hex: string[] = [];
  for (let i = 0; i < 256; i += 1) {
    hex.push(i.toString(16).padStart(2, '0'));
  }

  return () => {
    cryptoObject.getRandomValues(bytes);
    bytes[6] = (bytes[6]! & 0x0f) | 0x40;
    bytes[8] = (bytes[8]! & 0x3f) | 0x80;
    return (
      `${hex[bytes[0]!]}${hex[bytes[1]!]}${hex[bytes[2]!]}${hex[bytes[3]!]}`
      + `-${hex[bytes[4]!]}${hex[bytes[5]!]}`
      + `-${hex[bytes[6]!]}${hex[bytes[7]!]}`
      + `-${hex[bytes[8]!]}${hex[bytes[9]!]}`
      + `-${hex[bytes[10]!]}${hex[bytes[11]!]}${hex[bytes[12]!]}${hex[bytes[13]!]}${hex[bytes[14]!]}${hex[bytes[15]!]}`
    );
  };
}

export function ensureCryptoRandomUUID(): void {
  const cryptoObject = globalThis?.crypto as CryptoWithRandomUUID | undefined;
  if (!cryptoObject) return;
  if (typeof cryptoObject.randomUUID === 'function') return;
  if (typeof cryptoObject.getRandomValues !== 'function') return;

  const polyfilled = fallbackUuidFromGetRandomValues(cryptoObject);

  try {
    Object.defineProperty(cryptoObject, 'randomUUID', {
      value: polyfilled,
      configurable: true,
      writable: true,
    });
  } catch {
    try {
      (cryptoObject as { randomUUID: unknown }).randomUUID = polyfilled;
    } catch {
      // Ignore if runtime blocks crypto mutation; callers can still use direct fallbacks.
    }
  }
}
