package one.me.selfmax;

import android.content.Context;
import android.widget.Toast;

/**
 * Glue called from the two smali hooks (send: Lccb;->q1, render: Lhtc;->w).
 *
 * Contract with the hooks: when encryption is off or no key is stored,
 * both methods return their input unchanged, so behavior is identical
 * to the unpatched app. When encryption is on, onSend fails closed:
 * it returns null instead of plaintext, and the q1 empty-text path
 * then cancels the send.
 */
public final class SelfMaxHooks {

    public static final String WRONG_KEY_PLACEHOLDER =
            "[SelfMax: encrypted message, wrong key]";

    // Render diagnostics, read by /smx debug. renderCalls counts every
    // onRender invocation; lastRenderDiag records the most recent call
    // where either side looked like an envelope ("none" when no such
    // call happened yet). Together they tell, on device, whether the
    // render hook runs at all for a chat and what it saw: "ok" means a
    // message decrypted, "wrongkey" means the envelope is ours but no
    // held key opens it, "nokey" means no key is stored.
    public static volatile int renderCalls = 0;
    public static volatile String lastRenderDiag = "none";
    // Toast-short form of the last render diagnosis, kept alongside
    // lastRenderDiag because a toast ellipsizes a long line.
    public static volatile String lastRenderShort = "none";

    // Send diagnostics, read by /smx debug. lastSendFp is the
    // fingerprint of the wire the send hook last produced; lastSendDiag
    // adds the self-test (decrypting that wire with the same key and
    // chat id must succeed). sendWireRenderDiag records the render
    // outcome for that exact wire ("ok", "wrongkey", "nokey", "none"
    // when the renderer never saw it): comparing the send fingerprint
    // with what the render hook saw is what separates a key problem
    // from a wire that was changed between send and render.
    public static volatile String lastSendFp = null;
    public static volatile String lastSendDiag = "none";
    public static volatile String sendWireRenderDiag = "none";

    /** Records a render outcome in both diag forms, and notes when the rendered wire is the one the send hook last produced. */
    private static void recordRender(long chatId, boolean rawEnc, boolean dispEnc,
                                     String fp, String outcome) {
        lastRenderDiag = "chat=" + chatId
                + " raw=" + (rawEnc ? "Y" : "N")
                + " disp=" + (dispEnc ? "Y" : "N") + " "
                + (fp != null ? fp + " " : "") + outcome;
        lastRenderShort = outcome
                + " r" + (rawEnc ? "Y" : "N") + "d" + (dispEnc ? "Y" : "N") + " "
                + (fp != null ? fp : "len=? h=?");
        if (fp != null && fp.equals(lastSendFp)) {
            sendWireRenderDiag = outcome;
        }
    }

    private SelfMaxHooks() {
    }

