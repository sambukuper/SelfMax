package android.content;

/**
 * Minimal JVM stub of android.content.Context, only for running the
 * SelfMax helper tests off-device. Not part of the shipped code: the
 * CI dexing step compiles only selfmax-crypto/src against the real
 * android.jar.
 */
public abstract class Context {

    public static final int MODE_PRIVATE = 0;

    public abstract SharedPreferences getSharedPreferences(String name, int mode);
}
