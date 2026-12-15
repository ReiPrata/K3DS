package org.citra.citra_emu.utils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.*;
import java.util.zip.*;

/** Versioned K3DS backup archive. Local directories only; document providers are streamed by UI. */
public final class K3dsBackup {
    private static final Set<String> ROOTS = new LinkedHashSet<>(Arrays.asList(
            "config", "nand", "sdmc", "states", "cheats", "load"));
    private static final String MARKER = "k3ds-backup-v1";
    private static final String PREFS = "android-settings.json";
    private static final long MAX_BYTES = 128L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 200000;
    private static final int MAX_PREFS = 64 * 1024;

    private K3dsBackup() {}

    public interface Preferences {
        byte[] snapshot() throws Exception;
        void validate(byte[] data) throws Exception;
        void restore(byte[] data) throws Exception;
    }

    private static void check(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }

    private static void safeName(String name) throws IOException {
        check(!name.isEmpty() && !name.equals(".") && !name.equals("..") &&
                !name.contains("/") && !name.contains("\\") && !name.contains(":") &&
                name.indexOf(0) < 0, "Invalid backup path");
    }

    private static void checkRoot(File root) throws IOException {
        check(root.isAbsolute() && root.isDirectory() && root.canRead() && root.canWrite(),
                "K3DS user directory is unavailable");
    }

