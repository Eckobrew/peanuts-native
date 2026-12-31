package dev.peanuts.obb;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pure JVM tests for {@link ObbFormat}. Run with:
 * {@code java -cp <classes> dev.peanuts.obb.ObbFormatJvmTest [optional-external-obb]}
 */
public final class ObbFormatJvmTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void expectThrows(String what, Throwing r) {
        try {
            r.run();
        } catch (IOException e) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL: expected IOException for " + what);
    }

    @FunctionalInterface
    private interface Throwing { void run() throws IOException; }

    private static String sha256(byte[] b) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(b);
        StringBuilder s = new StringBuilder();
        for (byte x : d) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }

    private static File makeObb(File out, String titleId, Map<String, byte[]> files, boolean corruptSha, boolean injectExtra) throws Exception {
        StringBuilder entries = new StringBuilder();
        int idx = 0;
        StringBuilder idSeed = new StringBuilder();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            String h = corruptSha && e.getKey().equals("game.nup") ? "0".repeat(64) : sha256(e.getValue());
            if (idx++ > 0) entries.append(",\n");
            entries.append("    {\"path\": \"").append(e.getKey()).append("\", \"size\": ").append(e.getValue().length)
                    .append(", \"sha256\": \"").append(h).append("\"}");
            idSeed.append(e.getKey()).append(':').append(e.getValue().length).append(':').append(h).append(';');
        }
        String obbId = sha256(idSeed.toString().getBytes(StandardCharsets.UTF_8));
        String manifest = "{\n"
                + "  \"format\": 1,\n"
                + "  \"title_id\": \"" + titleId + "\",\n"
                + "  \"name\": \"Pokémon Legends: Z-A\",\n"
                + "  \"version_code\": 200300,\n"
                + "  \"pack_version\": \"393216\",\n"
                + "  \"obb_id\": \"" + obbId + "\",\n"
                + "  \"files\": [\n" + entries + "\n  ]\n}\n";
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out), StandardCharsets.UTF_8)) {
            zos.setLevel(0);
            ZipEntry me = new ZipEntry(ObbFormat.MANIFEST_NAME);
            zos.putNextEntry(me);
            zos.write(manifest.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
            if (injectExtra) {
                ZipEntry extra = new ZipEntry("rogue.txt");
                zos.putNextEntry(extra);
                zos.write("bad".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("plza-obb-jvmtest-");
        try {
            // 1. Safe path checks
            check("game.nup".equals(ObbFormat.safeRelativePath("game.nup")), "safe path simple");
            check("pack/shaders/v-1/dmsh_vk.lib".equals(ObbFormat.safeRelativePath("pack/shaders/v-1/dmsh_vk.lib")), "safe path nested");
            expectThrows("traversal ..", () -> ObbFormat.safeRelativePath("pack/../../evil"));
            expectThrows("absolute path", () -> ObbFormat.safeRelativePath("/etc/passwd"));
            expectThrows("backslash", () -> ObbFormat.safeRelativePath("pack\\foo"));
            expectThrows("empty segment", () -> ObbFormat.safeRelativePath("pack//foo"));

            // 2. findBestObb exact match and fallback across versionCode updates
            File obbDir = tmp.resolve("obbs").toFile();
            check(obbDir.mkdirs(), "mkdir obbs");
            File oldObb = new File(obbDir, "main.100000." + ObbFormat.APP_ID + ".obb");
            File newerObb = new File(obbDir, "main.200300." + ObbFormat.APP_ID + ".obb");
            File futureObb = new File(obbDir, "main.999999." + ObbFormat.APP_ID + ".obb");
            Files.write(oldObb.toPath(), new byte[] {1});
            Files.write(newerObb.toPath(), new byte[] {1});
            Files.write(futureObb.toPath(), new byte[] {1});
            check(newerObb.equals(ObbFormat.findBestObb(obbDir, ObbFormat.APP_ID, 200300)), "exact versionCode wins");
            check(futureObb.equals(ObbFormat.findBestObb(obbDir, ObbFormat.APP_ID, 555555)), "highest fallback wins");

            // 3. Valid ZipFile extraction + receipt + matchesObb + idempotent resume
            Map<String, byte[]> payload = new LinkedHashMap<>();
            payload.put("game.nup", "NUP1SYNTHETICDATA0123456789".getBytes(StandardCharsets.UTF_8));
            payload.put("pack/pack.tsv", "format\t1\ntarget\tandroid\ntitle_id\t0100F43008C44000\n".getBytes(StandardCharsets.UTF_8));
            payload.put("pack/main.patched.bin", "PATCHED_BINARY".getBytes(StandardCharsets.UTF_8));
            File validObb = makeObb(tmp.resolve("valid.obb").toFile(), ObbFormat.TITLE_ID, payload, false, false);
            File target = tmp.resolve("install").toFile();
            List<String> phases = new ArrayList<>();
            ObbFormat.Manifest m = ObbFormat.installFromZipFile(validObb, target, new AtomicBoolean(false),
                    (phase, path, done, total, fd, ft) -> phases.add(phase));
            check(m.files.size() == 3, "manifest file count");
            check(ObbFormat.isInstalled(target), "isInstalled true");
            check(ObbFormat.matchesObb(target, validObb), "matchesObb true");
            check(phases.contains("done"), "done phase reported");

            // 4. Resume test: pre-stage valid game.nup, ensure re-extraction skips it via verify
            File staging = tmp.resolve("install-resume.staging").toFile();
            check(staging.mkdirs(), "mkdir staging");
            Files.write(staging.toPath().resolve("game.nup"), payload.get("game.nup"));
            List<String> resumePhases = new ArrayList<>();
            ObbFormat.installFromZipFile(validObb, tmp.resolve("install-resume").toFile(), new AtomicBoolean(false),
                    (phase, path, done, total, fd, ft) -> resumePhases.add(phase + ":" + path));
            check(resumePhases.contains("verifying:game.nup"), "resume verified existing file");
            check(ObbFormat.isInstalled(tmp.resolve("install-resume").toFile()), "resume install ok");

            // 5. Corrupt SHA-256 rejected
            File badShaObb = makeObb(tmp.resolve("bad-sha.obb").toFile(), ObbFormat.TITLE_ID, payload, true, false);
            expectThrows("corrupt sha256", () -> ObbFormat.installFromZipFile(badShaObb, tmp.resolve("bad-sha").toFile(),
                    new AtomicBoolean(false), null));

            // 6. Wrong title_id rejected
            File wrongTitleObb = makeObb(tmp.resolve("wrong-tid.obb").toFile(), "0100000000010000", payload, false, false);
            expectThrows("wrong title_id", () -> ObbFormat.readManifest(wrongTitleObb));

            // 7. Unlisted extra file rejected
            File extraObb = makeObb(tmp.resolve("extra.obb").toFile(), ObbFormat.TITLE_ID, payload, false, true);
            expectThrows("extra unlisted file", () -> ObbFormat.installFromZipFile(extraObb, tmp.resolve("extra").toFile(),
                    new AtomicBoolean(false), null));

            // 8. InputStream (SAF picker) extraction
            File streamTarget = tmp.resolve("stream-install").toFile();
            try (FileInputStream fis = new FileInputStream(validObb)) {
                ObbFormat.installFromInputStream(fis, validObb.getName(), validObb.length(), streamTarget,
                        new AtomicBoolean(false), null);
            }
            check(ObbFormat.isInstalled(streamTarget), "stream install ok");
            check(ObbFormat.matchesObb(streamTarget, validObb), "stream matchesObb");

            // 9. Optional external Python-built OBB interop verification
            if (args.length > 0) {
                File ext = new File(args[0]);
                File extTarget = tmp.resolve("ext-install").toFile();
                ObbFormat.Manifest em = ObbFormat.installFromZipFile(ext, extTarget, new AtomicBoolean(false), null);
                check(ObbFormat.isInstalled(extTarget), "external python OBB installed");
                check(ObbFormat.matchesObb(extTarget, ext), "external python OBB receipt matched");
                check(em.titleId.equals(ObbFormat.TITLE_ID), "external python OBB titleId");
                File extStreamTarget = tmp.resolve("ext-stream").toFile();
                try (FileInputStream fis = new FileInputStream(ext)) {
                    ObbFormat.installFromInputStream(fis, ext.getName(), ext.length(), extStreamTarget,
                            new AtomicBoolean(false), null);
                }
                check(ObbFormat.isInstalled(extStreamTarget), "external python OBB stream installed");
            }

            // 10. Clean check for cancel flag
            AtomicBoolean cancel = new AtomicBoolean(true);
            expectThrows("cancelled", () -> ObbFormat.installFromZipFile(validObb, tmp.resolve("cancelled").toFile(), cancel, null));

            // 11. Empty byte stream fails cleanly
            expectThrows("empty stream", () -> ObbFormat.installFromInputStream(new ByteArrayInputStream(new byte[0]),
                    "empty.obb", 0, tmp.resolve("empty").toFile(), new AtomicBoolean(false), null));

            System.out.println("ok " + passed);
        } finally {
            ObbFormat.deleteTree(tmp.toFile());
        }
    }
}
