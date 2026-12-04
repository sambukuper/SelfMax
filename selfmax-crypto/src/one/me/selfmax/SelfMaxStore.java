package one.me.selfmax;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-chat key storage for SelfMax V2.
 *
 * SharedPreferences file "selfmax_crypto":
 *   enabled_<chatId> : boolean
 *   key_<chatId>     : Base64 of the 32-byte derived key (never the phrase)
 *
 * Derived keys are cached in memory and dropped when settings change.
 * Storing the derived key instead of the phrase means a leaked prefs
 * file does not reveal a phrase the user may reuse elsewhere; on a
 * rooted device the derived key itself is still extractable, which is
 * a documented V2 limitation (no Keystore wrapping yet).
 */
public final class SelfMaxStore {

    private static final String PREFS = "selfmax_crypto";
    private static final Map<Long, byte[]> KEY_CACHE = new HashMap<Long, byte[]>();

    private SelfMaxStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx, long chatId) {
        return prefs(ctx).getBoolean("enabled_" + chatId, false);
    }

    public static void setEnabled(Context ctx, long chatId, boolean enabled) {
        prefs(ctx).edit().putBoolean("enabled_" + chatId, enabled).apply();
    }

    /** Derived key for a chat, or null when no phrase was set. */
    public static byte[] getKey(Context ctx, long chatId) {
        synchronized (KEY_CACHE) {
            byte[] cached = KEY_CACHE.get(chatId);
            if (cached != null) {
                return cached;
            }
        }
        String b64 = prefs(ctx).getString("key_" + chatId, null);
        if (b64 == null) {
            return null;
        }
        try {
            byte[] key = Base64.decode(b64, Base64.NO_WRAP);
            if (key.length != 32) {
                return null;
            }
            synchronized (KEY_CACHE) {
                KEY_CACHE.put(chatId, key);
            }
            return key;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean hasKey(Context ctx, long chatId) {
        return getKey(ctx, chatId) != null;
    }

    /** Derives the key from a phrase, stores it, and enables the chat. */
    public static boolean setPhrase(Context ctx, long chatId, String phrase) {
        byte[] key = SelfMaxCrypto.deriveKey(phrase, chatId);
        if (key == null) {
            return false;
        }
        String b64 = Base64.encodeToString(key, Base64.NO_WRAP);
        boolean ok = prefs(ctx).edit()
                .putString("key_" + chatId, b64)
                .putBoolean("enabled_" + chatId, true)
                .commit();
        if (ok) {
            synchronized (KEY_CACHE) {
                KEY_CACHE.put(chatId, key);
            }
        }
        return ok;
    }

    /** Accepts a pairing string ("SMX1....") instead of a raw phrase. */
    public static boolean setPairing(Context ctx, long chatId, String pairing) {
        String phrase = SelfMaxCrypto.decodePairing(pairing);
        if (phrase == null) {
            return false;
        }
        return setPhrase(ctx, chatId, phrase);
    }

    /** Removes the stored key and the enabled flag for a chat. */
    public static void clear(Context ctx, long chatId) {
        prefs(ctx).edit()
                .remove("key_" + chatId)
                .remove("enabled_" + chatId)
                .apply();
        synchronized (KEY_CACHE) {
            KEY_CACHE.remove(chatId);
        }
    }
}
