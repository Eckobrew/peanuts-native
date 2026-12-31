package com.plza.recomp;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.net.ssl.HttpsURLConnection;

public final class DriverManager {
    private DriverManager() {}

    public static final int MAX_FILES = 256;
    public static final int MAX_META = 64 * 1024;
    public static final long MAX_BYTES = 512L << 20;
    private static final String INSTALLING = ".installing";
    private static final String REPLACED = ".replaced-";
    private static final Object LOCK = new Object();

    public static final String[][] REPOS = {
            {"MrPurple666/purple-turnip", "Mr. Purple Turnip"},
            {"K11MCH1/AdrenoToolsDrivers", "KIMCHI Turnip"},
            {"whitebelyash/freedreno_turnip-CI", "whitebelyash Turnip CI"},
            {"Weab-chan/freedreno_turnip-CI", "Weab-chan Freedreno CI"},
            {"crueter/GameHub-8Elite-Drivers", "GameHub Adreno 8xx"},
            {"StevenMXZ/Adreno-Tools-Drivers", "StevenMXZ Turnip and Qualcomm"},
            {"JimVulkan/mali-panvk", "PanVK for Mali"},
    };

    public static final class Info {
        public final File dir;
        public final String name;
        public final String version;
        public final String vendor;
        public final String library;

        Info(File dir, JSONObject m) {
            this.dir = dir;
            this.name = m.optString("name", dir.getName());
            this.version = m.optString("driverVersion", "");
            this.vendor = m.optString("vendor", "");
            this.library = m.optString("libraryName", "");
        }

        public String label() {
            return version.isEmpty() ? name : name + " (" + version + ")";
        }
    }

    public static final class Asset {
        public final String repo;
        public final String tag;
        public final String name;
        public final String url;
        public final long size;

        Asset(String repo, String tag, String name, String url, long size) {
            this.repo = repo;
            this.tag = tag;
            this.name = name;
            this.url = url;
            this.size = size;
        }

        public String label() {
            return tag + "\n" + name + String.format(Locale.US, " (%.1f MB)", size / 1048576.0);
        }
    }

    public static File root(Context c) {
        return new File(c.getFilesDir(), "gpu_drivers");
    }

    public static List<Info> installed(Context c) {
        List<Info> out = new ArrayList<>();
        File[] list = root(c).listFiles(d -> d.isDirectory() && !d.getName().startsWith("."));
        if (list == null) return out;
        Arrays.sort(list);
        for (File d : list) {
            JSONObject m = readMeta(new File(d, "meta.json"));
            if (m != null && new File(d, m.optString("libraryName", "-")).isFile()) {
                out.add(new Info(d, m));
            }
        }
        return out;
    }

    public static Info selected(Context c) {
        String s = PlzaPrefs.gpuDriver(c);
        if (s.isEmpty()) return null;
        for (Info i : installed(c)) {
            if (i.dir.getName().equals(s)) return i;
        }
        return null;
    }

    public static String selectedLabel(Context c) {
        Info i = selected(c);
        return i == null ? "System Vulkan" : i.label();
    }

    public static void select(Context c, Info i) {
        PlzaPrefs.setGpuDriver(c, i == null ? "" : i.dir.getName());
    }

    public static boolean delete(Context c, Info i) {
        if (i == null) return false;
        boolean sel = i.dir.getName().equals(PlzaPrefs.gpuDriver(c));
        ObbFormat.deleteTree(i.dir);
        boolean removed = !i.dir.exists();
        if (removed && sel) PlzaPrefs.setGpuDriver(c, "");
        return removed;
    }

