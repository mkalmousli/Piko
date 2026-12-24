package com.piko.launcher.util;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.widget.Toast;

import com.piko.launcher.R;
import com.piko.launcher.core.AppInfo;
import com.piko.launcher.core.WebSearchEngines;

/**
 * Every outward-facing Intent Piko fires lives here: app launch/management,
 * dialer, and the WhatsApp shortcuts. WhatsApp only documents chat deep
 * links (wa.me); voice/video use a widely relied-upon extra-based intent
 * that several third-party launchers ship, with a graceful fallback to the
 * chat screen if the installed WhatsApp build doesn't honour it.
 */
public final class IntentUtil {

    private static final String WHATSAPP_PACKAGE = "com.whatsapp";
    private static final String WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b";

    private IntentUtil() {
    }

    public static void launchApp(Context context, AppInfo app) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setComponent(new ComponentName(app.packageName, app.activityName));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, R.string.no_results, Toast.LENGTH_SHORT).show();
        }
    }

    public static void openAppInfo(Context context, String packageName) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + packageName));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        start(context, intent);
    }

    /** Starts the intent, or shows a toast when nothing can (or may) handle it. */
    private static void start(Context context, Intent intent) {
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(context, R.string.no_handler, Toast.LENGTH_SHORT).show();
        }
    }

    public static void uninstall(Context context, String packageName) {
        Intent intent = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + packageName));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            // Some OEM package installers reject ACTION_DELETE outright (or the app is a
            // protected system package); ACTION_UNINSTALL_PACKAGE is the documented fallback.
            try {
                Intent fallback = new Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:" + packageName));
                fallback.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(fallback);
            } catch (Exception e2) {
                Toast.makeText(context, R.string.uninstall_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** Opens the dialer pre-filled; never requires a runtime permission. */
    public static void dial(Context context, String phoneNumber) {
        Intent intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phoneNumber)));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        start(context, intent);
    }

    /** Places the call directly. Caller must already hold CALL_PHONE. */
    public static void callDirect(Context context, String phoneNumber) {
        Intent intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(phoneNumber)));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            dial(context, phoneNumber);
        }
    }

    /** Opens the default SMS app with a conversation pre-selected; no permission required. */
    public static void sendSms(Context context, String phoneNumber) {
        Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phoneNumber)));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        start(context, intent);
    }

    public static boolean isWhatsAppInstalled(Context context) {
        return resolveWhatsAppPackage(context) != null;
    }

    public static void whatsAppMessage(Context context, String phoneNumber) {
        String pkg = resolveWhatsAppPackage(context);
        if (pkg == null) {
            Toast.makeText(context, R.string.whatsapp_not_installed, Toast.LENGTH_SHORT).show();
            return;
        }
        String digits = internationalDigits(context, phoneNumber);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits));
        Compat.setPackage(intent, pkg);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Compat.setPackage(intent, null);
            start(context, intent);
        }
    }

    public static void whatsAppCall(Context context, String phoneNumber, boolean video) {
        String pkg = resolveWhatsAppPackage(context);
        if (pkg == null) {
            Toast.makeText(context, R.string.whatsapp_not_installed, Toast.LENGTH_SHORT).show();
            return;
        }
        String jid = internationalDigits(context, phoneNumber) + "@s.whatsapp.net";
        Intent intent = new Intent(Intent.ACTION_VIEW);
        Compat.setPackage(intent, pkg);
        intent.setClassName(pkg, pkg + ".voipcalling.VoipActivity");
        intent.putExtra("jid", jid);
        intent.putExtra("call_type", video ? "video" : "voice");
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            // Undocumented activity not present on this WhatsApp build: fall back to chat.
            whatsAppMessage(context, phoneNumber);
        }
    }

    private static String resolveWhatsAppPackage(Context context) {
        PackageManager pm = context.getPackageManager();
        if (isInstalled(pm, WHATSAPP_PACKAGE)) return WHATSAPP_PACKAGE;
        if (isInstalled(pm, WHATSAPP_BUSINESS_PACKAGE)) return WHATSAPP_BUSINESS_PACKAGE;
        return null;
    }

    private static boolean isInstalled(PackageManager pm, String packageName) {
        try {
            pm.getPackageInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Opens the given engine id (see {@link WebSearchEngines}) with the query pre-filled. */
    public static void webSearch(Context context, String engineId, String query) {
        String url = com.piko.launcher.core.Prefs.get(context).engineById(engineId).urlFor(query);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        start(context, intent);
    }

    /** Opens the system Contacts app on this contact's detail page. */
    public static void openContactInfo(Context context, long contactId) {
        if (android.os.Build.VERSION.SDK_INT < 5) return;
        Uri uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId);
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        start(context, intent);
    }

    public static void copyToClipboard(Context context, String label, String text) {
        com.piko.launcher.util.Compat.copyToClipboard(context, label, text);
        Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
    }

    /** WhatsApp only accepts full international numbers: digits with the country code, no "+", "00" or "(0)". */
    private static String internationalDigits(Context context, String phoneNumber) {
        if (phoneNumber == null) return "";
        String number = phoneNumber.trim();
        // Anything after a pause or extension mark is dialled later and isn't part of the number.
        for (int i = 0; i < number.length(); i++) {
            char c = number.charAt(i);
            if (c == ',' || c == ';') {
                number = number.substring(0, i);
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        boolean plus = number.startsWith("+");
        if (plus) number = number.replace("(0)", "");
        for (int i = 0; i < number.length(); i++) {
            int digit = Character.digit(number.charAt(i), 10);
            if (digit >= 0) sb.append(digit);
        }
        String digits = sb.toString();
        if (plus) return digits;
        String local = toInternational(context, digits);
        if (local != null) return local;
        return digits.startsWith("00") ? digits.substring(2) : digits;
    }

    /** Adds the SIM's (or network's) country code to a national number; null when that isn't possible. */
    private static String toInternational(Context context, String digits) {
        if (android.os.Build.VERSION.SDK_INT < 21) return null;
        android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                context.getSystemService(Context.TELEPHONY_SERVICE);
        if (tm == null) return null;
        try {
            String country = tm.getSimCountryIso();
            if (country == null || country.length() == 0) country = tm.getNetworkCountryIso();
            if (country == null || country.length() == 0) return null;
            String e164 = android.telephony.PhoneNumberUtils.formatNumberToE164(
                    digits, country.toUpperCase(java.util.Locale.ENGLISH));
            return e164 == null ? null : e164.substring(1);
        } catch (RuntimeException e) {
            // Devices without telephony may throw instead of returning an empty country.
            return null;
        }
    }
}
