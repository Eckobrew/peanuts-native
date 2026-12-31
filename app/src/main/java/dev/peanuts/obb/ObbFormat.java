package dev.peanuts.obb;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Pure-Java specification, validator, and resume-safe extractor for Pokémon Legends: Z-A OBB archives
 * ({@code main.<versionCode>.dev.nxnative.android.plza.obb}). No Android imports: JVM tests run it directly.
 */
public final class ObbFormat {
    private ObbFormat() {}

    public static final int FORMAT = 1;
    public static final String TITLE_ID = "0100F43008C44000";
    public static final String APP_ID = "dev.nxnative.android.plza";
    public static final String MANIFEST_NAME = "plza-obb.json";
    public static final String RECEIPT_NAME = ".obb-installed.json";

    private static final int MAX_MANIFEST_BYTES = 16 << 20;
    private static final int IO_BUF = 1 << 20;
    private static final long PROGRESS_STEP = 4L << 20;
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SAFE_ID = Pattern.compile("[0-9A-Za-z._-]{8,128}");

    public static final class Entry {
        public final String path;
        public final long size;
        public final String sha256;

        public Entry(String path, long size, String sha256) {
            this.path = path;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    public static final class Manifest {
        public final int format;
        public final String titleId;
        public final String name;
        public final int versionCode;
        public final String packVersion;
        public final String obbId;
        public final List<Entry> files;
        public final long totalBytes;

        Manifest(int format, String titleId, String name, int versionCode, String packVersion, String obbId, List<Entry> files) {
            this.format = format;
            this.titleId = titleId;
            this.name = name;
            this.versionCode = versionCode;
            this.packVersion = packVersion;
            this.obbId = obbId;
            this.files = Collections.unmodifiableList(files);
            long total = 0;
            for (Entry e : files) total += e.size;
            this.totalBytes = total;
        }
    }

    public static final class Receipt {
        public final String obbId;
        public final String titleId;
        public final String sourceName;
        public final long sourceSize;
        public final long installedAt;

        Receipt(String obbId, String titleId, String sourceName, long sourceSize, long installedAt) {
            this.obbId = obbId;
            this.titleId = titleId;
            this.sourceName = sourceName;
            this.sourceSize = sourceSize;
            this.installedAt = installedAt;
        }
    }

    public interface Progress {
        void onProgress(String phase, String currentPath, long bytesDone, long bytesTotal, int filesDone, int filesTotal);
    }

    public static String expectedName(int versionCode, String packageName) {
        return "main." + versionCode + "." + packageName + ".obb";
    }

    /** Picks main.<versionCode>.<pkg>.obb if present, else the highest numeric versionCode matching main.*.<pkg>.obb. */
    public static File findBestObb(File obbDir, String packageName, int versionCode) {
        if (obbDir == null || !obbDir.isDirectory() || packageName == null || packageName.isEmpty()) return null;
        File[] list = obbDir.listFiles();
        if (list == null) return null;
        Pattern p = Pattern.compile("^main\\.(\\d+)\\." + Pattern.quote(packageName) + "\\.obb$");
        File exact = null, best = null;
        long bestVc = -1;
        for (File f : list) {
            if (!f.isFile() || f.length() == 0) continue;
            Matcher m = p.matcher(f.getName());
            if (!m.matches()) continue;
            long vc;
            try { vc = Long.parseLong(m.group(1)); } catch (NumberFormatException e) { continue; }
            if (vc == versionCode) exact = f;
            if (vc > bestVc) { bestVc = vc; best = f; }
        }
        return exact != null ? exact : best;
    }

    /** Strict relative POSIX path validation: refuses absolute paths, backslashes, empty segments, '.', '..' and NULs. */
    public static String safeRelativePath(String raw) throws IOException {
        if (raw == null || raw.isEmpty()) throw new IOException("Empty entry path in OBB");
        if (raw.startsWith("/") || raw.indexOf('\\') >= 0 || raw.indexOf('\0') >= 0)
            throw new IOException("Unsafe entry path in OBB: " + raw);
        if (raw.endsWith("/")) throw new IOException("Directory path not allowed in manifest: " + raw);
        String[] parts = raw.split("/", -1);
        for (String s : parts) {
            if (s.isEmpty() || ".".equals(s) || "..".equals(s))
                throw new IOException("Unsafe path segment in OBB: " + raw);
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    public static Manifest parseManifest(String json) throws IOException {
        Object rootObj = new JsonReader(json).parse();
        if (!(rootObj instanceof Map)) throw new IOException("OBB manifest root must be a JSON object");
        Map<String, Object> root = (Map<String, Object>) rootObj;
        int fmt = (int) reqLong(root, "format");
        if (fmt != FORMAT) throw new IOException("Unsupported OBB format " + fmt + " (expected " + FORMAT + ")");
        String tid = reqString(root, "title_id").toUpperCase(Locale.ROOT);
        if (!TITLE_ID.equals(tid)) throw new IOException("OBB is for title " + tid + ", expected " + TITLE_ID);
        String name = optString(root, "name", "Pokémon Legends: Z-A");
        int vc = (int) optLong(root, "version_code", 0);
        String packVer = optString(root, "pack_version", "");
        String obbId = reqString(root, "obb_id");
        if (!SAFE_ID.matcher(obbId).matches()) throw new IOException("Invalid obb_id: " + obbId);
        Object filesObj = root.get("files");
        if (!(filesObj instanceof List)) throw new IOException("OBB manifest missing files array");
        List<Object> arr = (List<Object>) filesObj;
        List<Entry> entries = new ArrayList<>(arr.size());
        Set<String> seen = new HashSet<>();
        boolean hasNup = false, hasPackTsv = false;
        for (Object item : arr) {
            if (!(item instanceof Map)) throw new IOException("OBB manifest file entry must be an object");
            Map<String, Object> m = (Map<String, Object>) item;
            String path = safeRelativePath(reqString(m, "path"));
            if (!seen.add(path)) throw new IOException("Duplicate entry in OBB manifest: " + path);
            if (MANIFEST_NAME.equals(path) || RECEIPT_NAME.equals(path))
                throw new IOException("Reserved entry path in OBB manifest: " + path);
            long size = reqLong(m, "size");
            if (size < 0) throw new IOException("Negative file size for " + path);
            String sha = reqString(m, "sha256").toLowerCase(Locale.ROOT);
            if (!HEX64.matcher(sha).matches()) throw new IOException("Invalid SHA-256 for " + path);
            if ("game.nup".equals(path)) hasNup = true;
            if ("pack/pack.tsv".equals(path)) hasPackTsv = true;
            entries.add(new Entry(path, size, sha));
        }
        if (!hasNup) throw new IOException("OBB manifest missing required game.nup");
        if (!hasPackTsv) throw new IOException("OBB manifest missing required pack/pack.tsv");
        return new Manifest(fmt, tid, name, vc, packVer, obbId, entries);
    }

    public static Manifest readManifest(File obbFile) throws IOException {
        try (ZipFile zf = new ZipFile(obbFile, StandardCharsets.UTF_8)) {
            ZipEntry ze = zf.getEntry(MANIFEST_NAME);
            if (ze == null) throw new IOException("OBB missing " + MANIFEST_NAME);
            byte[] data = readLimited(zf.getInputStream(ze), MAX_MANIFEST_BYTES);
            return parseManifest(new String(data, StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unchecked")
    public static Receipt readReceipt(File targetDir) {
        File f = new File(targetDir, RECEIPT_NAME);
        if (!f.isFile() || f.length() > 65536) return null;
        try {
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            Map<String, Object> m = (Map<String, Object>) new JsonReader(s).parse();
            return new Receipt(reqString(m, "obb_id"), optString(m, "title_id", ""),
                    optString(m, "source_name", ""), optLong(m, "source_size", 0), optLong(m, "installed_at", 0));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public static boolean isInstalled(File targetDir) {
        if (targetDir == null || !targetDir.isDirectory()) return false;
        File nup = new File(targetDir, "game.nup");
        File packTsv = new File(targetDir, "pack/pack.tsv");
        return nup.isFile() && nup.length() > 0 && packTsv.isFile() && packTsv.length() > 0;
    }

    public static boolean matchesObb(File targetDir, File obbFile) {
        if (!isInstalled(targetDir) || obbFile == null || !obbFile.isFile()) return false;
        Receipt r = readReceipt(targetDir);
        if (r == null) return false;
        try {
            Manifest m = readManifest(obbFile);
            if (!r.obbId.equals(m.obbId)) return false;
            for (Entry e : m.files) {
                File f = new File(targetDir, e.path);
                if (!f.isFile() || f.length() != e.size) return false;
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Extracts a ZIP64 OBB from a regular File into staging, verifies every SHA-256 (resuming verified files), and swaps into targetDir. */
    public static Manifest installFromZipFile(File obbFile, File targetDir, AtomicBoolean cancel, Progress progress) throws IOException {
        if (obbFile == null || !obbFile.isFile()) throw new IOException("OBB file not found: " + obbFile);
        Manifest manifest;
        File staging = new File(targetDir.getParentFile(), targetDir.getName() + ".staging");
        if (!staging.isDirectory() && !staging.mkdirs()) throw new IOException("Cannot create staging directory: " + staging);
        String stagingCanon = staging.getCanonicalPath() + File.separator;

        try (ZipFile zf = new ZipFile(obbFile, StandardCharsets.UTF_8)) {
            ZipEntry me = zf.getEntry(MANIFEST_NAME);
            if (me == null) throw new IOException("OBB missing " + MANIFEST_NAME);
            manifest = parseManifest(new String(readLimited(zf.getInputStream(me), MAX_MANIFEST_BYTES), StandardCharsets.UTF_8));

            Set<String> expected = new HashSet<>();
            for (Entry e : manifest.files) expected.add(e.path);
            Enumeration<? extends ZipEntry> all = zf.entries();
            while (all.hasMoreElements()) {
                ZipEntry ze = all.nextElement();
                if (ze.isDirectory()) continue;
                String zn = ze.getName();
                if (MANIFEST_NAME.equals(zn)) continue;
                safeRelativePath(zn);
                if (!expected.contains(zn)) throw new IOException("Unexpected unlisted file in OBB: " + zn);
            }

            long total = manifest.totalBytes;
            long done = 0;
            int filesDone = 0;
            int filesTotal = manifest.files.size();
            byte[] buf = new byte[IO_BUF];

            for (Entry e : manifest.files) {
                checkCancel(cancel);
                File dest = resolveInside(staging, stagingCanon, e.path);
                if (dest.isFile() && dest.length() == e.size && sha256File(dest, cancel).equals(e.sha256)) {
                    done += e.size;
                    filesDone++;
                    report(progress, "verifying", e.path, done, total, filesDone, filesTotal);
                    continue;
                }
                ZipEntry ze = zf.getEntry(e.path);
                if (ze == null || ze.isDirectory()) throw new IOException("Missing file in OBB: " + e.path);
                File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                    throw new IOException("Cannot create folder: " + parent);
                File part = new File(parent, dest.getName() + ".part");
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                MessageDigest md = sha256();
                long written = 0, lastReport = done;
                try (InputStream in = zf.getInputStream(ze); OutputStream out = new FileOutputStream(part)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        checkCancel(cancel);
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        written += n;
                        if (done + written - lastReport >= PROGRESS_STEP) {
                            lastReport = done + written;
                            report(progress, "extracting", e.path, lastReport, total, filesDone, filesTotal);
                        }
                    }
                    out.flush();
                } catch (IOException ex) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    throw ex;
                }
                if (written != e.size) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    throw new IOException("Size mismatch for " + e.path + " (" + written + " != " + e.size + ")");
                }
                String got = toHex(md.digest());
                if (!got.equals(e.sha256)) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    throw new IOException("SHA-256 mismatch for " + e.path);
                }
                Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                done += written;
                filesDone++;
                report(progress, "extracting", e.path, done, total, filesDone, filesTotal);
            }
        }

        writeReceipt(staging, manifest, obbFile.getName(), obbFile.length());
        swapIn(staging, targetDir);
        report(progress, "done", "", manifest.totalBytes, manifest.totalBytes, manifest.files.size(), manifest.files.size());
        return manifest;
    }

    /** Streams a ZIP64 OBB from an InputStream (e.g. Android SAF picker) into a clean staging dir, verifies all hashes, and swaps into targetDir. */
    public static Manifest installFromInputStream(InputStream raw, String sourceName, long sourceSize, File targetDir,
                                                  AtomicBoolean cancel, Progress progress) throws IOException {
        File staging = new File(targetDir.getParentFile(), targetDir.getName() + ".staging");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new IOException("Cannot create staging directory: " + staging);
        String stagingCanon = staging.getCanonicalPath() + File.separator;

        Manifest manifest = null;
        Map<String, Entry> byPath = new LinkedHashMap<>();
        Map<String, Long> gotSizes = new HashMap<>();
        Map<String, String> gotHashes = new HashMap<>();
        byte[] buf = new byte[IO_BUF];
        long done = 0;
        int filesDone = 0;

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw, IO_BUF), StandardCharsets.UTF_8)) {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                checkCancel(cancel);
                if (ze.isDirectory()) { zis.closeEntry(); continue; }
                String name = ze.getName();
                if (MANIFEST_NAME.equals(name)) {
                    byte[] data = readLimited(zis, MAX_MANIFEST_BYTES);
                    manifest = parseManifest(new String(data, StandardCharsets.UTF_8));
                    for (Entry e : manifest.files) byPath.put(e.path, e);
                    zis.closeEntry();
                    continue;
                }
                safeRelativePath(name);
                if (RECEIPT_NAME.equals(name)) throw new IOException("Reserved file in OBB stream: " + name);
                if (manifest != null && !byPath.containsKey(name))
                    throw new IOException("Unexpected unlisted file in OBB stream: " + name);
                File dest = resolveInside(staging, stagingCanon, name);
                File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                    throw new IOException("Cannot create folder: " + parent);
                MessageDigest md = sha256();
                long written = 0, lastReport = done;
                long expectedTotal = manifest != null ? manifest.totalBytes : Math.max(0, sourceSize);
                int expectedFiles = manifest != null ? manifest.files.size() : 0;
                try (OutputStream out = new FileOutputStream(dest)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        checkCancel(cancel);
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        written += n;
                        if (done + written - lastReport >= PROGRESS_STEP) {
                            lastReport = done + written;
                            report(progress, "extracting", name, lastReport, expectedTotal, filesDone, expectedFiles);
                        }
                    }
                    out.flush();
                }
                if (manifest != null) {
                    Entry e = byPath.get(name);
                    if (written != e.size) throw new IOException("Size mismatch for " + name + " (" + written + " != " + e.size + ")");
                    String got = toHex(md.digest());
                    if (!got.equals(e.sha256)) throw new IOException("SHA-256 mismatch for " + name);
                    gotSizes.put(name, written);
                    gotHashes.put(name, got);
                } else {
                    gotSizes.put(name, written);
                    gotHashes.put(name, toHex(md.digest()));
                }
                done += written;
                filesDone++;
                report(progress, "extracting", name, done, manifest != null ? manifest.totalBytes : Math.max(0, sourceSize),
                        filesDone, manifest != null ? manifest.files.size() : 0);
                zis.closeEntry();
            }
        } catch (IOException ex) {
            deleteTree(staging);
            throw ex;
        }

        if (manifest == null) {
            deleteTree(staging);
            throw new IOException("OBB missing " + MANIFEST_NAME);
        }
        if (gotSizes.size() != byPath.size()) {
            deleteTree(staging);
            throw new IOException("OBB is incomplete (" + gotSizes.size() + " of " + byPath.size() + " files)");
        }
        for (Entry e : manifest.files) {
            Long sz = gotSizes.get(e.path);
            String h = gotHashes.get(e.path);
            if (sz == null || sz != e.size || !e.sha256.equals(h)) {
                deleteTree(staging);
                throw new IOException("Integrity check failed for " + e.path);
            }
        }
        writeReceipt(staging, manifest, sourceName == null ? "" : sourceName, sourceSize);
        swapIn(staging, targetDir);
        report(progress, "done", "", manifest.totalBytes, manifest.totalBytes, manifest.files.size(), manifest.files.size());
        return manifest;
    }

    private static void swapIn(File staging, File targetDir) throws IOException {
        File backup = new File(targetDir.getParentFile(), targetDir.getName() + ".old");
        deleteTree(backup);
        boolean hadOld = targetDir.exists();
        if (hadOld && !targetDir.renameTo(backup))
            throw new IOException("Cannot move existing install aside: " + targetDir);
        if (!staging.renameTo(targetDir)) {
            if (hadOld) {
                //noinspection ResultOfMethodCallIgnored
                backup.renameTo(targetDir);
            }
            throw new IOException("Cannot activate extracted OBB at " + targetDir);
        }
        if (hadOld) deleteTree(backup);
    }

    private static void writeReceipt(File dir, Manifest m, String sourceName, long sourceSize) throws IOException {
        String json = "{\n"
                + "  \"format\": " + FORMAT + ",\n"
                + "  \"obb_id\": \"" + escapeJson(m.obbId) + "\",\n"
                + "  \"title_id\": \"" + escapeJson(m.titleId) + "\",\n"
                + "  \"source_name\": \"" + escapeJson(sourceName) + "\",\n"
                + "  \"source_size\": " + sourceSize + ",\n"
                + "  \"installed_at\": " + System.currentTimeMillis() + "\n"
                + "}\n";
        Files.write(new File(dir, RECEIPT_NAME).toPath(), json.getBytes(StandardCharsets.UTF_8));
    }

    private static File resolveInside(File root, String rootCanonWithSep, String rel) throws IOException {
        File dest = new File(root, rel);
        String canon = dest.getCanonicalPath();
        if (!canon.startsWith(rootCanonWithSep)) throw new IOException("Entry escapes target directory: " + rel);
        return dest;
    }

    private static void checkCancel(AtomicBoolean cancel) throws IOException {
        if (cancel != null && cancel.get()) throw new IOException("cancelled");
    }

    private static void report(Progress p, String phase, String path, long done, long total, int fDone, int fTotal) {
        if (p != null) p.onProgress(phase, path, done, total, fDone, fTotal);
    }

    public static String sha256File(File f, AtomicBoolean cancel) throws IOException {
        MessageDigest md = sha256();
        byte[] buf = new byte[IO_BUF];
        try (InputStream in = new FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                checkCancel(cancel);
                md.update(buf, 0, n);
            }
        }
        return toHex(md.digest());
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
    }

    private static String toHex(byte[] b) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new IOException("OBB manifest exceeds limit");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String escapeJson(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    private static String reqString(Map<String, Object> m, String k) throws IOException {
        Object v = m.get(k);
        if (!(v instanceof String)) throw new IOException("Manifest field '" + k + "' must be a string");
        return (String) v;
    }

    private static String optString(Map<String, Object> m, String k, String def) {
        Object v = m.get(k);
        return v instanceof String ? (String) v : def;
    }

    private static long reqLong(Map<String, Object> m, String k) throws IOException {
        Object v = m.get(k);
        if (!(v instanceof Long)) throw new IOException("Manifest field '" + k + "' must be an integer");
        return (Long) v;
    }

    private static long optLong(Map<String, Object> m, String k, long def) {
        Object v = m.get(k);
        return v instanceof Long ? (Long) v : def;
    }

    /** Minimal RFC 8259 JSON parser (no Android dependency). */
    private static final class JsonReader {
        private final String s;
        private int i;

        JsonReader(String s) { this.s = s == null ? "" : s; }

        Object parse() throws IOException {
            ws();
            Object v = val();
            ws();
            if (i != s.length()) throw err("Trailing characters");
            return v;
        }

        private void ws() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') i++;
                else break;
            }
        }

        private Object val() throws IOException {
            ws();
            if (i >= s.length()) throw err("Unexpected EOF");
            char c = s.charAt(i);
            if (c == '{') return obj();
            if (c == '[') return arr();
            if (c == '"') return str();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return num();
            throw err("Unexpected char '" + c + "'");
        }

        private Map<String, Object> obj() throws IOException {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            ws();
            if (peek('}')) { i++; return m; }
            while (true) {
                ws();
                if (!peek('"')) throw err("Expected string key");
                String k = str();
                ws();
                if (!peek(':')) throw err("Expected ':'");
                i++;
                m.put(k, val());
                ws();
                if (peek('}')) { i++; return m; }
                if (!peek(',')) throw err("Expected ',' or '}'");
                i++;
            }
        }

        private List<Object> arr() throws IOException {
            i++;
            List<Object> l = new ArrayList<>();
            ws();
            if (peek(']')) { i++; return l; }
            while (true) {
                l.add(val());
                ws();
                if (peek(']')) { i++; return l; }
                if (!peek(',')) throw err("Expected ',' or ']'");
                i++;
            }
        }

        private String str() throws IOException {
            i++;
            StringBuilder b = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw err("Unterminated escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': case '\\': case '/': b.append(e); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'n': b.append('\n'); break;
                        case 'r': b.append('\r'); break;
                        case 't': b.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("Short unicode escape");
                            String h = s.substring(i, i + 4);
                            i += 4;
                            try { b.append((char) Integer.parseInt(h, 16)); }
                            catch (NumberFormatException ex) { throw err("Bad unicode escape"); }
                            break;
                        default: throw err("Bad escape \\" + e);
                    }
                } else if (c < 0x20) {
                    throw err("Control character in string");
                } else {
                    b.append(c);
                }
            }
            throw err("Unterminated string");
        }

        private Long num() throws IOException {
            int start = i;
            if (peek('-')) i++;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i < s.length() && (s.charAt(i) == '.' || s.charAt(i) == 'e' || s.charAt(i) == 'E'))
                throw err("Floating-point numbers unsupported in OBB manifest");
            try { return Long.parseLong(s.substring(start, i)); }
            catch (NumberFormatException ex) { throw err("Bad integer"); }
        }

        private void expect(String tok) throws IOException {
            if (!s.startsWith(tok, i)) throw err("Expected " + tok);
            i += tok.length();
        }

        private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }
        private IOException err(String msg) { return new IOException("Invalid JSON at " + i + ": " + msg); }
    }
}