    private static void toast(Context ctx, String message) {
        try {
            Toast.makeText(ctx, message, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
            // Feedback is best-effort; the action itself already happened
            // (or was refused) and the send stays blocked either way.
        }
    }

    /**
     * Executes a parsed /smx command against the store and reports the
     * result with a toast. Never throws: any failure is shown as an
     * error toast and the command message is still consumed.
     */
    private static void handleCommand(Context ctx, long chatId, SelfMaxCommand cmd) {
        try {
            switch (cmd.kind) {
                case SET_PHRASE:
                    if (SelfMaxStore.setPhrase(ctx, chatId, cmd.argument)) {
                        toast(ctx, "SelfMax: encryption ON for this chat");
                    } else {
                        toast(ctx, "SelfMax: could not set the key, nothing sent");
                    }
                    break;
                case SET_PAIRING:
                    if (SelfMaxStore.setPairing(ctx, chatId, cmd.argument)) {
                        toast(ctx, "SelfMax: encryption ON for this chat");
                    } else {
                        toast(ctx, "SelfMax: invalid pairing string, nothing sent");
                    }
                    break;
                case OFF:
                    SelfMaxStore.clear(ctx, chatId);
                    toast(ctx, "SelfMax: encryption OFF for this chat");
                    break;
                case STATUS:
                    boolean on = SelfMaxStore.isEnabled(ctx, chatId)
                            && SelfMaxStore.hasKey(ctx, chatId);
                    toast(ctx, on
                            ? "SelfMax: encryption is ON for this chat"
                            : "SelfMax: encryption is OFF for this chat");
                    break;
                case DEBUG:
                    // Three short toasts: a long line gets ellipsized
                    // on device, so each toast carries one diagnosis
                    // and the most important facts come first.
                    toast(ctx, "SelfMax render: " + lastRenderShort);
                    if ("none".equals(lastSendDiag)) {
                        toast(ctx, "SelfMax send: none");
                    } else {
                        toast(ctx, "SelfMax send: " + lastSendDiag
                                + " render=" + sendWireRenderDiag);
                    }
                    toast(ctx, "SelfMax debug: chat=" + chatId
                            + " enabled=" + SelfMaxStore.isEnabled(ctx, chatId)
                            + " key=" + SelfMaxStore.hasKey(ctx, chatId)
                            + " keys=" + SelfMaxStore.getAllKeys(ctx).size());
                    break;
                default:
                    toast(ctx, cmd.error != null ? cmd.error : SelfMaxCommand.USAGE);
                    break;
            }
        } catch (Throwable e) {
            toast(ctx, "SelfMax: command failed, nothing sent");
        }
    }

    /**
     * Send hook. Returns the text to actually send: the original text
     * when encryption is off, the wire ciphertext when on, or null to
     * block the send (command consumed / too long / crypto failure),
     * with a toast shown.
     *
     * Commands (see SelfMaxCommand) are intercepted before everything
     * else, whether encryption is currently on or off, and are never
     * sent: they return null, which cancels the send through the same
     * empty-text path the crypto-failure case uses.
     */
    public static CharSequence onSend(Context ctx, long chatId, CharSequence text) {
        if (text == null || ctx == null) {
            return text;
        }
        SelfMaxCommand cmd;
        try {
            cmd = SelfMaxCommand.parse(text);
        } catch (Throwable t) {
            // Parsing must never break or leak: a text that looks like
            // a command but failed to parse is consumed, anything else
            // is sent as-is.
            return text.toString().trim().startsWith("/smx") ? null : text;
        }
        if (cmd.kind != SelfMaxCommand.Kind.NONE) {
            handleCommand(ctx, chatId, cmd);
            return null;
        }
        try {
            if (!SelfMaxStore.isEnabled(ctx, chatId)) {
                return text;
            }
            byte[] key = SelfMaxStore.getKey(ctx, chatId);
            if (key == null) {
                return text;
            }
            String wire = SelfMaxCrypto.encrypt(chatId, key, text.toString());
            if (wire == null) {
                toast(ctx, "SelfMax: message too long for encryption, not sent");
                return null;
            }
            // Diagnosis for the 1.0.6-1.0.9 wrongkey bug: fingerprint
            // the wire that is about to be sent, and self-test it
            // (decrypting with the same key and chat id must succeed).
            // If the render hook later sees this exact fingerprint but
            // still reports wrongkey, the key is at fault; if it never
            // sees it, the wire was changed between send and render.
            lastSendFp = SelfMaxCrypto.fingerprint(wire);
            String hash = SelfMaxCrypto.fingerprintHash(wire);
            String self = SelfMaxCrypto.decrypt(chatId, key, wire);
            lastSendDiag = "h=" + (hash != null ? hash : "?")
                    + " self=" + (self != null ? "ok" : "fail");
            sendWireRenderDiag = "none";
            return wire;
        } catch (Throwable t) {
            // The store already fails to "off / no key" on its own
            // errors, so a throwable here is unexpected. Never crash
            // the send path because of the helper: fall back to the
            // original text. (Encryption itself fails closed inside
            // SelfMaxCrypto.encrypt, which returns null, handled above.)
            return text;
        }
    }

    /**
     * Tries to open a wire with the held keys: the chat's own key
     * first (only when encryption is on for the chat), then every held
     * key, each with its own stored id feeding the salt/AAD, and each
     * also tried with this chat id as AAD, so a match is still an
     * exact cryptographic match, never a guess. This covers the case
     * where the chat id a loaded message carries is not the id the
     * send path paired the chat under. Returns the plaintext, or null
     * when no held key opens the wire. Never throws.
     */
    private static String tryDecrypt(Context ctx, long chatId, String wire) {
        try {
            if (SelfMaxStore.isEnabled(ctx, chatId)) {
                byte[] key = SelfMaxStore.getKey(ctx, chatId);
                if (key != null) {
                    String plain = SelfMaxCrypto.decrypt(chatId, key, wire);
                    if (plain != null) {
                        return plain;
                    }
                }
            }
            java.util.Map<Long, byte[]> all = SelfMaxStore.getAllKeys(ctx);
            for (java.util.Map.Entry<Long, byte[]> e : all.entrySet()) {
                String plain = SelfMaxCrypto.decrypt(
                        e.getKey(), e.getValue(), wire);
                if (plain != null) {
                    return plain;
                }
                if (e.getKey() != chatId) {
                    plain = SelfMaxCrypto.decrypt(
                            chatId, e.getValue(), wire);
                    if (plain != null) {
                        return plain;
                    }
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Data-layer hook, called from the Lk5b constructor: returns the
     * decrypted text when the loaded message is one of ours and a held
     * key opens it, and the original text in every other case. The
     * stored row keeps the ciphertext; only the in-memory object is
     * decrypted, so every display path (bubbles, previews, quotes)
     * sees plaintext. Never throws.
     */
    public static String onMessageLoaded(Context ctx, long chatId, String text) {
        try {
            if (ctx == null || text == null) {
                return text;
            }
            if (!SelfMaxCrypto.looksEncrypted(text)) {
                return text;
            }
            String plain = tryDecrypt(ctx, chatId, text);
            return plain != null ? plain : text;
        } catch (Throwable t) {
            return text;
        }
    }

    /**
     * Render hook. rawText is the message text as stored (Lk5b;->g),
     * display is the CharSequence the loader was about to show.
     * Returns decrypted text for paired chats, a wrong-key placeholder
     * when the envelope is ours but no held key opens it, and the
     * untouched display in every other case.
     *
     * The wire text is taken from rawText when it looks like an
     * envelope, and otherwise from the display text: the two can
     * disagree for a just-sent message (the stored text may still be
     * the original plaintext while the row already shows the
     * ciphertext that was sent), and showing the ciphertext in that
     * case is exactly the bug this fallback closes.
     */
    public static CharSequence onRender(Context ctx, long chatId,
                                        String rawText, CharSequence display) {
        // This entry sits on the message-list rendering path: it must
        // NEVER throw, not even an Error. Any failure anywhere inside
        // returns the display text untouched, exactly as the unpatched
        // app would show it.
        try {
            if (ctx == null) {
                return display;
            }
            renderCalls++;
            boolean rawEnc = rawText != null
                    && SelfMaxCrypto.looksEncrypted(rawText);
            boolean dispEnc = display != null
                    && SelfMaxCrypto.looksEncrypted(display.toString());
            String wire = null;
            if (rawEnc) {
                wire = rawText;
            } else if (dispEnc) {
                wire = display.toString();
            }
            if (wire == null) {
                return display;
            }
            String fp = SelfMaxCrypto.fingerprint(wire);
            String plain = tryDecrypt(ctx, chatId, wire);
            if (plain != null) {
                recordRender(chatId, rawEnc, dispEnc, fp, "ok");
                return plain;
            }
            if (!SelfMaxStore.getAllKeys(ctx).isEmpty()) {
                recordRender(chatId, rawEnc, dispEnc, fp, "wrongkey");
                return WRONG_KEY_PLACEHOLDER;
            }
            recordRender(chatId, rawEnc, dispEnc, fp, "nokey");
            return display;
        } catch (Throwable t) {
            return display;
        }
    }
}
