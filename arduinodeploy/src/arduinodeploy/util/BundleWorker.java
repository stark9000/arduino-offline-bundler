package arduinodeploy.util;

import arduinodeploy.model.BundleManifest;
import arduinodeploy.model.DetectedItem;

import javax.swing.SwingUtilities;
import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies selected DetectedItems into a bundle folder on a plain daemon Thread.
 * All Listener callbacks are posted to the EDT via SwingUtilities.invokeLater.
 * No SwingWorker involved — the caller thread pool cannot block us.
 */
public class BundleWorker {

    public interface Listener {
        /** Called on EDT. */
        void onLog(String message);
        /** Called on EDT. */
        void onProgress(int percent, String currentItem);
        /** Called on EDT. */
        void onDone(boolean success, String message);
    }

    private final List<DetectedItem> items;
    private final File               bundleDir;
    private final Listener           listener;

    // volatile so EDT cancel check and worker thread write are coherent
    private volatile boolean cancelled = false;
    private volatile Thread  workerThread = null;

    public BundleWorker(List<DetectedItem> items, File bundleDir, Listener listener) {
        this.items     = items;
        this.bundleDir = bundleDir;
        this.listener  = listener;
    }

    /** Start the bundle thread. Safe to call from EDT. */
    public void execute() {
        workerThread = new Thread(new Runnable() {
            public void run() {
                runBundle();
            }
        });
        workerThread.setDaemon(true);
        workerThread.setName("BundleWorker");
        workerThread.start();
    }

    /** Request cancellation. Safe to call from EDT at any time. */
    public void cancel() {
        cancelled = true;
        if (workerThread != null) workerThread.interrupt();
    }

    // ── Worker logic (runs on workerThread — never on EDT) ───────────────

    private void runBundle() {
        final BundleManifest manifest = new BundleManifest();
        manifest.setBundledOn(
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        );

        bundleDir.mkdirs();
        postLog("Bundle folder: " + bundleDir.getAbsolutePath());

        // Build selected list
        List<DetectedItem> selected = new ArrayList<DetectedItem>();
        for (DetectedItem it : items) {
            if (it.isSelected()) selected.add(it);
        }

        final int total = selected.size();
        int done = 0;

        for (DetectedItem item : selected) {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                postLog("Bundle cancelled.");
                postDone(false, "Bundle cancelled.");
                return;
            }

            final String relName = FileUtils.safeFolderName(item.getCategory().name())
                    + "__" + FileUtils.safeFolderName(item.getDescription())
                    + "__" + new File(item.getPath()).getName();

            final File dst = new File(bundleDir, relName);

            postLog("Copying: " + item.getDescription());
            postLog("  From: " + item.getPath());

            final int doneBefore = done;   // effectively final snapshot for inner class
            final String label   = item.getDescription();

            try {
                FileUtils.copyRecursive(item.getFile(), dst,
                        new FileUtils.ProgressListener() {
                            public void onProgress(long copied, long totalBytes) {
                                if (totalBytes <= 0) return;
                                int filePct = (int)(copied * 100.0 / totalBytes);
                                int overall = (int)((doneBefore + filePct / 100.0) * 100.0 / total);
                                postProgress(overall,
                                        label + " (" + FileUtils.formatSize(copied)
                                        + " / " + FileUtils.formatSize(totalBytes) + ")");
                            }
                        });

                manifest.addEntry(relName, item.getPath(),
                        item.getCategory().name(), item.getDescription());
                postLog("  Done (" + FileUtils.formatSize(item.computeSizeBlocking()) + ")");

            } catch (Exception e) {
                postLog("  ERROR: " + e.getMessage());
            }

            done++;
            postProgress((int)(done * 100.0 / total), label);
        }

        try {
            manifest.save(bundleDir);
            postLog("Manifest saved.");
        } catch (Exception e) {
            postLog("Failed to save manifest: " + e.getMessage());
            postDone(false, "Bundle failed (manifest error).");
            return;
        }

        // ── Compress the whole bundle folder into a single .7z archive ────
        File archiveFile = new File(bundleDir.getParentFile(), bundleDir.getName() + ".7z");
        postLog("Compressing bundle to: " + archiveFile.getName());
        postProgress(0, "Compressing...");
        try {
            FileUtils.compressFolderTo7z(bundleDir, archiveFile,
                    new FileUtils.BulkProgressListener() {
                        public void onFile(int index, int total, String relativePath) {
                            int pct = total > 0 ? (int) (index * 100.0 / total) : 100;
                            postProgress(pct, "Compressing: " + relativePath);
                        }
                    });
        } catch (InterruptedException ie) {
            postLog("Compression cancelled.");
            postDone(false, "Bundle cancelled.");
            return;
        } catch (Exception e) {
            postLog("Compression failed: " + e.getMessage());
            postDone(false, "Bundle failed (compression error).");
            return;
        }
        postLog("Archive created: " + archiveFile.getAbsolutePath()
                + "  (" + FileUtils.formatSize(archiveFile.length()) + ")");

        // Write a plain (uncompressed) sidecar manifest next to the .7z so
        // Load Bundle can list contents instantly without touching the archive at all.
        File sidecarManifest = new File(archiveFile.getParentFile(), archiveFile.getName() + ".manifest.properties");
        try {
            FileUtils.copyRecursive(new File(bundleDir, "manifest.properties"), sidecarManifest, null);
            postLog("Sidecar manifest written: " + sidecarManifest.getName());
        } catch (Exception e) {
            postLog("Note: could not write sidecar manifest: " + e.getMessage());
        }

        // The .7z now has everything — remove the loose uncompressed copy
        // so the bundle folder isn't left as duplicate, larger, unencrypted data.
        try {
            FileUtils.deleteRecursive(bundleDir);
            postLog("Removed temporary uncompressed folder.");
        } catch (Exception e) {
            postLog("Note: could not remove temp folder: " + e.getMessage());
        }

        postDone(true, "Bundle complete: " + archiveFile.getAbsolutePath());
    }

    // ── EDT post helpers ─────────────────────────────────────────────────

    private void postLog(final String message) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() { listener.onLog(message); }
        });
    }

    private void postProgress(final int percent, final String label) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() { listener.onProgress(percent, label); }
        });
    }

    private void postDone(final boolean success, final String message) {
        SwingUtilities.invokeLater(new Runnable() {
            public void run() { listener.onDone(success, message); }
        });
    }
}
