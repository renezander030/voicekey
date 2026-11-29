package com.renezander.voicekey;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

final class Updates {
    static final String BASE = "https://hooks.renezander.com/apps/voicekey/";
    static final int JOB_ID = 45217;
    private static final long HOUR = 3_600_000L;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Object INSTALL_GATE = new Object();
    private static volatile boolean dictating;
    private static volatile boolean installing;

    static boolean beginDictation() {
        synchronized (INSTALL_GATE) {
            if (installing) return false;
            dictating = true;
            return true;
        }
    }

    static void endDictation() {
        synchronized (INSTALL_GATE) { dictating = false; }
    }

    static void endInstall() {
        synchronized (INSTALL_GATE) { installing = false; }
    }

    record Release(long code, String name, String url, String hash, long size) {
        static Release parse(JSONObject manifest) throws Exception {
            long code = manifest.getLong("versionCode");
            String name = manifest.getString("versionName");
            String url = manifest.getString("apk");
            String hash = manifest.getString("sha256");
            long size = manifest.getLong("size");
            if (code < 1 || code > Integer.MAX_VALUE || !name.matches("[0-9]+(\\.[0-9]+){1,3}")
                    || !url.equals(BASE + "releases/VoiceKey-" + code + ".apk")
                    || !hash.matches("[0-9a-f]{64}") || size < 1 || size > 1_000_000_000L
                    || manifest.getInt("minSdk") > Build.VERSION.SDK_INT
                    || !manifest.optString("packageName", "com.renezander.voicekey").equals("com.renezander.voicekey")) {
                throw new IOException("Invalid update metadata");
            }
            return new Release(code, name, url, hash, size);
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("updates", Context.MODE_PRIVATE); }
    static boolean enabled(Context c) { return BuildChannel.SELF_UPDATES && prefs(c).getBoolean("enabled", true); }
    static void enabled(Context c, boolean value) {
        prefs(c).edit().putBoolean("enabled", value).apply();
        schedule(c);
        if (value) onOpen(c);
    }
    static Intent permissionSettings(Context c) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
    }

