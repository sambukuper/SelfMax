package one.me.selfmax;

/**
 * Thin Java wrapper over the SelfMax Rust core (libselfmax_core.so).
 *
 * Source only for now: this file is compiled with javac and converted with
 * d8 by the V2 pipeline, then merged into the APK as a new dex tree.
 * All native methods are fail-closed: fallible operations return null on
 * any error instead of throwing, so callers treat null as "do not send"
 * (encrypt) or "not ours / cannot decrypt" (decrypt, decodeWire).
 */
public final class Core {

    static {
        System.loadLibrary("selfmax_core");
    }

    private Core() {
    }

    /** Derives the 32-byte per-chat key from the shared phrase. */
    public static native byte[] deriveKey(String phrase, long chatId);

    /** Encrypts plaintext into the binary envelope, or null on error. */
    public static native byte[] encrypt(byte[] key, long chatId, byte[] plaintext);

    /** Decrypts an envelope, or null on wrong key, wrong chat, or tamper. */
    public static native byte[] decrypt(byte[] key, long chatId, byte[] envelope);

    /** Encodes envelope bytes as Cyrillic base32 wire text. */
    public static native String encodeWire(byte[] envelope);

    /** Decodes wire text back to envelope bytes, or null if invalid. */
    public static native byte[] decodeWire(String wire);

    /** Builds the "SMX1." pairing string for a phrase (QR / manual copy). */
    public static native String makePairing(String phrase);

    /** Parses a pairing string back into the phrase, or null if invalid. */
    public static native String parsePairing(String pairing);
}
