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
                    // Two short toasts: one long message gets ellipsized
                    // on device, so the render diagnosis gets its own
                    // toast, shown first because it is the one that
                    // decides the next fix.
                    toast(ctx, "SelfMax render: calls=" + renderCalls
                            + " last=" + lastRenderDiag);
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
            String diag = "chat=" + chatId
                    + " raw=" + (rawEnc ? "Y" : "N")
                    + " disp=" + (dispEnc ? "Y" : "N") + " ";
            if (SelfMaxStore.isEnabled(ctx, chatId)) {
                byte[] key = SelfMaxStore.getKey(ctx, chatId);
                if (key != null) {
                    String plain = SelfMaxCrypto.decrypt(chatId, key, wire);
                    if (plain != null) {
                        lastRenderDiag = diag + "ok";
                        return plain;
                    }
                }
            }
            // Fallback: the chat id a loaded message carries is not
            // guaranteed to be the id the send path paired this chat
            // under (the send path takes the id from the chat screen's
            // Chat model, the render path from the message row). Try
            // every held key, each with its own stored id feeding the
            // salt/AAD, so a match is still an exact cryptographic
            // match, never a guess. Each key is also tried with the
            // message's chat id as AAD, which covers the case where
            // the message was encrypted under the render chat id
            // while the key was paired under a different id.
            java.util.Map<Long, byte[]> all = SelfMaxStore.getAllKeys(ctx);
            for (java.util.Map.Entry<Long, byte[]> e : all.entrySet()) {
                String plain = SelfMaxCrypto.decrypt(
                        e.getKey(), e.getValue(), wire);
                if (plain != null) {
                    lastRenderDiag = diag + "ok";
                    return plain;
                }
                if (e.getKey() != chatId) {
                    plain = SelfMaxCrypto.decrypt(
                            chatId, e.getValue(), wire);
                    if (plain != null) {
                        lastRenderDiag = diag + "ok";
                        return plain;
                    }
                }
            }
            if (!all.isEmpty()) {
                lastRenderDiag = diag + "wrongkey";
                return WRONG_KEY_PLACEHOLDER;
            }
            lastRenderDiag = diag + "nokey";
            return display;
        } catch (Throwable t) {
            return display;
        }
    }
}
