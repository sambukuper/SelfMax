package android.util;

/**
 * Minimal JVM stub of android.util.Base64, only for running the
 * SelfMax helper tests off-device. Delegates to java.util.Base64,
 * whose standard alphabet and padding match Android's NO_WRAP mode
 * for the strings SelfMaxStore produces and consumes.
 */
public final class Base64 {

    public static final int NO_WRAP = 2;

    private Base64() {
    }

    public static byte[] decode(String str, int flags) {
        return java.util.Base64.getDecoder().decode(str);
    }

    public static String encodeToString(byte[] input, int flags) {
        return java.util.Base64.getEncoder().encodeToString(input);
    }
}
