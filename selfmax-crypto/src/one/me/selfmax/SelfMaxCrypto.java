package one.me.selfmax;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * SelfMax V2 chat encryption core.
 *
 * Protocol (see V2-DESIGN.md section 3):
 *   salt  = SHA256("selfmax-enc-v1" || 0x00 || decimal(chatId))
 *   key   = PBKDF2-HMAC-SHA256(normalized phrase, salt, 210000, 32 bytes)
 *   env   = [0x53 'S'][0x58 'X'][0x01][nonce 12][AES-256-GCM ciphertext || tag 16]
 *   AAD   = env header (3 bytes) || decimal(chatId)
 *   wire  = cyrillic base32(env), decorative spaces, decoder ignores
 *           whitespace and case.
 *
 * All failure paths return null / false (fail closed): a message that
 * cannot be encrypted must never fall back to plaintext.
 */
public final class SelfMaxCrypto {

    public static final String PAIRING_PREFIX = "SMX1.";
    public static final int MAX_WIRE_CHARS = 2000;
    public static final int PBKDF2_ITERATIONS = 210000;

    private static final byte MAGIC_0 = 0x53; // 'S'
    private static final byte MAGIC_1 = 0x58; // 'X'
    private static final byte VERSION = 0x01;
    private static final int NONCE_LEN = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_LEN = 3;
    private static final int MIN_ENVELOPE = HEADER_LEN + NONCE_LEN + TAG_BITS / 8;

    // 32 lowercase Russian letters, no "yo" (U+0451): the Russian
    // alphabet has 33 letters, dropping one gives exactly 32 = 2^5,
    // one letter per base32 symbol, as in Komet's alphabet.rs.
    private static final String ALPHABET =
            "абвгдежзийклмнопрстуфхцчшщъыьэюя";

    private static final SecureRandom RANDOM = new SecureRandom();

    private SelfMaxCrypto() {
    }

    // ------------------------------------------------------------------
    // Phrase handling and pairing string
    // ------------------------------------------------------------------

    /** Trim, collapse whitespace runs to one space, Unicode NFC. Case is kept. */
    public static String normalizePhrase(String phrase) {
        if (phrase == null) {
            return null;
        }
        String n = Normalizer.normalize(phrase, Normalizer.Form.NFC);
        n = n.trim().replaceAll("\\s+", " ");
        return n;
    }

    /** Pairing string for QR / manual transfer: "SMX1." + base64url(UTF-8 phrase). */
    public static String encodePairing(String phrase) {
        String n = normalizePhrase(phrase);
        if (n == null || n.isEmpty()) {
            return null;
        }
        String b64 = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(n.getBytes(StandardCharsets.UTF_8));
        return PAIRING_PREFIX + b64;
    }

