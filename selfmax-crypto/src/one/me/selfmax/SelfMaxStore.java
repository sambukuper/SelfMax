package one.me.selfmax;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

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
    // Chats known to have no stored key. Keeps the render path from
    // re-reading SharedPreferences for every encrypted-looking message
    // in a chat that was never paired.
    private static final Set<Long> NO_KEY_CACHE = new HashSet<Long>();
    // Snapshot of every stored key, keyed by the chat id it was stored
    // under. The render path uses it as a fallback: the chat id carried
    // by a loaded message is not guaranteed to be the same id the send
    // path paired under, so a message is tried against every held key
    // (the key's own stored id feeds the salt/AAD, so a match is exact).
    private static Map<Long, byte[]> ALL_KEYS_CACHE = null;

    private SelfMaxStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx, long chatId) {
        // Any storage failure means "off": the store must never throw
        // into the send or render paths.
        try {
            return prefs(ctx).getBoolean("enabled_" + chatId, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setEnabled(Context ctx, long chatId, boolean enabled) {
        try {
            prefs(ctx).edit().putBoolean("enabled_" + chatId, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Derived key for a chat, or null when no phrase was set. */
    public static byte[] getKey(Context ctx, long chatId) {
        synchronized (KEY_CACHE) {
            byte[] cached = KEY_CACHE.get(chatId);
            if (cached != null) {
                return cached;
            }
            if (NO_KEY_CACHE.contains(chatId)) {
                return null;
            }
        }
        String b64;
        try {
            b64 = prefs(ctx).getString("key_" + chatId, null);
        } catch (Throwable t) {
            return null;
        }
        if (b64 == null) {
            synchronized (KEY_CACHE) {
                NO_KEY_CACHE.add(chatId);
            }
            return null;
        }
        try {
            byte[] key = Base64.decode(b64, Base64.NO_WRAP);
            if (key.length != 32) {
                return null;
            }
            synchronized (KEY_CACHE) {
                KEY_CACHE.put(chatId, key);
                NO_KEY_CACHE.remove(chatId);
            }
            return key;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean hasKey(Context ctx, long chatId) {
        return getKey(ctx, chatId) != null;
    }

    /**
     * Every stored chat key, keyed by the chat id it was stored under.
     * Used by the render fallback. Never throws; empty when storage
     * fails or nothing is paired.
     */
    public static Map<Long, byte[]> getAllKeys(Context ctx) {
        synchronized (KEY_CACHE) {
            if (ALL_KEYS_CACHE != null) {
                return ALL_KEYS_CACHE;
            }
        }
        Map<Long, byte[]> out = new HashMap<Long, byte[]>();
        try {
            Map<String, ?> all = prefs(ctx).getAll();
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String name = e.getKey();
                if (name == null || !name.startsWith("key_")) {
                    continue;
                }
                long id;
                try {
                    id = Long.parseLong(name.substring(4));
                } catch (NumberFormatException nfe) {
                    continue;
                }
                Object v = e.getValue();
                if (!(v instanceof String)) {
                    continue;
                }
                try {
                    byte[] key = Base64.decode((String) v, Base64.NO_WRAP);
                    if (key.length == 32) {
                        out.put(id, key);
                    }
                } catch (Throwable ignored) {
                    // A single corrupt entry must not break the rest.
                }
            }
        } catch (Throwable t) {
            // Fall through with whatever was collected.
        }
        synchronized (KEY_CACHE) {
            ALL_KEYS_CACHE = out;
        }
        return out;
    }

    private static void invalidateAllKeys() {
        synchronized (KEY_CACHE) {
            ALL_KEYS_CACHE = null;
        }
    }

    /** Derives the key from a phrase, stores it, and enables the chat. */
    public static boolean setPhrase(Context ctx, long chatId, String phrase) {
        try {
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
                    NO_KEY_CACHE.remove(chatId);
                }
                invalidateAllKeys();
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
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
        try {
            prefs(ctx).edit()
                    .remove("key_" + chatId)
                    .remove("enabled_" + chatId)
                    .apply();
        } catch (Throwable ignored) {
        }
        synchronized (KEY_CACHE) {
            KEY_CACHE.remove(chatId);
            NO_KEY_CACHE.add(chatId);
        }
        invalidateAllKeys();
    }
}
