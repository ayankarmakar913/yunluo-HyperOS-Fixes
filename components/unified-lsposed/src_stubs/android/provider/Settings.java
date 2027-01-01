package android.provider;

import android.content.ContentResolver;
import android.net.Uri;

public final class Settings {
    public static final class Secure {
        public static int getInt(ContentResolver cr, String name, int def) { return def; }
        public static boolean putInt(ContentResolver cr, String name, int value) { return false; }
        public static Uri getUriFor(String name) { return null; }
    }

    public static final class Global {
        public static String getString(ContentResolver resolver, String name) { return null; }
        public static boolean putString(ContentResolver resolver, String name, String value) { return false; }
        public static Uri getUriFor(String name) { return null; }
    }
}
