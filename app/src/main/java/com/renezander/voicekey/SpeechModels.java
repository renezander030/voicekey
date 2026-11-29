package com.renezander.voicekey;

import android.content.Context;
import org.json.JSONArray;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import javax.net.ssl.HttpsURLConnection;

final class SpeechModels {
    private static final String PREFERENCE = "speechModel";
    private static final ExecutorService DOWNLOAD = Executors.newSingleThreadExecutor();
    private static volatile List<Model> catalog;
    private static volatile String busy = "";
    private static volatile String status = "";

    record Part(String name, long bytes, String sha256) { }
    record Model(String id, String title, String languages, String language, String kind,
                 String repository, String revision, List<Part> files) {
        Path directory(Context context) { return context.getNoBackupFilesDir().toPath().resolve(id); }
        long bytes() { return files.stream().mapToLong(Part::bytes).sum(); }

        boolean installed(Context context) {
            Path folder = directory(context);
            for (Part part : files) {
                if (folder.resolve(part.name()).toFile().length() != part.bytes()) return false;
            }
            return true;
        }

        boolean hasFiles(Context context) {
            Path folder = directory(context);
            for (Part part : files) {
                if (Files.exists(folder.resolve(part.name())) || Files.exists(folder.resolve(part.name() + ".part"))) return true;
            }
            return false;
        }

        String file(Context context, String suffix) {
            for (Part part : files) {
                if (part.name().endsWith(suffix)) return directory(context).resolve(part.name()).toString();
            }
            throw new IllegalArgumentException(suffix);
        }
    }

    static synchronized List<Model> catalog(Context context) {
        if (catalog != null) return catalog;
        try (var data = context.getAssets().open("speech-models.json")) {
            var entries = new JSONArray(new String(data.readAllBytes(), StandardCharsets.UTF_8));
            var models = new ArrayList<Model>();
            for (int i = 0; i < entries.length(); i++) {
                var entry = entries.getJSONObject(i);
                var files = entry.getJSONArray("files");
                var parts = new ArrayList<Part>();
                for (int j = 0; j < files.length(); j++) {
                    var part = files.getJSONObject(j);
                    parts.add(new Part(part.getString("name"), part.getLong("bytes"), part.getString("sha256")));
                }
                models.add(new Model(entry.getString("id"), entry.getString("title"), entry.getString("languages"),
                        entry.getString("language"), entry.getString("kind"), entry.getString("repository"),
                        entry.getString("revision"), List.copyOf(parts)));
            }
            return catalog = List.copyOf(models);
        } catch (IOException | org.json.JSONException error) {
            throw new IllegalStateException("Offline model catalog is unavailable", error);
        }
    }

    static Model active(Context context) {
        String id = DictationText.prefs(context).getString(PREFERENCE, "parakeet-v3-int8");
        for (Model model : catalog(context)) {
            if (model.id().equals(id) && model.installed(context)) return model;
        }
        return null;
    }

    static void select(Context context, Model model) {
        if (!model.installed(context)) return;
        DictationText.prefs(context).edit().putString(PREFERENCE, model.id()).apply();
        LocalSpeech.DECODER.execute(() -> {
            if (!model.equals(active(context))) return;
            LocalSpeech.unloadIfDifferent(model);
        });
    }

    static String busy() { return busy; }
    static String status() { return status; }

    static synchronized void download(Context context, Model model) {
        if (!busy.isEmpty()) return;
        Context app = context.getApplicationContext();
        busy = model.id();
        status = "Starting " + model.title() + " download…";
        DOWNLOAD.execute(() -> {
            try {
                install(app, model);
                if (active(app) == null) select(app, model);
                status = model.title() + " ready offline";
            } catch (IOException | RuntimeException error) {
                status = "Download failed. Check the connection and available storage, then retry.";
                android.util.Log.w("VoiceKey", "Speech model download failed", error);
            } finally {
                busy = "";
            }
        });
    }

    static synchronized void remove(Context context, Model model) {
        if (!busy.isEmpty()) return;
        Context app = context.getApplicationContext();
        busy = model.id();
        status = "Removing " + model.title() + "…";
        LocalSpeech.DECODER.execute(() -> {
            try {
                boolean selected = model.equals(active(app));
                if (selected) LocalSpeech.unload();
                Path folder = model.directory(app);
                for (Part part : model.files()) {
                    Files.deleteIfExists(folder.resolve(part.name()));
                    Files.deleteIfExists(folder.resolve(part.name() + ".part"));
                }
                if (selected) {
                    for (Model available : catalog(app)) {
                        if (available.installed(app)) {
                            select(app, available);
                            break;
                        }
                    }
                }
                status = model.title() + " removed";
            } catch (IOException | RuntimeException error) {
                status = "Could not finish removing " + model.title();
                android.util.Log.w("VoiceKey", "Speech model removal failed", error);
            } finally {
                busy = "";
            }
        });
    }

    private static void install(Context context, Model model) throws IOException {
        Path folder = model.directory(context);
        Files.createDirectories(folder);
        long done = 0;
        long total = model.bytes();
        for (Part part : model.files()) {
            Path file = folder.resolve(part.name());
            if (file.toFile().length() == part.bytes()) {
                done += part.bytes();
                continue;
            }
            Path temporary = folder.resolve(part.name() + ".part");
            Files.deleteIfExists(temporary);
            if (folder.toFile().getUsableSpace() < total - done) throw new IOException("Insufficient storage");
            URI url = URI.create("https://huggingface.co/" + model.repository() + "/resolve/"
                    + model.revision() + "/" + part.name());
            HttpsURLConnection connection = open(url);
            try {
                var digest = sha256();
                long count = 0;
                int reported = -1;
                try (var input = connection.getInputStream(); var output = new java.io.FileOutputStream(temporary.toFile())) {
                    byte[] buffer = new byte[128 * 1024];
                    for (int read; (read = input.read(buffer)) != -1; ) {
                        count += read;
                        if (count > part.bytes()) throw new IOException("Speech model exceeds expected size");
                        digest.update(buffer, 0, read);
                        output.write(buffer, 0, read);
                        int percent = (int) ((done + count) * 100 / total);
                        if (percent != reported) {
                            status = "Downloading " + model.title() + " · " + percent + "%";
                            reported = percent;
                        }
                    }
                    if (count != part.bytes() || !part.sha256().equals(Updates.hex(digest.digest()))) {
                        throw new IOException("Speech model integrity check failed");
                    }
                    output.getFD().sync();
                }
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                done += count;
            } finally {
                connection.disconnect();
                Files.deleteIfExists(temporary);
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static HttpsURLConnection open(URI uri) throws IOException {
        for (int redirects = 0; redirects <= 4; redirects++) {
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || host == null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || !(host.equals("huggingface.co") || host.endsWith(".cdn.hf.co")
                    || host.equals("cas-bridge.xethub.hf.co") || host.equals("cdn-lfs.hf.co"))) {
                throw new IOException("Untrusted speech model download host");
            }
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(30_000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            boolean keep = false;
            try {
                int response = connection.getResponseCode();
                if (response == 200) {
                    keep = true;
                    return connection;
                }
                String location = connection.getHeaderField("Location");
                if (response < 300 || response >= 400 || location == null) throw new IOException("Model unavailable");
                uri = uri.resolve(location);
            } finally {
                if (!keep) connection.disconnect();
            }
        }
        throw new IOException("Too many speech model redirects");
    }
}
