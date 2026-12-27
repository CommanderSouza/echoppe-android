package local.echoppe.android;

import android.os.ParcelFileDescriptor;

/** What the store does with Shizuku's rights, and nothing else. An answer is null or what went wrong. */
interface IHelper {
    /** Shizuku calls this when the helper has to go. */
    void destroy() = 16777114;
    /** Installs one app from its APK, and the parts that belong to it if there are any. */
    String install(in ParcelFileDescriptor[] files, in long[] sizes) = 1;
    /** Uninstalls an app for this user. */
    String remove(String packageName) = 2;
}
