package one.me.selfmax;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Map;

/**
 * Plain JVM test runner for SelfMaxHooks and SelfMaxStore, compiled
 * against the minimal Android stubs in test/stubs:
 *   javac -d out $(find src test -name '*.java')
 *   java -cp out one.me.selfmax.SelfMaxHooksTest
 * Exits non-zero on the first failed check.
 *
 * The point of this suite is the fail-safe contract of the two smali
 * hook entries: whatever the store does (including throwing), the
 * render entry returns the display text unchanged and the send entry
 * returns the original text, so the helper can never break the host
 * app's message paths.
 */
public final class SelfMaxHooksTest {

    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) {
            System.out.println("FAIL: " + name);
            System.exit(1);
        }
        passed++;
        System.out.println("PASS: " + name);
    }

    /** A Context whose SharedPreferences access always blows up. */
    private static final class ThrowingContext extends Context {
        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            throw new RuntimeException("simulated storage failure");
        }
    }

    /** In-memory SharedPreferences backed by a plain map. */
    private static final class MapPrefs implements SharedPreferences {

        final Map<String, Object> map = new HashMap<String, Object>();

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        public Map<String, ?> getAll() {
            return new HashMap<String, Object>(map);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                @Override
                public Editor putBoolean(String key, boolean value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor putString(String key, String value) {
                    map.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    map.remove(key);
                    return this;
                }

                @Override
                public void apply() {
                }

                @Override
                public boolean commit() {
                    return true;
                }
            };
        }
    }

    /** A Context serving one shared in-memory prefs file. */
    private static final class MapContext extends Context {

        final MapPrefs prefs = new MapPrefs();

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return prefs;
        }
    }

    public static void main(String[] args) {
        long chatId = 424242L;
        Context broken = new ThrowingContext();
        Context empty = new MapContext();

        byte[] key = SelfMaxCrypto.deriveKey("test phrase", chatId);
        String envelope = SelfMaxCrypto.encrypt(chatId, key, "secret text");
        check("fixture envelope produced", envelope != null);

        // Render path with a broken store: display must survive.
        check("render: plain text, broken store, display unchanged",
                "hello".equals(SelfMaxHooks.onRender(broken, chatId, "hello", "hello")));
        check("render: envelope, broken store, display unchanged",
                "shown".equals(SelfMaxHooks.onRender(broken, chatId, envelope, "shown")));
        check("render: envelope, no key stored, display unchanged",
                "shown".equals(SelfMaxHooks.onRender(empty, chatId, envelope, "shown")));

        // Send path with a broken store: original text must survive,
        // and a command must still be consumed rather than sent.
        check("send: plain text, broken store, text unchanged",
                "hello".equals(SelfMaxHooks.onSend(broken, chatId, "hello")));
        check("send: /smx status, broken store, consumed",
                SelfMaxHooks.onSend(broken, chatId, "/smx status") == null);

        // Full round trip through commands on a working store.
        MapContext ctx = new MapContext();
        check("command /smx <phrase> is consumed",
                SelfMaxHooks.onSend(ctx, chatId, "/smx test phrase") == null);
        check("chat is enabled after pairing command",
                SelfMaxStore.isEnabled(ctx, chatId) && SelfMaxStore.hasKey(ctx, chatId));
        CharSequence wire = SelfMaxHooks.onSend(ctx, chatId, "hello");
        check("send after pairing returns ciphertext, not plaintext",
                wire != null && !"hello".contentEquals(wire)
                        && SelfMaxCrypto.looksEncrypted(wire.toString()));
        check("render decrypts the wire text back",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId, wire.toString(), wire.toString())));
        check("render decrypts even when the message carries a different chat id",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId + 777, wire.toString(), wire.toString())));
        // The reported 1.0.5 bug: for a just-sent message the stored
        // text can still be the original plaintext while the row
        // already shows the ciphertext that was sent. The render hook
        // must decrypt the display text in that case, not show the wire.
        check("render decrypts the display text when the stored text is plaintext",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId, "hello", wire.toString())));
        check("render decrypts the display text when the stored text is null",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId, null, wire.toString())));
        // Cross-id case: the key was paired under one id, the message
        // was encrypted under another (the render chat id). The stored
        // key tried with the render id as AAD must still open it.
        byte[] keyA = SelfMaxStore.getKey(ctx, chatId);
        String wireB = SelfMaxCrypto.encrypt(chatId + 777, keyA, "cross");
        check("fixture cross-id envelope produced", wireB != null);
        check("render decrypts a cross-id envelope via the stored key",
                "cross".equals(SelfMaxHooks.onRender(
                        ctx, chatId + 777, wireB, wireB)));
        // The message pipeline can turn the wire's decorative spaces
        // into non-breaking spaces; decoding must tolerate that.
        String nbspWire = wire.toString().replace(' ', '\u00A0');
        check("render decrypts a wire whose spaces became non-breaking spaces",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId, nbspWire, nbspWire)));
        check("command /smx debug is consumed",
                SelfMaxHooks.onSend(ctx, chatId, "/smx debug") == null);
        MapContext other = new MapContext();
        SelfMaxHooks.onSend(other, 999L, "/smx another phrase");
        check("render with only a wrong key held shows the placeholder",
                SelfMaxHooks.WRONG_KEY_PLACEHOLDER.equals(SelfMaxHooks.onRender(
                        other, 999L, wire.toString(), wire.toString())));
        check("command /smx off is consumed",
                SelfMaxHooks.onSend(ctx, chatId, "/smx off") == null);
        check("send after /smx off returns plaintext again",
                "hello".equals(SelfMaxHooks.onSend(ctx, chatId, "hello")));
        // Render diagnostics for /smx debug: a successful decrypt is
        // recorded as ok, a plain render leaves the diagnosis alone
        // but still counts as a render call, and a wrong-key render
        // is recorded as wrongkey.
        SelfMaxHooks.onSend(ctx, chatId, "/smx back on");
        String wire2 = SelfMaxCrypto.encrypt(
                chatId, SelfMaxStore.getKey(ctx, chatId), "hello");
        check("fixture envelope produced after re-pairing", wire2 != null);
        SelfMaxHooks.renderCalls = 0;
        SelfMaxHooks.lastRenderDiag = "none";
        check("render diag records a successful decrypt",
                "hello".equals(SelfMaxHooks.onRender(
                        ctx, chatId, wire2, wire2))
                        && SelfMaxHooks.lastRenderDiag.endsWith("ok")
                        && SelfMaxHooks.renderCalls == 1);
        SelfMaxHooks.onRender(ctx, chatId, "plain", "plain");
        check("plain render counts but leaves the diag alone",
                SelfMaxHooks.lastRenderDiag.endsWith("ok")
                        && SelfMaxHooks.renderCalls == 2);
        SelfMaxHooks.onRender(other, 999L, wire.toString(), wire.toString());
        check("render diag records a wrong-key render",
                SelfMaxHooks.lastRenderDiag.endsWith("wrongkey"));

        // 1.0.10 send diagnostics: sending records the wire
        // fingerprint and a passing self-test, and rendering that
        // exact wire is recorded against the send, while rendering an
        // older wire is not.
        SelfMaxHooks.lastSendDiag = "none";
        SelfMaxHooks.lastSendFp = null;
        SelfMaxHooks.sendWireRenderDiag = "none";
        MapContext diagCtx = new MapContext();
        long diagChat = 777001L;
        SelfMaxHooks.onSend(diagCtx, diagChat, "/smx diag phrase");
        CharSequence diagWire = SelfMaxHooks.onSend(diagCtx, diagChat, "diag hello");
        check("send after pairing returns a wire",
                diagWire != null && SelfMaxCrypto.looksEncrypted(diagWire.toString()));
        check("send diag records a passing self-test",
                SelfMaxHooks.lastSendDiag.startsWith("h=")
                        && SelfMaxHooks.lastSendDiag.contains("self=ok"));
        check("send fingerprint is recorded",
                SelfMaxHooks.lastSendFp != null
                        && SelfMaxHooks.lastSendFp.equals(
                                SelfMaxCrypto.fingerprint(diagWire.toString())));
        check("sent wire not yet seen at render",
                "none".equals(SelfMaxHooks.sendWireRenderDiag));
        check("render of the sent wire decrypts",
                "diag hello".equals(SelfMaxHooks.onRender(
                        diagCtx, diagChat, diagWire.toString(), diagWire.toString())));
        check("render of the sent wire is recorded as ok",
                "ok".equals(SelfMaxHooks.sendWireRenderDiag));
        check("render short diag carries the outcome",
                SelfMaxHooks.lastRenderShort.startsWith("ok"));
        check("render diag keeps the outcome last",
                SelfMaxHooks.lastRenderDiag.endsWith("ok"));
        CharSequence diagWire2 = SelfMaxHooks.onSend(diagCtx, diagChat, "another");
        check("second send returns a wire",
                diagWire2 != null && SelfMaxCrypto.looksEncrypted(diagWire2.toString()));
        check("second send resets the sent-wire render record",
                "none".equals(SelfMaxHooks.sendWireRenderDiag));
        SelfMaxHooks.onRender(diagCtx, diagChat, diagWire.toString(), diagWire.toString());
        check("render of the older wire does not mark the new send",
                "none".equals(SelfMaxHooks.sendWireRenderDiag));

        // 1.0.11 data-layer hook: decrypts a loaded envelope, leaves
        // everything else untouched, never throws on a broken store.
        MapContext loadCtx = new MapContext();
        long loadChat = 777002L;
        SelfMaxHooks.onSend(loadCtx, loadChat, "/smx load phrase");
        CharSequence loadWire = SelfMaxHooks.onSend(loadCtx, loadChat, "loaded hello");
        check("load fixture wire produced",
                loadWire != null && SelfMaxCrypto.looksEncrypted(loadWire.toString()));
        check("onMessageLoaded decrypts a loaded envelope",
                "loaded hello".equals(SelfMaxHooks.onMessageLoaded(
                        loadCtx, loadChat, loadWire.toString())));
        check("onMessageLoaded leaves plain text alone",
                "plain".equals(SelfMaxHooks.onMessageLoaded(loadCtx, loadChat, "plain")));
        check("onMessageLoaded leaves a wrong-key wire alone",
                loadWire.toString().equals(SelfMaxHooks.onMessageLoaded(
                        other, 999L, loadWire.toString())));
        check("onMessageLoaded tolerates a null context",
                "plain".equals(SelfMaxHooks.onMessageLoaded(null, loadChat, "plain")));
        check("onMessageLoaded tolerates a broken store",
                loadWire.toString().equals(SelfMaxHooks.onMessageLoaded(
                        broken, loadChat, loadWire.toString())));
        check("onMessageLoaded tolerates null text",
                SelfMaxHooks.onMessageLoaded(loadCtx, loadChat, null) == null);

        System.out.println("SelfMaxHooksTest: " + passed + " checks passed");
    }
}
