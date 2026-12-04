package android.content;

/**
 * Minimal JVM stub of android.content.SharedPreferences, only for
 * running the SelfMax helper tests off-device. Covers exactly the
 * methods SelfMaxStore uses.
 */
public interface SharedPreferences {

    boolean getBoolean(String key, boolean defValue);

    String getString(String key, String defValue);

    java.util.Map<String, ?> getAll();

    Editor edit();

    interface Editor {

        Editor putBoolean(String key, boolean value);

        Editor putString(String key, String value);

        Editor remove(String key);

        void apply();

        boolean commit();
    }
}
