// Encryption of encrypted notes, the same format as the Android app (see "Encrypted notes" in the README).
// Written out here because browsers offer their own (crypto.subtle) only to https pages, and this one is http.
// Also runs as a worker: {password, prefix} -> key, so that the slow part doesn't freeze the page.
"use strict";
const ListySecret = (() => {
  const VERSION = "listy-secret-1", ROUNDS = 600000;
  const utf8 = s => new TextEncoder().encode(s);

  // --- SHA-256, HMAC, PBKDF2 ---
  const primes = [];
  for (let n = 2; primes.length < 64; n++) if (primes.every(p => n % p)) primes.push(n);
  const frac = x => ((x - Math.floor(x)) * 2 ** 32) >>> 0;
  const K = new Uint32Array(primes.map(p => frac(Math.cbrt(p))));
  const H0 = new Uint32Array(primes.slice(0, 8).map(p => frac(Math.sqrt(p))));
  const W = new Uint32Array(64);

  function compress(h) {  // the block is in W[0..15]
    for (let i = 16; i < 64; i++) {
      const x = W[i - 15], y = W[i - 2];
      W[i] = W[i - 16] + W[i - 7] + ((x >>> 7 | x << 25) ^ (x >>> 18 | x << 14) ^ x >>> 3)
        + ((y >>> 17 | y << 15) ^ (y >>> 19 | y << 13) ^ y >>> 10);
    }
    let a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
    for (let i = 0; i < 64; i++) {
      const t = k + ((e >>> 6 | e << 26) ^ (e >>> 11 | e << 21) ^ (e >>> 25 | e << 7)) + (e & f ^ ~e & g) + K[i] + W[i] | 0;
      const u = ((a >>> 2 | a << 30) ^ (a >>> 13 | a << 19) ^ (a >>> 22 | a << 10)) + (a & b ^ a & c ^ b & c) | 0;
      k = g; g = f; f = e; e = d + t | 0; d = c; c = b; b = a; a = t + u | 0;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += k;
  }

  // continues from state h, after `before` bytes that were already hashed into it
  function sha(h, bytes, before = 0) {
    h = h.slice();
    const padded = new Uint8Array((bytes.length + 9 + 63) & ~63), view = new DataView(padded.buffer);
    padded.set(bytes);
    padded[bytes.length] = 0x80;
    const bits = (before + bytes.length) * 8;
    view.setUint32(padded.length - 8, Math.floor(bits / 2 ** 32));
    view.setUint32(padded.length - 4, bits >>> 0);
    for (let o = 0; o < padded.length; o += 64) {
      for (let i = 0; i < 16; i++) W[i] = view.getUint32(o + i * 4);
      compress(h);
    }
    return h;
  }
  const toBytes = words => { const v = new DataView(new ArrayBuffer(32)); words.forEach((w, i) => v.setUint32(i * 4, w)); return new Uint8Array(v.buffer); };

  function pbkdf2(password, salt, rounds) {  // 32 bytes
    if (password.length > 64) password = toBytes(sha(H0, password));
    const pad = x => {
      const b = new Uint8Array(64).fill(x), v = new DataView(b.buffer), h = H0.slice();
      password.forEach((p, i) => { b[i] ^= p; });
      for (let i = 0; i < 16; i++) W[i] = v.getUint32(i * 4);
      compress(h);
      return h;
    };
    const inner = pad(0x36), outer = pad(0x5c);
    const first = new Uint8Array(salt.length + 4);
    first.set(salt);
    first[salt.length + 3] = 1;
    const u = sha(outer, toBytes(sha(inner, first, 64)), 64), out = u.slice(), t = new Uint32Array(8);
    const step = (from, data, to) => {  // a 32-byte message after one 64-byte block
      for (let i = 0; i < 8; i++) W[i] = data[i];
      W[8] = 0x80000000;
      for (let i = 9; i < 15; i++) W[i] = 0;
      W[15] = 768;
      to.set(from);
      compress(to);
    };
    for (let n = 1; n < rounds; n++) {
      step(inner, u, t);
      step(outer, t, u);
      for (let i = 0; i < 8; i++) out[i] ^= u[i];
    }
    return toBytes(out);
  }

  // --- AES-256-GCM ---
  const SBOX = new Uint8Array(256);
  for (let p = 1, q = 1, i = 0; i < 255; i++) {
    p ^= p << 1 ^ (p & 0x80 ? 0x11b : 0); p &= 255;                          // times 3
    q ^= q << 1; q ^= q << 2; q ^= q << 4; q &= 255; if (q & 0x80) q ^= 9;   // divided by 3
    SBOX[p] = (q ^ (q << 1 | q >> 7) ^ (q << 2 | q >> 6) ^ (q << 3 | q >> 5) ^ (q << 4 | q >> 4)) & 255 ^ 0x63;
  }
  SBOX[0] = 0x63;
  const x2 = b => (b << 1 ^ (b & 0x80 ? 0x1b : 0)) & 255;

  function expand(key) {
    const w = new Uint8Array(240);
    w.set(key);
    for (let i = 32, rcon = 1; i < 240; i += 4) {
      let t = [w[i - 4], w[i - 3], w[i - 2], w[i - 1]];
      if (i % 32 === 0) { t = [SBOX[t[1]] ^ rcon, SBOX[t[2]], SBOX[t[3]], SBOX[t[0]]]; rcon = x2(rcon); }
      else if (i % 32 === 16) t = t.map(b => SBOX[b]);
      for (let j = 0; j < 4; j++) w[i + j] = w[i - 32 + j] ^ t[j];
    }
    return w;
  }

  function block(w, input) {
    let s = input.map((b, i) => b ^ w[i]);
    for (let r = 1; r <= 14; r++) {
      const t = new Uint8Array(16);
      for (let i = 0; i < 16; i++) t[i] = SBOX[s[(i + 4 * (i % 4)) % 16]];
      if (r < 14) {
        for (let c = 0; c < 16; c += 4) {
          const [a, b, d, e] = t.subarray(c, c + 4), x = a ^ b ^ d ^ e;
          t[c] = a ^ x ^ x2(a ^ b); t[c + 1] = b ^ x ^ x2(b ^ d); t[c + 2] = d ^ x ^ x2(d ^ e); t[c + 3] = e ^ x ^ x2(e ^ a);
        }
      }
      s = t.map((b, i) => b ^ w[r * 16 + i]);
    }
    return s;
  }

  function ghash(h, aad, data) {
    const H = new DataView(h.buffer), h0 = [0, 4, 8, 12].map(o => H.getUint32(o));
    const size = n => Math.ceil(n / 16) * 16;
    const all = new Uint8Array(size(aad.length) + size(data.length) + 16), view = new DataView(all.buffer);
    all.set(aad);
    all.set(data, size(aad.length));
    view.setUint32(all.length - 12, aad.length * 8);
    view.setUint32(all.length - 8, Math.floor(data.length / 2 ** 29));
    view.setUint32(all.length - 4, data.length * 8 >>> 0);
    let y = [0, 0, 0, 0];
    for (let o = 0; o < all.length; o += 16) {
      for (let i = 0; i < 4; i++) y[i] ^= view.getUint32(o + i * 4);
      let z0 = 0, z1 = 0, z2 = 0, z3 = 0, [a, b, c, d] = h0;
      for (let i = 0; i < 128; i++) {
        if (y[i >> 5] >>> (31 - i % 32) & 1) { z0 ^= a; z1 ^= b; z2 ^= c; z3 ^= d; }
        const low = d & 1;
        d = d >>> 1 | c << 31; c = c >>> 1 | b << 31; b = b >>> 1 | a << 31; a = a >>> 1 ^ (low ? 0xe1000000 : 0);
      }
      y = [z0, z1, z2, z3];
    }
    const out = new DataView(new ArrayBuffer(16));
    y.forEach((x, i) => out.setUint32(i * 4, x));
    return new Uint8Array(out.buffer);
  }

  function gcm(key, iv) {
    const w = expand(key), h = block(w, new Uint8Array(16)), count = new Uint8Array(16), view = new DataView(count.buffer);
    count.set(iv);
    const stream = n => { view.setUint32(12, n); return block(w, count); };
    return {
      crypt(data) {
        const out = new Uint8Array(data.length);
        for (let o = 0, n = 2; o < data.length; o += 16, n++) {
          const s = stream(n);
          for (let i = 0; i < 16 && o + i < data.length; i++) out[o + i] = data[o + i] ^ s[i];
        }
        return out;
      },
      tag(aad, data) { const s = stream(1); return ghash(h, aad, data).map((b, i) => b ^ s[i]); },
    };
  }

  // --- the format: listy-secret-1.<rounds>.<salt>.<iv>.<ciphertext + tag> ---
  const b64 = bytes => {
    let s = "";
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  };
  const unb64 = s => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/")), c => c.charCodeAt(0));
  const random = n => crypto.getRandomValues(new Uint8Array(n));

  return {
    newPrefix: () => `${VERSION}.${ROUNDS}.${b64(random(16))}`,
    prefixOf: blob => blob.split(".").slice(0, 3).join("."),
    supported(blob) { const p = blob.split("."); return p[0] === VERSION && +p[1] >= 1 && +p[1] <= 1e7; },
    deriveKey(password, prefix) {
      const [, rounds, salt] = prefix.split(".");
      return pbkdf2(utf8(password.normalize("NFC")), unb64(salt), +rounds);
    },
    encrypt(key, prefix, text) {
      const iv = random(12), g = gcm(key, iv), data = g.crypt(utf8(text)), tag = g.tag(utf8(prefix), data);
      const all = new Uint8Array(data.length + 16);
      all.set(data);
      all.set(tag, data.length);
      return `${prefix}.${b64(iv)}.${b64(all)}`;
    },
    decrypt(key, blob) {  // null = wrong password (or a damaged note)
      const p = blob.split("."), all = unb64(p[4]), g = gcm(key, unb64(p[3]));
      const data = all.subarray(0, all.length - 16), tag = g.tag(utf8(p.slice(0, 3).join(".")), data);
      if (!tag.every((b, i) => b === all[data.length + i])) return null;
      return new TextDecoder("utf-8", {ignoreBOM: true}).decode(g.crypt(data));
    },
  };
})();

if (typeof WorkerGlobalScope !== "undefined" && self instanceof WorkerGlobalScope) {
  self.onmessage = e => self.postMessage(ListySecret.deriveKey(e.data.password, e.data.prefix));
} else if (typeof module !== "undefined") {
  module.exports = ListySecret;
}
