package arduinodeploy.util;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

public class FileUtils {

    /** Callback for copy progress. Called on whatever thread copyRecursive runs on — never the EDT directly. */
    public interface ProgressListener {
        void onProgress(long copied, long totalBytes);
    }

    /**
     * Recursively copy src -> dst, reporting (bytesCopied, totalBytes) via the listener.
     * Checks Thread.interrupted() between files and inside the byte-copy loop,
     * so cancelling the calling thread stops the copy promptly instead of finishing
     * the current file's tree first.
     */
    public static void copyRecursive(File src, File dst,
                                     ProgressListener progress) throws IOException, InterruptedException {
        long total = sizeOf(src);
        long[] copied = {0};

        if (src.isFile()) {
            File parent = dst.getParentFile();
            if (parent != null) parent.mkdirs();
            copyFile(src, dst, progress, copied, total);
        } else {
            copyDir(src, dst, progress, copied, total);
        }
    }

    private static void copyDir(File src, File dst,
                                 ProgressListener progress,
                                 long[] copied, long total) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException("Copy cancelled");
        dst.mkdirs();
        File[] children = src.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (Thread.interrupted()) throw new InterruptedException("Copy cancelled");
            File dstChild = new File(dst, child.getName());
            if (child.isDirectory()) {
                copyDir(child, dstChild, progress, copied, total);
            } else {
                copyFile(child, dstChild, progress, copied, total);
            }
        }
    }

    private static void copyFile(File src, File dst,
                                  ProgressListener progress,
                                  long[] copied, long total) throws IOException, InterruptedException {
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();

        byte[] buf = new byte[64 * 1024];
        InputStream in = null;
        OutputStream out = null;
        try {
            in  = new FileInputStream(src);
            out = new FileOutputStream(dst);
            int n;
            int chunkCounter = 0;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                copied[0] += n;
                if (progress != null) progress.onProgress(copied[0], total);

                // Check interruption every 32 chunks (~2MB) — frequent enough to
                // cancel quickly on large files, rare enough not to add overhead.
                chunkCounter++;
                if (chunkCounter % 32 == 0 && Thread.interrupted()) {
                    throw new InterruptedException("Copy cancelled mid-file");
                }
            }
        } finally {
            if (in  != null) try { in.close();  } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
        dst.setLastModified(src.lastModified());
    }

    /** Recursively delete a directory. */
    public static void deleteRecursive(File f) throws IOException {
        if (!f.exists()) return;
        Files.walkFileTree(f.toPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Total size of file or directory tree in bytes. */
    public static long sizeOf(File f) {
        if (!f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) total += sizeOf(c);
        }
        return total;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / (1024.0 * 1024));
        return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    /**
     * Run a Windows .inf driver install using pnputil (built into Windows 7+).
     * Returns exit code (0 = success).
     */
    public static int installInfDriver(File infFile, StringBuilder log) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(
            "pnputil", "/add-driver", infFile.getAbsolutePath(), "/install"
        );
        pb.redirectErrorStream(true);
        Process p = pb.start();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) {
                if (log != null) log.append(line).append("\n");
            }
        } finally {
            if (r != null) try { r.close(); } catch (IOException ignored) {}
        }
        return p.waitFor();
    }

    /**
     * Run a .exe installer silently (tries /S and /silent flags).
     */
    public static int runSilentInstaller(File exe, StringBuilder log)
            throws IOException, InterruptedException {
        String[] flags = {"/S", "/silent", "/q", "/quiet"};
        for (String flag : flags) {
            try {
                ProcessBuilder pb = new ProcessBuilder(exe.getAbsolutePath(), flag);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                BufferedReader r = null;
                try {
                    r = new BufferedReader(new InputStreamReader(p.getInputStream()));
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (log != null) log.append(line).append("\n");
                    }
                } finally {
                    if (r != null) try { r.close(); } catch (IOException ignored) {}
                }
                int code = p.waitFor();
                if (code == 0) return 0;
            } catch (Exception ignored) {}
        }
        return -1;
    }

    /** Safe folder name from an arbitrary string (strip unsafe chars). */
    public static String safeFolderName(String s) {
        return s.replaceAll("[^a-zA-Z0-9._\\-]", "_");
    }

    // ════════════════════════════════════════════════════════════════════
    //  7-Zip (.7z) via Apache Commons Compress — pure Java, no external exe
    // ════════════════════════════════════════════════════════════════════

    /** Callback for bulk file-by-file progress (compress/extract). */
    public interface BulkProgressListener {
        /** index is 1-based; total is the total file count. */
        void onFile(int index, int total, String relativePath);
    }

    /**
     * Compresses every file under sourceDir into a single .7z archive at outFile,
     * preserving the relative folder structure. Checks Thread.interrupted()
     * between files so cancellation stops promptly.
     */
    public static void compressFolderTo7z(File sourceDir, File outFile,
                                          BulkProgressListener progress)
            throws IOException, InterruptedException {
        List<File> files = new ArrayList<File>();
        collectFiles(sourceDir, files);

        // Put manifest.properties first in the solid-compression stream so it
        // can be read back quickly without decoding the rest of the archive.
        File manifestFile = new File(sourceDir, "manifest.properties");
        if (files.remove(manifestFile)) {
            files.add(0, manifestFile);
        }

        File parent = outFile.getParentFile();
        if (parent != null) parent.mkdirs();

        SevenZOutputFile sevenZ = new SevenZOutputFile(outFile);
        try {
            sevenZ.setContentMethods(java.util.Collections.singletonList(
                    new org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration(
                            SevenZMethod.LZMA2)));

            int total = files.size();
            int index = 0;
            byte[] buf = new byte[64 * 1024];

            for (File f : files) {
                if (Thread.interrupted()) throw new InterruptedException("Compress cancelled");
                index++;

                String rel = sourceDir.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                SevenZArchiveEntry entry = sevenZ.createArchiveEntry(f, rel);
                sevenZ.putArchiveEntry(entry);

                InputStream in = new FileInputStream(f);
                try {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        sevenZ.write(buf, 0, n);
                    }
                } finally {
                    in.close();
                }
                sevenZ.closeArchiveEntry();

                if (progress != null) progress.onFile(index, total, rel);
            }
        } finally {
            sevenZ.close();
        }
    }

    /**
     * Extracts a .7z archive into destDir, recreating the folder structure.
     * Checks Thread.interrupted() between entries so cancellation stops promptly.
     */
    public static void extract7z(File archiveFile, File destDir,
                                 BulkProgressListener progress)
            throws IOException, InterruptedException {
        destDir.mkdirs();

        SevenZFile sevenZ = new SevenZFile(archiveFile);
        try {
            int total = 0;
            for (SevenZArchiveEntry e : sevenZ.getEntries()) {
                if (!e.isDirectory()) total++;
            }

            int index = 0;
            byte[] buf = new byte[64 * 1024];
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                if (Thread.interrupted()) throw new InterruptedException("Extract cancelled");

                File outFile = new File(destDir, entry.getName());
                if (entry.isDirectory()) {
                    outFile.mkdirs();
                    continue;
                }
                File parent = outFile.getParentFile();
                if (parent != null) parent.mkdirs();

                OutputStream out = new FileOutputStream(outFile);
                try {
                    int n;
                    while ((n = sevenZ.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                } finally {
                    out.close();
                }
                index++;
                if (progress != null) progress.onFile(index, total, entry.getName());
            }
        } finally {
            sevenZ.close();
        }
    }

    /**
     * Reads ONLY the manifest.properties entry from a .7z archive without
     * extracting anything else — fast because manifest.properties is written
     * as the first entry (see compressFolderTo7z), so no other entries need
     * to be decoded from the solid-compression stream first.
     */
    public static java.util.Properties readManifestFromArchive(File archiveFile) throws IOException {
        SevenZFile sevenZ = new SevenZFile(archiveFile);
        try {
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if (!"manifest.properties".equals(entry.getName())) {
                    // Manifest should be first; if it's not found immediately
                    // something's off, but keep scanning just in case.
                    continue;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = sevenZ.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                java.util.Properties props = new java.util.Properties();
                props.load(new ByteArrayInputStream(baos.toByteArray()));
                return props;
            }
            throw new IOException("manifest.properties not found in archive");
        } finally {
            sevenZ.close();
        }
    }

    private static void collectFiles(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c.isDirectory()) collectFiles(c, out);
            else out.add(c);
        }
    }
}
