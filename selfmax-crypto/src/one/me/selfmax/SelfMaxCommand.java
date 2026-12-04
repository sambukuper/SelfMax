package one.me.selfmax;

/**
 * SelfMax V2 chat commands, intercepted in the send path.
 *
 * A message is a command only when its ENTIRE text (after trimming
 * outer whitespace) matches one of these forms:
 *
 *   /smx <phrase>        derive and store the key for this chat from
 *                        the phrase, enable encryption
 *   /smx SMX1.<...>      same, from a pairing string (see
 *                        SelfMaxCrypto.encodePairing)
 *   /smx off             disable encryption for this chat, delete key
 *   /smx status          report whether encryption is on for this chat
 *
 * Anything else is not a command: a message that merely contains
 * "/smx" in the middle, starts with "/smxfoo", or uses different case
 * ("/SMX off") is an ordinary message and is never intercepted.
 * The words "off" and "status" are reserved: they cannot be used as
 * a one-word phrase. "debug" was a diagnostic command in 1.0.7-1.0.11
 * and is no longer one: it shows the usage text instead, so it can
 * never be mistaken for a phrase.
 *
 * This class is pure Java (no Android imports) so the parsing rules
 * are covered by JVM tests (SelfMaxCommandTest).
 */
public final class SelfMaxCommand {

    public enum Kind {
        NONE, SET_PHRASE, SET_PAIRING, OFF, STATUS, ERROR
    }

    public static final String PREFIX = "/smx";

    public static final String USAGE =
            "SelfMax: usage: /smx <phrase> | /smx off | /smx status";

    public final Kind kind;

    /** Phrase or pairing string for SET_PHRASE / SET_PAIRING, else null. */
    public final String argument;

    /** User-facing error text for ERROR, else null. */
    public final String error;

    private SelfMaxCommand(Kind kind, String argument, String error) {
        this.kind = kind;
        this.argument = argument;
        this.error = error;
    }

    private static final SelfMaxCommand NONE_CMD =
            new SelfMaxCommand(Kind.NONE, null, null);

    public static SelfMaxCommand parse(CharSequence raw) {
        if (raw == null) {
            return NONE_CMD;
        }
        String s = raw.toString().trim();
        if (s.equals(PREFIX)) {
            return new SelfMaxCommand(Kind.ERROR, null, USAGE);
        }
        if (!s.startsWith(PREFIX + " ")) {
            return NONE_CMD;
        }
        String rest = s.substring(PREFIX.length() + 1).trim();
        if (rest.isEmpty()) {
            return new SelfMaxCommand(Kind.ERROR, null, USAGE);
        }
        if (rest.equals("off")) {
            return new SelfMaxCommand(Kind.OFF, null, null);
        }
        if (rest.equals("status")) {
            return new SelfMaxCommand(Kind.STATUS, null, null);
        }
        if (rest.equals("debug")) {
            // Removed in 1.1.0: the diagnostic toasts are gone, and
            // "debug" must stay reserved, never a one-word phrase.
            return new SelfMaxCommand(Kind.ERROR, null, USAGE);
        }
        if (rest.startsWith(SelfMaxCrypto.PAIRING_PREFIX)) {
            return new SelfMaxCommand(Kind.SET_PAIRING, rest, null);
        }
        return new SelfMaxCommand(Kind.SET_PHRASE, rest, null);
    }

    public static boolean isCommand(CharSequence raw) {
        return parse(raw).kind != Kind.NONE;
    }
}