    public static Info install(Context c, Uri uri) throws IOException {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open selected driver zip.");
            String last = uri.getLastPathSegment();
            String fb = last == null ? "driver" : last.replaceAll(".*[/:]", "").replaceAll("(?i)\\.zip$", "");
            return install(c, in, fb);
        }
    }

    public static Info install(Context c, InputStream zin, String fallbackName) throws IOException {
        File rootDir = root(c);
        synchronized (LOCK) {
            if (!rootDir.isDirectory() && !rootDir.mkdirs()) {
                throw new IOException("Cannot create " + rootDir);
            }
            recover(rootDir);
            File tmp = new File(rootDir, INSTALLING);
            if (!tmp.mkdirs()) throw new IOException("Cannot create " + tmp);
            try {
                File dir = unpack(rootDir, tmp, zin, fallbackName);
                JSONObject m = readMeta(new File(dir, "meta.json"));
                if (m == null) throw new IOException("Cannot read installed meta.json");
                return new Info(dir, m);
            } finally {
                ObbFormat.deleteTree(tmp);
            }
        }
    }

    public static List<Asset> listAssets(String repo) throws IOException, JSONException {
        HttpsURLConnection conn = open("https://api.github.com/repos/" + repo + "/releases?per_page=30", "application/vnd.github+json");
        String body;
        try (InputStream in = conn.getInputStream()) {
            body = new String(readAll(in), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
        List<Asset> out = new ArrayList<>();
        JSONArray rels = new JSONArray(body);
        for (int k = 0; k < rels.length(); k++) {
            JSONObject r = rels.getJSONObject(k);
            if (r.optBoolean("draft")) continue;
            String tag = r.optString("tag_name", r.optString("name", "?"));
            JSONArray assets = r.optJSONArray("assets");
            if (assets == null) continue;
            for (int j = 0; j < assets.length(); j++) {
                JSONObject a = assets.getJSONObject(j);
                String name = a.optString("name", "");
                String url = a.optString("browser_download_url", "");
                if (name.toLowerCase(Locale.ROOT).endsWith(".zip") && url.startsWith("https://")) {
                    out.add(new Asset(repo, tag, name, url, a.optLong("size", 0)));
                }
            }
        }
        return out;
    }

    public static Info downloadAndInstall(Context c, Asset asset) throws IOException {
        if (asset.size > MAX_BYTES) throw new IOException("Driver zip exceeds 512 MB limit.");
        File tmp = File.createTempFile("driver-", ".zip", c.getCacheDir());
        try {
            HttpsURLConnection conn = open(asset.url, "application/octet-stream");
            try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if ((total += n) > MAX_BYTES) throw new IOException("Download exceeds 512 MB limit.");
                    out.write(buf, 0, n);
                }
            } finally {
                conn.disconnect();
            }
            try (InputStream in = new FileInputStream(tmp)) {
                return install(c, in, asset.name.replaceAll("(?i)(\\.adpkg)?\\.zip$", ""));
            }
        } finally {
            tmp.delete();
        }
    }

    private static HttpsURLConnection open(String url, String accept) throws IOException {
        URL u = new URL(url);
        if (!"https".equals(u.getProtocol())) throw new IOException("Only HTTPS downloads are allowed.");
        HttpsURLConnection conn = (HttpsURLConnection) u.openConnection();
        conn.setRequestProperty("User-Agent", "PLZA-Android");
        conn.setRequestProperty("Accept", accept);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code == 403 || code == 429) {
            conn.disconnect();
            throw new IOException("GitHub rate limit reached; try again later.");
        }
        if (code != 200) {
            conn.disconnect();
            throw new IOException("GitHub returned HTTP " + code);
        }
        return conn;
    }

    private static void recover(File rootDir) {
        File[] list = rootDir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String n = f.getName();
            if (INSTALLING.equals(n)) ObbFormat.deleteTree(f);
            else if (n.startsWith(REPLACED)) {
                File target = new File(rootDir, n.substring(REPLACED.length()));
                if (target.exists() || !f.renameTo(target)) ObbFormat.deleteTree(f);
            }
        }
    }

    private static File unpack(File rootDir, File tmp, InputStream zin, String fallbackName) throws IOException {
        try (ZipInputStream z = new ZipInputStream(zin)) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            int files = 0;
            long total = 0;
            while ((e = z.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = new File(e.getName().replace('\\', '/')).getName();
                if (name.isEmpty() || name.startsWith(".")) continue;
                if (++files > MAX_FILES) throw new IOException("Too many files in zip (not a driver package).");
                try (OutputStream out = new FileOutputStream(new File(tmp, name))) {
                    int n;
                    while ((n = z.read(buf)) > 0) {
                        if ((total += n) > MAX_BYTES) throw new IOException("Driver zip exceeds 512 MB unpacked.");
                        out.write(buf, 0, n);
                    }
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("Invalid or damaged driver zip: " + e.getMessage(), e);
        }

        JSONObject meta = readMeta(new File(tmp, "meta.json"));
        if (meta == null) throw new IOException("No valid meta.json found in zip.");
        String lib = meta.optString("libraryName", "");
        if (lib.isEmpty() || lib.contains("/") || lib.contains("\\") || !new File(tmp, lib).isFile()) {
            throw new IOException("meta.json references missing library: " + lib);
        }
        String safeName = safe(meta.optString("name", ""));
        if (safeName.isEmpty()) safeName = safe(fallbackName);
        if (safeName.isEmpty()) safeName = "driver";

        File dir = new File(rootDir, safeName);
        File old = new File(rootDir, REPLACED + safeName);
        ObbFormat.deleteTree(old);
        if (dir.exists() && !dir.renameTo(old)) throw new IOException("Cannot replace existing driver " + safeName);
        if (!tmp.renameTo(dir)) {
            if (old.exists()) old.renameTo(dir);
            throw new IOException("Cannot move driver into " + dir);
        }
        ObbFormat.deleteTree(old);
        return dir;
    }

    private static String safe(String s) {
        String t = s.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^[._]+", "");
        return t.length() > 64 ? t.substring(0, 64) : t;
    }

    private static JSONObject readMeta(File f) {
        if (!f.isFile() || f.length() > MAX_META) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new JSONObject(new String(readAll(in), StandardCharsets.UTF_8));
        } catch (IOException | JSONException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