    static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (!enabled(c)) { scheduler.cancel(JOB_ID); return; }
        if (scheduler.getPendingJob(JOB_ID) != null) return;
        scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, UpdateJob.class))
                .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(24 * HOUR).build());
    }

    static void onOpen(Context c) {
        if (!BuildChannel.SELF_UPDATES) return;
        schedule(c);
        if (enabled(c) && System.currentTimeMillis() - prefs(c).getLong("checked", 0) > 12 * HOUR) {
            check(c, false, null);
        } else {
            tryInstallStaged(c);
        }
    }

    static void check(Context context, boolean manual, Runnable completion) {
        check(context, manual, completion, () -> false);
    }

    static void check(Context context, boolean manual, Runnable completion, java.util.function.BooleanSupplier cancelled) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            try {
                if (!BuildChannel.SELF_UPDATES) return;
                if (!manual && (!enabled(app) || app.getSystemService(ConnectivityManager.class).isActiveNetworkMetered())) return;
                if (cancelled.getAsBoolean() || installing || confirmation(app) != null) return;
                status(app, "Checking for updates…");
                HttpsURLConnection request = connection(BASE + "latest.json");
                JSONObject manifest;
                try {
                    if (request.getResponseCode() != 200) throw new IOException("Update feed unavailable");
                    try (var body = request.getInputStream()) {
                        byte[] bytes = body.readNBytes(16_385);
                        if (bytes.length > 16_384) throw new IOException("Update feed too large");
                        manifest = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    }
                } finally { request.disconnect(); }
                Release release = Release.parse(manifest);
                long current = installed(app).getLongVersionCode();
                if (release.code <= current) {
                    status(app, "Up to date");
                    prefs(app).edit().putLong("checked", System.currentTimeMillis()).apply();
                    return;
                }
                if (!app.getPackageManager().canRequestPackageInstalls()) {
                    status(app, "Update " + release.name + " available · allow app updates to install it");
                    return;
                }
                File apk = staged(app);
                String known = prefs(app).getString("staged", "");
                if (!known.equals(manifest.toString()) || !apk.isFile() || apk.length() != release.size) {
                    status(app, "Downloading " + release.name + "…");
                    fetch(app, release, cancelled);
                    prefs(app).edit().putString("staged", manifest.toString()).commit();
                }
                prefs(app).edit().putLong("checked", System.currentTimeMillis()).apply();
                if (!cancelled.getAsBoolean()) install(app, manual);
            } catch (Exception e) {
                android.util.Log.w("VoiceKey", "Update check failed", e);
                if (!cancelled.getAsBoolean()) status(app, "Update check failed. Dictation is available offline.");
            } finally {
                if (completion != null) completion.run();
            }
        });
    }

    private static HttpsURLConnection connection(String address) throws IOException {
        HttpsURLConnection request = (HttpsURLConnection) new URL(address).openConnection();
        request.setConnectTimeout(15000);
        request.setReadTimeout(30000);
        request.setInstanceFollowRedirects(false);
        return request;
    }

    private static void fetch(Context c, Release release, java.util.function.BooleanSupplier cancelled) throws Exception {
        File part = new File(c.getNoBackupFilesDir(), "update.part.apk");
        HttpsURLConnection request = connection(release.url);
        try {
            if (request.getResponseCode() != 200) throw new IOException("APK download unavailable");
            try (var input = request.getInputStream(); var output = new FileOutputStream(part)) {
                byte[] buffer = new byte[128 * 1024];
                long left = release.size;
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (cancelled.getAsBoolean()) throw new IOException("Update job stopped");
                    if (read > left) throw new IOException("APK exceeds declared size");
                    output.write(buffer, 0, read);
                    left -= read;
                }
                if (left != 0) throw new IOException("APK download incomplete");
                output.getFD().sync();
            }
            verify(c, part, release);
            Files.move(part.toPath(), staged(c).toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            request.disconnect();
            part.delete();
        }
    }

    private static File staged(Context c) { return new File(c.getNoBackupFilesDir(), "update.apk"); }

    private static void verify(Context c, File file, Release release) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        if (file.length() != release.size) throw new IOException("APK size mismatch");
        try (var input = new FileInputStream(file)) {
            byte[] buffer = new byte[128 * 1024];
            for (int read; (read = input.read(buffer)) != -1;) digest.update(buffer, 0, read);
        }
        if (!hex(digest.digest()).equals(release.hash)) throw new IOException("APK checksum mismatch");
        PackageInfo candidate = c.getPackageManager().getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo current = installed(c);
        Set<String> trusted = signers(current);
        if (candidate == null || !c.getPackageName().equals(candidate.packageName)
                || candidate.getLongVersionCode() != release.code || release.code <= current.getLongVersionCode()
                || trusted.isEmpty() || !trusted.equals(signers(candidate))) throw new IOException("APK package, version or signer mismatch");
    }

    private static Set<String> signers(PackageInfo pkg) throws Exception {
        Set<String> result = new HashSet<>();
        if (pkg.signingInfo == null) return result;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (var signer : pkg.signingInfo.getApkContentsSigners()) {
            result.add(hex(digest.digest(signer.toByteArray())));
        }
        return result;
    }

    static String hex(byte[] digest) {
        StringBuilder text = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            text.append(Character.forDigit((value & 0xff) >>> 4, 16));
            text.append(Character.forDigit(value & 0xf, 16));
        }
        return text.toString();
    }

    @SuppressWarnings("deprecation")
    private static PackageInfo installed(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    static String version(Context c) {
        try { return installed(c).versionName; } catch (Exception e) { return ""; }
    }

    static void tryInstallStaged(Context context) {
        Context app = context.getApplicationContext();
        if (enabled(app) && prefs(app).contains("staged")) WORK.execute(() -> {
            try { install(app, false); }
            catch (Exception e) { status(app, "Installation failed. Check for updates to retry."); }
        });
    }

    private static void install(Context c, boolean manual) throws Exception {
        if (installing || (!manual && !enabled(c)) || !c.getPackageManager().canRequestPackageInstalls()
                || confirmation(c) != null) return;
        String metadata = prefs(c).getString("staged", null);
        if (metadata == null) return;
        Release release = Release.parse(new JSONObject(metadata));
        if (release.code <= installed(c).getLongVersionCode()) {
            clearAfterInstall(c);
            return;
        }
        if (dictating) { status(c, "Update ready after dictation"); return; }
        File apk = staged(c);
        verify(c, apk, release);
        synchronized (INSTALL_GATE) {
            if (dictating) {
                status(c, "Update ready after dictation");
                return;
            }
            installing = true;
        }
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        int id = -1;
        try {
            var params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            params.setSize(release.size);
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            id = installer.createSession(params);
            try (var session = installer.openSession(id); var input = new FileInputStream(apk)) {
                try (var dest = session.openWrite("base.apk", 0, release.size)) {
                    input.transferTo(dest);
                    session.fsync(dest);
                }
                var callback = new Intent(c, UpdateReceiver.class).setAction("com.renezander.voicekey.UPDATE_RESULT");
                PendingIntent pending = PendingIntent.getBroadcast(c, id, callback,
                        PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                status(c, "Installing " + release.name + "…");
                session.commit(pending.getIntentSender());
            }
        } catch (Exception e) {
            endInstall();
            if (id >= 0) installer.abandonSession(id);
            throw e;
        }
    }

    static Intent confirmation(Context c) {
        String uri = prefs(c).getString("confirmation", null);
        if (uri == null) return null;
        try { return Intent.parseUri(uri, 0); } catch (Exception ignored) { return null; }
    }

    static void clearAfterInstall(Context c) {
        prefs(c).edit().remove("staged").remove("confirmation").apply();
        staged(c).delete();
        status(c, "Up to date");
        endInstall();
    }

    static void status(Context c, String text) { prefs(c).edit().putString("status", text).apply(); }

    static void notifyConfirmation(Context c) {
        var manager = c.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_DEFAULT));
        var open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            manager.notify(JOB_ID, new Notification.Builder(c, "updates").setSmallIcon(R.drawable.app_icon)
                    .setContentTitle("VoiceKey update").setContentText("Android needs confirmation to finish installing.")
                    .setContentIntent(open).setAutoCancel(true).build());
        } catch (SecurityException ignored) { }
    }
}
