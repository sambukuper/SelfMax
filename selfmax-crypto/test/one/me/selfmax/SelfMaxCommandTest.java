package one.me.selfmax;

/**
 * Plain JVM test runner for SelfMaxCommand parsing:
 *   javac -d out selfmax-crypto/src/one/me/selfmax/SelfMaxCrypto.java \
 *       selfmax-crypto/src/one/me/selfmax/SelfMaxCommand.java \
 *       selfmax-crypto/test/one/me/selfmax/SelfMaxCommandTest.java
 *   java -cp out one.me.selfmax.SelfMaxCommandTest
 * Exits non-zero on the first failed check.
 */
public final class SelfMaxCommandTest {

    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
        passed++;
        System.out.println("PASS: " + name);
    }

    private static SelfMaxCommand.Kind kind(String s) {
        return SelfMaxCommand.parse(s).kind;
    }

    public static void main(String[] args) {
        // Ordinary messages are never commands.
        check("plain text is not a command",
                kind("hello, how are you") == SelfMaxCommand.Kind.NONE);
        check("null is not a command",
                SelfMaxCommand.parse(null).kind == SelfMaxCommand.Kind.NONE);
        check("empty text is not a command",
                kind("") == SelfMaxCommand.Kind.NONE);
        check("/smx in the middle is not a command",
                kind("please type /smx off to stop") == SelfMaxCommand.Kind.NONE);
        check("/smx at the end is not a command",
                kind("look at this /smx") == SelfMaxCommand.Kind.NONE);
        check("/smxfoo is not a command",
                kind("/smxfoo bar") == SelfMaxCommand.Kind.NONE);
        check("commands are case-sensitive",
                kind("/SMX off") == SelfMaxCommand.Kind.NONE);
        check("isCommand agrees on plain text",
                !SelfMaxCommand.isCommand("just a message"));

        // Exact command forms.
        check("/smx off", kind("/smx off") == SelfMaxCommand.Kind.OFF);
        check("/smx off with outer spaces",
                kind("  /smx off  ") == SelfMaxCommand.Kind.OFF);
        check("/smx status", kind("/smx status") == SelfMaxCommand.Kind.STATUS);

        // Phrase path.
        SelfMaxCommand phrase = SelfMaxCommand.parse("/smx correct horse battery staple");
        check("/smx <phrase>", phrase.kind == SelfMaxCommand.Kind.SET_PHRASE);
        check("phrase argument is kept whole",
                "correct horse battery staple".equals(phrase.argument));
        check("phrase argument is trimmed",
                "secret words".equals(
                        SelfMaxCommand.parse("/smx   secret words  ").argument));

        // Pairing path: a real pairing string routes to SET_PAIRING and
        // its argument decodes back to the phrase.
        String pairing = SelfMaxCrypto.encodePairing("shared secret phrase");
        SelfMaxCommand pair = SelfMaxCommand.parse("/smx " + pairing);
        check("/smx SMX1.<...> is a pairing command",
                pair.kind == SelfMaxCommand.Kind.SET_PAIRING);
        check("pairing argument round-trips",
                "shared secret phrase".equals(SelfMaxCrypto.decodePairing(pair.argument)));
        check("malformed pairing still routes to pairing (error surfaces later)",
                kind("/smx SMX1.!!!") == SelfMaxCommand.Kind.SET_PAIRING);

        // Malformed commands are consumed as errors, never sent.
        check("bare /smx is an error", kind("/smx") == SelfMaxCommand.Kind.ERROR);
        check("/smx with only spaces is an error",
                kind("/smx   ") == SelfMaxCommand.Kind.ERROR);
        check("error carries the usage text",
                SelfMaxCommand.parse("/smx").error != null
                        && SelfMaxCommand.parse("/smx").error.contains("/smx off"));

        // Reserved words: "off" and "status" can never be one-word phrases.
        check("/smx off is OFF, not a phrase",
                kind("/smx off") == SelfMaxCommand.Kind.OFF);
        check("/smx status is STATUS, not a phrase",
                kind("/smx status") == SelfMaxCommand.Kind.STATUS);
        check("a phrase starting with off is still a phrase",
                kind("/smx off we go") == SelfMaxCommand.Kind.SET_PHRASE);

        System.out.println("ALL " + passed + " CHECKS PASSED");
    }
}
