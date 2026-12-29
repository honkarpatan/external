package com.xhln.host;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight uncaught crash reporter writing to:
 *   androi_builder-report/com.xhln.host/crash_v<versionName>_YYYY-MM-DD_HH-mm-ss.txt
 */
public final class AbpCrashReportProvider extends ContentProvider {
    private static volatile boolean sInstalled = false;

    @Override
    public boolean onCreate() {
        final Context ctx = getContext();
        if (ctx != null && !sInstalled) {
            install(ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx);
        }
        return true;
    }

    public static synchronized void install(final Context appContext) {
        if (sInstalled || appContext == null) return;
        sInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable throwable) {
                try {
                    writeCrashReport(appContext, thread, throwable);
                } catch (Throwable ignored) {
                    // Never mask the original crash.
                } finally {
                    if (previous != null && previous != this) {
                        previous.uncaughtException(thread, throwable);
                    }
                }
            }
        });
    }

    private static void writeCrashReport(Context ctx, Thread thread, Throwable throwable) {
        String pkg = ctx.getPackageName();
        String versionName = "1.0";
        long versionCode = 1L;
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkg, 0);
            if (pi.versionName != null && pi.versionName.length() > 0) {
                versionName = pi.versionName;
            }
            if (Build.VERSION.SDK_INT >= 28) {
                versionCode = pi.getLongVersionCode();
            } else {
                //noinspection deprecation
                versionCode = pi.versionCode;
            }
        } catch (Throwable ignored) {
        }

        String safeVersion = versionName.replaceAll("[^a-zA-Z0-9._-]", "_");
        String timestamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        String fileName = "crash_v" + safeVersion + "_" + timestamp + ".txt";

        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        throwable.printStackTrace(pw);
        pw.flush();

        StringBuilder sb = new StringBuilder(1024);
        sb.append("MSCode crash report\n");
        sb.append("Time: ").append(timestamp).append("\n");
        sb.append("Thread: ").append(thread != null ? thread.getName() : "unknown").append("\n");
        sb.append("Package: ").append(pkg).append("\n");
        sb.append("Version: ").append(versionName).append(" (").append(versionCode).append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("ABI: ").append(Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown").append("\n");
        sb.append("\n");
        sb.append(sw.toString());

        byte[] payload = sb.toString().getBytes(StandardCharsets.UTF_8);

        List<File> candidates = new ArrayList<>();
        try {
            File publicRoot = Environment.getExternalStorageDirectory();
            if (publicRoot != null) {
                candidates.add(new File(publicRoot, "androi_builder-report/" + pkg));
            }
        } catch (Throwable ignored) {
        }
        try {
            File extFiles = ctx.getExternalFilesDir("androi_builder-report/" + pkg);
            if (extFiles != null) {
                candidates.add(extFiles);
            }
        } catch (Throwable ignored) {
        }
        try {
            candidates.add(new File(ctx.getFilesDir(), "androi_builder-report/" + pkg));
        } catch (Throwable ignored) {
        }

        for (File dir : candidates) {
            if (dir == null) continue;
            try {
                if (!dir.exists() && !dir.mkdirs()) continue;
                File out = new File(dir, fileName);
                FileOutputStream fos = new FileOutputStream(out, false);
                try {
                    fos.write(payload);
                    fos.flush();
                } finally {
                    fos.close();
                }
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
