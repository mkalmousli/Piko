package com.piko.launcher.core;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The last known app list on disk. Only a head start for {@link AppIndexer}: anything odd about it means "no file". */
final class AppIndexFile {

    private static final int MAGIC = 0x50494b31, END = 0x454e4421;
    private static final int MAX_APPS = 20000;

    private AppIndexFile() {
    }

    /** Null when missing, damaged or written for another language. */
    static List<AppInfo> read(Context context, String locale) {
        return read(new File(context.getFilesDir(), "app_index"), locale);
    }

    static void write(Context context, String locale, List<AppInfo> apps) {
        write(new File(context.getFilesDir(), "app_index"), locale, apps);
    }

    static List<AppInfo> read(File file, String locale) {
        if (!file.exists()) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            if (in.readInt() != MAGIC || !in.readUTF().equals(locale)) return null;
            int n = in.readInt();
            if (n <= 0 || n > MAX_APPS) return null;
            List<AppInfo> apps = new ArrayList<>(n);
            for (int i = 0; i < n; i++) apps.add(new AppInfo(in.readUTF(), in.readUTF(), in.readUTF()));
            return in.readInt() == END ? apps : null;
        } catch (IOException e) {
            return null;
        }
    }

    static void write(File file, String locale, List<AppInfo> apps) {
        File tmp = new File(file.getPath() + ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
                out.writeInt(MAGIC);
                out.writeUTF(locale);
                out.writeInt(apps.size());
                for (AppInfo app : apps) {
                    out.writeUTF(app.packageName);
                    out.writeUTF(app.activityName);
                    out.writeUTF(app.label);
                }
                out.writeInt(END);
            }
            if (!tmp.renameTo(file)) tmp.delete();
        } catch (IOException e) {
            tmp.delete();
        }
    }
}