    public static void exportBackup(File root, OutputStream output, byte[] preferences) throws IOException {
        checkRoot(root);
        check(preferences.length <= MAX_PREFS, "Settings are too large");
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output))) {
            addBytes(zip, MARKER, "K3DS 1\n".getBytes(StandardCharsets.UTF_8));
            addBytes(zip, PREFS, preferences);
            long[] bytes = {0};
            int[] entries = {2};
            int count = 0;
            for (String name : ROOTS) {
                File file = new File(root, name);
                if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    check(file.isDirectory(), "Invalid data directory: " + name);
                    addTree(zip, file, name, bytes, entries, 0);
                    count++;
                }
            }
            check(count > 0, "No K3DS data directories found");
        }
    }

    private static void addBytes(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    private static void addTree(ZipOutputStream zip, File file, String name, long[] bytes,
                                int[] entries, int depth) throws IOException {
        check(depth <= 64 && ++entries[0] <= MAX_ENTRIES, "Backup has too many files");
        check(!Files.isSymbolicLink(file.toPath()), "Symbolic links are not supported");
        safeName(file.getName());
        if (file.isDirectory()) {
            zip.putNextEntry(new ZipEntry(name + "/"));
            zip.closeEntry();
            File[] children = file.listFiles();
            check(children != null, "Cannot read data folder: " + file.getName());
            for (File child : children) addTree(zip, child, name + "/" + child.getName(), bytes, entries, depth + 1);
        } else {
            check(file.isFile(), "Unsupported data file");
            zip.putNextEntry(new ZipEntry(name));
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                bytes[0] += copy(in, zip, MAX_BYTES - bytes[0], null);
            }
            zip.closeEntry();
        }
    }

    private static long copy(InputStream in, OutputStream out, long limit, CRC32 crc) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long count = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            count += read;
            check(count <= limit, "Backup size limit exceeded");
            out.write(buffer, 0, read);
            if (crc != null) crc.update(buffer, 0, read);
        }
        return count;
    }

    private static long extract(ZipFile zip, ZipEntry entry, OutputStream out, long limit) throws IOException {
        CRC32 crc = new CRC32();
        try (InputStream in = zip.getInputStream(entry)) {
            long count = copy(in, out, limit, crc);
            check(count == entry.getSize() && crc.getValue() == entry.getCrc(), "Backup checksum mismatch");
            return count;
        }
    }

    private static byte[] readSmall(ZipFile zip, ZipEntry entry, int limit) throws IOException {
        check(entry != null && !entry.isDirectory(), "Missing backup metadata");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        extract(zip, entry, out, limit);
        return out.toByteArray();
    }

    /** Spool the archive first, then validate and extract all entries before changing live data. */
    public static File restoreBackup(File root, InputStream input, Preferences preferences) throws Exception {
        checkRoot(root);
        File operation = Files.createTempDirectory(root.toPath(), "K3DS-recovery-").toFile();
        File staged = new File(operation, "staged");
        File previous = new File(operation, "previous");
        File archive = new File(operation, "incoming.zip");
        boolean retain = false;
        try {
            check(staged.mkdir() && previous.mkdir(), "Cannot prepare restore directories");
            try (InputStream in = input; OutputStream out = new BufferedOutputStream(new FileOutputStream(archive))) {
                copy(in, out, MAX_BYTES, null);
            }
            byte[] settings;
            Set<String> selected = new LinkedHashSet<>();
            Set<String> seen = new HashSet<>();
            try (ZipFile zip = new ZipFile(archive)) {
                check(zip.size() <= MAX_ENTRIES, "Backup has too many files");
                check(Arrays.equals(readSmall(zip, zip.getEntry(MARKER), 32),
                        "K3DS 1\n".getBytes(StandardCharsets.UTF_8)), "Unsupported K3DS backup version");
                settings = readSmall(zip, zip.getEntry(PREFS), MAX_PREFS);
                preferences.validate(settings);
                long total = 0;
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    check(seen.add(name), "Duplicate backup entry");
                    if (name.equals(MARKER) || name.equals(PREFS)) continue;
                    String path = entry.isDirectory() ? name.substring(0, name.length() - 1) : name;
                    String[] parts = path.split("/", -1);
                    check(parts.length <= 65 && ROOTS.contains(parts[0]), "Unexpected backup directory");
                    for (String part : parts) safeName(part);
                    check(parts.length > 1 || entry.isDirectory(), "Invalid backup root");
                    selected.add(parts[0]);
                    File target = new File(staged, path);
                    check(target.getCanonicalPath().startsWith(staged.getCanonicalPath() + File.separator), "Unsafe backup path");
                    if (entry.isDirectory()) {
                        check(target.isDirectory() || target.mkdirs(), "Cannot extract folder");
                        extract(zip, entry, new ByteArrayOutputStream(), 0);
                    } else {
                        File parent = target.getParentFile();
                        check(parent.isDirectory() || parent.mkdirs(), "Cannot extract folder");
                        check(target.createNewFile(), "Conflicting backup entry");
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                            total += extract(zip, entry, out, MAX_BYTES - total);
                        }
                    }
                }
            }
            check(!selected.isEmpty(), "Backup contains no emulator data");
            for (String name : selected) check(seen.contains(name + "/"), "Missing root directory entry");
            check(archive.delete(), "Cannot remove temporary archive");
            byte[] oldSettings = preferences.snapshot();
            Files.write(new File(previous, PREFS).toPath(), oldSettings);
            List<String> moved = new ArrayList<>();
            List<String> installed = new ArrayList<>();
            retain = true;
            try {
                for (String name : selected) {
                    File live = new File(root, name);
                    if (Files.exists(live.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        check(live.isDirectory() && !Files.isSymbolicLink(live.toPath()), "Invalid live directory");
                        Files.move(live.toPath(), new File(previous, name).toPath());
                        moved.add(name);
                    }
                    Files.move(new File(staged, name).toPath(), live.toPath());
                    installed.add(name);
                }
                preferences.restore(settings);
            } catch (Exception failure) {
                try {
                    for (String name : installed) Files.move(new File(root, name).toPath(), new File(staged, name).toPath());
                    for (String name : moved) Files.move(new File(previous, name).toPath(), new File(root, name).toPath());
                    preferences.restore(oldSettings);
                } catch (Exception rollback) {
                    failure.addSuppressed(rollback);
                }
                throw new IOException("Restore failed. Recovery: " + operation.getAbsolutePath(), failure);
            }
            deleteTree(staged);
            return previous;
        } finally {
            if (!retain) deleteTree(operation);
        }
    }

    private static void deleteTree(File file) {
        if (file.isDirectory() && !Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }
}
