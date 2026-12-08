/**
 * Base58 (Bitcoin alphabet, as Solana uses it) without dependencies. Small inputs only: Solana
 * addresses (32 bytes) and signatures (64 bytes).
 */
const ALPHABET = '123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz';
const INDEX: Readonly<Record<string, number>> = Object.fromEntries([...ALPHABET].map((c, i) => [c, i]));

/** Decodes a base58 string, or returns null if it has characters outside the alphabet or is too long. */
export function base58Decode(text: string): Uint8Array | null {
  if (typeof text !== 'string' || text.length === 0 || text.length > 128) return null;
  const bytes: number[] = [0];
  for (const char of text) {
    const value = INDEX[char];
    if (value === undefined) return null;
    let carry = value;
    for (let i = 0; i < bytes.length; i++) {
      carry += (bytes[i] as number) * 58;
      bytes[i] = carry & 0xff;
      carry >>= 8;
    }
    while (carry > 0) {
      bytes.push(carry & 0xff);
      carry >>= 8;
    }
  }
  // Each leading '1' is a leading zero byte.
  let zeros = 0;
  while (zeros < text.length && text[zeros] === '1') zeros++;
  const body = bytes.reverse();
  // The loop always leaves one byte; drop it when the value itself is zero.
  const trimmed = body.length === 1 && body[0] === 0 ? [] : body;
  const out = new Uint8Array(zeros + trimmed.length);
  out.set(trimmed, zeros);
  return out;
}

export function base58Encode(bytes: Uint8Array): string {
  const digits: number[] = [0];
  for (const byte of bytes) {
    let carry = byte;
    for (let i = 0; i < digits.length; i++) {
      carry += (digits[i] as number) << 8;
      digits[i] = carry % 58;
      carry = Math.floor(carry / 58);
    }
    while (carry > 0) {
      digits.push(carry % 58);
      carry = Math.floor(carry / 58);
    }
  }
  let zeros = 0;
  while (zeros < bytes.length && bytes[zeros] === 0) zeros++;
  const body = digits.reverse();
  const trimmed = body.length === 1 && body[0] === 0 ? [] : body;
  return '1'.repeat(zeros) + trimmed.map((d) => ALPHABET[d]).join('');
}

/** The 32 bytes of a Solana address (public key), or null if it isn't one. */
export function decodeAddress(text: string): Uint8Array | null {
  const bytes = base58Decode(text);
  return bytes !== null && bytes.length === 32 ? bytes : null;
}
