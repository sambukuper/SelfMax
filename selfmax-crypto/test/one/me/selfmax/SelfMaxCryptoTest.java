package one.me.selfmax;

/**
 * Plain JVM test runner for SelfMaxCrypto (no test framework needed):
 *   javac -d out $(find src test -name '*.java' ! -name 'SelfMaxStore.java' ! -name 'SelfMaxHooks.java')
 *   java -cp out one.me.selfmax.SelfMaxCryptoTest
 * Exits non-zero on the first failed check.
 */
public final class SelfMaxCryptoTest {

    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
        passed++;
        System.out.println("PASS: " + name);
    }

    public static void main(String[] args) {
        long chatA = 123456789L;
        long chatB = 987654321L;
        String phrase = "correct horse battery staple";

        byte[] keyA = SelfMaxCrypto.deriveKey(phrase, chatA);
        check("deriveKey returns 32 bytes", keyA != null && keyA.length == 32);
        byte[] keyA2 = SelfMaxCrypto.deriveKey("  correct   horse battery staple ", chatA);
        check("phrase normalization gives same key",
                java.util.Arrays.equals(keyA, keyA2));
        byte[] keyB = SelfMaxCrypto.deriveKey(phrase, chatB);
        check("chat-bound salt gives different key per chat",
                !java.util.Arrays.equals(keyA, keyB));
        byte[] keyWrong = SelfMaxCrypto.deriveKey("wrong phrase entirely", chatA);
        check("different phrase gives different key",
                !java.util.Arrays.equals(keyA, keyWrong));

        // Pairing string round-trip.
        String pairing = SelfMaxCrypto.encodePairing(phrase);
        check("pairing has SMX1. prefix",
                pairing != null && pairing.startsWith(SelfMaxCrypto.PAIRING_PREFIX));
        check("pairing round-trip",
                phrase.equals(SelfMaxCrypto.decodePairing(pairing)));
        check("pairing rejects foreign string",
                SelfMaxCrypto.decodePairing("https://example.com") == null);
        check("pairing rejects bad base64",
                SelfMaxCrypto.decodePairing("SMX1.!!!") == null);

        // Cyrillic base32 codec round-trip on random data.
        byte[] data = new byte[257];
        new java.security.SecureRandom().nextBytes(data);
        String enc = SelfMaxCrypto.encodeCyrillic(data);
        check("cyrillic codec round-trip",
                java.util.Arrays.equals(data, SelfMaxCrypto.decodeCyrillic(enc)));
        check("cyrillic codec rejects latin",
                SelfMaxCrypto.decodeCyrillic("hello world") == null);
        String mangled = enc.toUpperCase(java.util.Locale.ROOT).replace(" ", "  \n ");
        check("cyrillic codec survives case and whitespace mangling",
                java.util.Arrays.equals(data, SelfMaxCrypto.decodeCyrillic(mangled)));

        // Envelope round-trip, including Russian plaintext.
        String plain = "Привет, это секретное сообщение! 123";
        String wire = SelfMaxCrypto.encrypt(chatA, keyA, plain);
        check("encrypt produces wire text", wire != null);
        check("wire looks encrypted", SelfMaxCrypto.looksEncrypted(wire));
        check("round-trip decrypts", plain.equals(SelfMaxCrypto.decrypt(chatA, keyA, wire)));
        check("empty plaintext round-trips",
                "".equals(SelfMaxCrypto.decrypt(chatA, keyA,
                        SelfMaxCrypto.encrypt(chatA, keyA, ""))));

        // Wrong key and cross-chat replay must fail (AEAD tag / AAD / salt).
        check("wrong key fails", SelfMaxCrypto.decrypt(chatA, keyWrong, wire) == null);
        check("cross-chat key fails", SelfMaxCrypto.decrypt(chatB, keyB, wire) == null);
        check("right key but wrong chat id fails",
                SelfMaxCrypto.decrypt(chatB, keyA, wire) == null);

        // Tamper: change one letter in the middle of the wire text.
        char[] chars = wire.toCharArray();
        int mid = chars.length / 2;
        while (chars[mid] == ' ') {
            mid++;
        }
        chars[mid] = (chars[mid] == 'а') ? 'б' : 'а';
        String tampered = new String(chars);
        check("tampered wire fails", SelfMaxCrypto.decrypt(chatA, keyA, tampered) == null);

        // Ordinary Russian text must not be detected as an envelope.
        check("plain russian text is not an envelope",
                !SelfMaxCrypto.looksEncrypted("привет как дела это обычное сообщение"));

        // Fail-closed length cap: a long plaintext must be refused, not truncated.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1500; i++) {
            sb.append('x');
        }
        check("over-long message refused",
                SelfMaxCrypto.encrypt(chatA, keyA, sb.toString()) == null);

        // Deterministic envelope layout: header bytes and total overhead.
        byte[] env = SelfMaxCrypto.decodeCyrillic(SelfMaxCrypto.encrypt(chatA, keyA, ""));
        check("envelope header is 53 58 01",
                env != null && env[0] == 0x53 && env[1] == 0x58 && env[2] == 0x01);
        check("empty message envelope is 31 bytes", env != null && env.length == 31);

        // Wire fingerprints (1.0.10 diagnosis): same bytes, same
        // fingerprint; whitespace-only changes do not change it; a
        // different nonce changes it; undecodable input has none.
        String fp1 = SelfMaxCrypto.fingerprint(wire);
        check("fingerprint is stable",
                fp1 != null && fp1.equals(SelfMaxCrypto.fingerprint(wire)));
        check("fingerprint ignores whitespace-only changes",
                fp1.equals(SelfMaxCrypto.fingerprint(
                        wire.replace(' ', '\u00A0'))));
        check("fingerprint hash matches the fingerprint",
                fp1.endsWith(SelfMaxCrypto.fingerprintHash(wire)));
        String wire2 = SelfMaxCrypto.encrypt(chatA, keyA, plain);
        check("a second envelope has a different fingerprint",
                wire2 != null && !fp1.equals(SelfMaxCrypto.fingerprint(wire2)));
        check("fingerprint rejects undecodable input",
                SelfMaxCrypto.fingerprint("not a wire at all !!!") == null);
        check("fingerprint hash rejects undecodable input",
                SelfMaxCrypto.fingerprintHash("not a wire at all !!!") == null);

        System.out.println("ALL " + passed + " CHECKS PASSED");
    }
}