    /** Inverse of encodePairing; null when the string is not a SelfMax pairing string. */
    public static String decodePairing(String pairing) {
        if (pairing == null) {
            return null;
        }
        String s = pairing.trim();
        if (!s.startsWith(PAIRING_PREFIX)) {
            return null;
        }
        try {
            byte[] raw = java.util.Base64.getUrlDecoder()
                    .decode(s.substring(PAIRING_PREFIX.length()));
            String phrase = new String(raw, StandardCharsets.UTF_8);
            String n = normalizePhrase(phrase);
            return (n == null || n.isEmpty()) ? null : n;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Key derivation
    // ------------------------------------------------------------------

    static byte[] saltFor(long chatId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("selfmax-enc-v1".getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(Long.toString(chatId).getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Derives the 32-byte chat key from a phrase; null on empty phrase or KDF failure. */
    public static byte[] deriveKey(String phrase, long chatId) {
        String n = normalizePhrase(phrase);
        if (n == null || n.isEmpty()) {
            return null;
        }
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    n.toCharArray(), saltFor(chatId), PBKDF2_ITERATIONS, 256);
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return f.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Cyrillic base32 transport encoding
    // ------------------------------------------------------------------

    /** RFC 4648 base32 bit packing (no padding), symbols mapped to ALPHABET, spaces inserted decoratively. */
    public static String encodeCyrillic(byte[] data) {
        StringBuilder letters = new StringBuilder((data.length * 8 + 4) / 5);
        int acc = 0;
        int bits = 0;
        for (byte b : data) {
            acc = (acc << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                letters.append(ALPHABET.charAt((acc >> bits) & 31));
            }
        }
        if (bits > 0) {
            letters.append(ALPHABET.charAt((acc << (5 - bits)) & 31));
        }
        // Decorative spaces in chunks of 4..8 letters, deterministic cycle.
        StringBuilder out = new StringBuilder(letters.length() + letters.length() / 5);
        int[] chunks = {5, 4, 7, 6, 8};
        int pos = 0;
        int ci = 0;
        while (pos < letters.length()) {
            int take = Math.min(chunks[ci % chunks.length], letters.length() - pos);
            if (pos > 0) {
                out.append(' ');
            }
            out.append(letters, pos, pos + take);
            pos += take;
            ci++;
        }
        return out.toString();
    }

    /** Inverse of encodeCyrillic; ignores whitespace and case; null on any foreign character. */
    public static byte[] decodeCyrillic(String wire) {
        if (wire == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(wire.length() * 5 / 8);
        int acc = 0;
        int bits = 0;
        for (int i = 0; i < wire.length(); i++) {
            char c = wire.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            // The message pipeline can turn the decorative spaces of
            // the wire form into non-breaking spaces (U+00A0) or
            // zero-width spaces (U+200B), neither of which
            // Character.isWhitespace accepts. Both carry no signal,
            // so they are skipped like any other whitespace.
            if (c == '\u00A0' || c == '\u200B') {
                continue;
            }
            int idx = ALPHABET.indexOf(Character.toLowerCase(c));
            if (idx < 0) {
                return null;
            }
            acc = (acc << 5) | idx;
            bits += 5;
            while (bits >= 8) {
                bits -= 8;
                out.write((acc >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // Envelope encryption
    // ------------------------------------------------------------------

    private static byte[] aadFor(long chatId) {
        byte[] id = Long.toString(chatId).getBytes(StandardCharsets.UTF_8);
        byte[] aad = new byte[HEADER_LEN + id.length];
        aad[0] = MAGIC_0;
        aad[1] = MAGIC_1;
        aad[2] = VERSION;
        System.arraycopy(id, 0, aad, HEADER_LEN, id.length);
        return aad;
    }

    /** True when the string decodes to a SelfMax envelope header. Cheap pre-filter only. */
    public static boolean looksEncrypted(String wire) {
        byte[] raw = decodeCyrillic(wire);
        return raw != null && raw.length >= MIN_ENVELOPE
                && raw[0] == MAGIC_0 && raw[1] == MAGIC_1 && raw[2] == VERSION;
    }

    private static int fnv1a(byte[] data) {
        int hash = 0x811c9dc5;
        for (byte b : data) {
            hash ^= (b & 0xFF);
            hash *= 0x01000193;
        }
        return hash;
    }

    /**
     * Short fingerprint of a wire string: decoded byte length plus an
     * FNV-1a hash of the decoded envelope bytes, e.g. "len=132 h=9f3ac21e".
     * Null when the string does not decode. Whitespace differences do
     * not change it, so it compares the actual cryptographic input:
     * two wires with equal fingerprints are byte-identical envelopes,
     * and a wire whose fingerprint differs from the one that was sent
     * was changed somewhere between send and render.
     */
    public static String fingerprint(String wire) {
        byte[] env = decodeCyrillic(wire);
        if (env == null) {
            return null;
        }
        return "len=" + env.length + " h=" + String.format("%08x", fnv1a(env));
    }

    /** The 8-hex-char hash part of fingerprint(), or null when undecodable. */
    public static String fingerprintHash(String wire) {
        byte[] env = decodeCyrillic(wire);
        if (env == null) {
            return null;
        }
        return String.format("%08x", fnv1a(env));
    }

    /**
     * Encrypts plaintext for a chat. Returns the wire string, or null when
     * encryption fails or the wire form would exceed MAX_WIRE_CHARS
     * (fail closed: the caller must not send anything in that case).
     */
    public static String encrypt(long chatId, byte[] key, String plaintext) {
        if (key == null || key.length != 32 || plaintext == null) {
            return null;
        }
        try {
            byte[] nonce = new byte[NONCE_LEN];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aadFor(chatId));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] env = new byte[HEADER_LEN + NONCE_LEN + ct.length];
            env[0] = MAGIC_0;
            env[1] = MAGIC_1;
            env[2] = VERSION;
            System.arraycopy(nonce, 0, env, HEADER_LEN, NONCE_LEN);
            System.arraycopy(ct, 0, env, HEADER_LEN + NONCE_LEN, ct.length);
            String wire = encodeCyrillic(env);
            if (wire.length() > MAX_WIRE_CHARS) {
                return null;
            }
            return wire;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Decrypts a wire string; null on wrong key, tampering, or malformed input. */
    public static String decrypt(long chatId, byte[] key, String wire) {
        if (key == null || key.length != 32 || wire == null) {
            return null;
        }
        byte[] env = decodeCyrillic(wire);
        if (env == null || env.length < MIN_ENVELOPE
                || env[0] != MAGIC_0 || env[1] != MAGIC_1 || env[2] != VERSION) {
            return null;
        }
        try {
            byte[] nonce = Arrays.copyOfRange(env, HEADER_LEN, HEADER_LEN + NONCE_LEN);
            byte[] ct = Arrays.copyOfRange(env, HEADER_LEN + NONCE_LEN, env.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aadFor(chatId));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }
}
