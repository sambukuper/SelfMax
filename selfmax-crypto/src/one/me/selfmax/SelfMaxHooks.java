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

    private SelfMaxHooks() {
    }

    /**
     * Send hook. Returns the text to actually send: the original text
     * when encryption is off, the wire ciphertext when on, or null to
     * block the send (too long / crypto failure), with a toast shown.
     */
    public static CharSequence onSend(Context ctx, long chatId, CharSequence text) {
        if (text == null || ctx == null) {
            return text;
        }
        if (!SelfMaxStore.isEnabled(ctx, chatId)) {
            return text;
        }
        byte[] key = SelfMaxStore.getKey(ctx, chatId);
        if (key == null) {
            return text;
        }
        String wire = SelfMaxCrypto.encrypt(chatId, key, text.toString());
        if (wire == null) {
            try {
                Toast.makeText(ctx,
                        "SelfMax: message too long for encryption, not sent",
                        Toast.LENGTH_LONG).show();
            } catch (Exception ignored) {
                // Fail closed even if the toast itself cannot be shown.
            }
            return null;
        }
        return wire;
    }

    /**
     * Render hook. rawText is the message text as stored (Lk5b;->g),
     * display is the CharSequence the loader was about to show.
     * Returns decrypted text for paired chats, a wrong-key placeholder
     * when the envelope is ours but the key does not match, and the
     * untouched display in every other case.
     */
    public static CharSequence onRender(Context ctx, long chatId,
                                        String rawText, CharSequence display) {
        if (ctx == null || rawText == null) {
            return display;
        }
        if (!SelfMaxCrypto.looksEncrypted(rawText)) {
            return display;
        }
        if (!SelfMaxStore.isEnabled(ctx, chatId)) {
            return display;
        }
        byte[] key = SelfMaxStore.getKey(ctx, chatId);
        if (key == null) {
            return display;
        }
        String plain = SelfMaxCrypto.decrypt(chatId, key, rawText);
        if (plain == null) {
            return WRONG_KEY_PLACEHOLDER;
        }
        return plain;
    }
}
