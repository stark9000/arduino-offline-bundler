package arduinodeploy.util;

import arduinodeploy.model.BundleManifest;
import arduinodeploy.model.DetectedItem;

import javax.swing.SwingUtilities;
import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads a bundle folder and deploys files to their original locations on a target PC.
 * Drivers are installed via pnputil or silent .exe installers.
 *
 * Plain daemon Thread, same pattern as BundleWorker — no SwingWorker.
 * All Listener callbacks are posted to the EDT via SwingUtilities.invokeLater.
 */
public class DeployWorker {

    public interface Listener {
        /** Called on EDT. */
        void onLog(String message);
        /** Called on EDT. */
        void onProgress(int percent, String currentItem);
        /** Called on EDT. */
        void onDone(boolean success, String message);
    }

    private final File bundleDir;
    private final BundleManifest manifest;
    private final Set<String> selectedRels;
    private final File destOverrideRoot; // null = deploy to original recorded locations
    private final boolean skipExisting;
    private final Listener listener;

    private volatile boolean cancelled    = false;
    private volatile Thread  workerThread = null;

    public DeployWorker(File bundleDir, BundleManifest manifest,
                        Set<String> selectedRels, File destOverrideRoot,
                        boolean skipExisting, Listener listener) {
        this.bundleDir        = bundleDir;
        this.manifest         = manifest;
        this.selectedRels     = selectedRels;
        this.destOverrideRoot = destOverrideRoot;
        this.skipExisting     = skipExisting;
        this.listener         = listener;
    }

    /** Start the deploy thread. Safe to call from EDT. */
    public void execute() {
        workerThread = new Thread(new Runnable() {
            public void run() { runDeploy(); }
        });
        workerThread.setDaemon(true);
        workerThread.setName("DeployWorker");
        workerThread.start();
    }

    /** Request cancellation. Safe to call from EDT at any time. */
    public void cancel() {
        cancelled = true;
        if (workerThread != null) workerThread.interrupt();
    }

    private boolean cancelledOrInterrupted() {
        return cancelled || Thread.currentThread().isInterrupted();
    }

    // ── Worker logic (runs on workerThread — never on EDT) ───────────────

    private void runDeploy() {
        List<Map.Entry<String, String>> entries =
                new ArrayList<Map.Entry<String, String>>(manifest.getEntries().entrySet());

        int total = 0;
        for (Map.Entry<String, String> e : entries) {
            if (selectedRels.contains(e.getKey())) total++;
        }
        if (total == 0) {
            postLog("Nothing selected to deploy.");
            postDone(false, "Nothing selected to deploy.");
            return;
        }

        int done = 0;
        for (Map.Entry<String, String> e : entries) {
            if (cancelledOrInterrupted()) {
                postLog("Deploy cancelled.");
                postDone(false, "Deploy cancelled.");
                return;
            }

            String rel  = e.getKey();
            String orig = e.getValue();
            if (!selectedRels.contains(rel)) continue;

            String cat  = manifest.getCategory(rel);
            final String desc = manifest.getDescription(rel);

            File src = new File(bundleDir, rel);
            File dst = (destOverrideRoot != null)
                    ? new File(destOverrideRoot, rel)   // preserve bundle's relative structure under chosen folder
                    : new File(orig);                    // original recorded absolute path

            if (skipExisting && dst.exists()) {
                postLog("Skipping (already exists): " + desc);
                postLog("  -> " + dst.getAbsolutePath());
                done++;
                postProgress((int)(done * 100.0 / total), desc);
                continue;
            }

            postLog("Deploying: " + desc);
            postLog("  -> " + dst.getAbsolutePath());

            final int doneBefore = done;
            final int totalFinal = total;

            try {
                boolean isDriver = cat.equals(DetectedItem.Category.DRIVER.name());
                if (isDriver && destOverrideRoot == null) {
                    deployDriver(src, dst, desc);
                } else {
                    // Plain copy — either a non-driver item, or a driver being
                    // copied into a chosen folder (no install step runs there).
                    File parent = dst.getParentFile();
                    if (parent != null) parent.mkdirs();

                    FileUtils.copyRecursive(src, dst, new FileUtils.ProgressListener() {
                        public void onProgress(long copied, long totalBytes) {
                            if (totalBytes <= 0) return;
                            int pct = (int)((doneBefore + copied * 1.0 / totalBytes) * 100.0 / totalFinal);
                            postProgress(pct, desc);
                        }
                    });
                    postLog("  Copied");
                }
            } catch (InterruptedException ie) {
                postLog("  Cancelled mid-copy.");
                postDone(false, "Deploy cancelled.");
                return;
            } catch (Exception ex) {
                postLog("  ERROR: " + ex.getMessage());
            }

            done++;
            postProgress((int)(done * 100.0 / total), desc);
        }

        postDone(true, "Deploy complete.");
    }

    private void deployDriver(File src, File dst, String desc) throws Exception {
        postLog("  Driver mode detected for: " + desc);

        // Case 1: .exe installer
        if (src.isFile() && src.getName().toLowerCase().endsWith(".exe")) {
            postLog("  Running silent installer: " + src.getName());
            StringBuilder log = new StringBuilder();
            int code = FileUtils.runSilentInstaller(src, log);
            postLog(log.toString().trim());
            postLog(code == 0 ? "  Driver installed" : "  Installer returned code " + code);
            return;
        }

        // Case 2: folder with .inf files
        if (src.isDirectory()) {
            File temp = new File(System.getenv("TEMP"), "arduino_deploy_drv_" + src.getName());
            FileUtils.copyRecursive(src, temp, null);
            postLog("  Copied driver package to temp: " + temp.getAbsolutePath());

            File[] infs = temp.listFiles(new FileFilter() {
                public boolean accept(File f) {
                    return f.getName().toLowerCase().endsWith(".inf");
                }
            });

            if (infs != null && infs.length > 0) {
                for (File inf : infs) {
                    if (cancelledOrInterrupted()) return;
                    postLog("  Installing via pnputil: " + inf.getName());
                    StringBuilder log = new StringBuilder();
                    int code = FileUtils.installInfDriver(inf, log);
                    postLog(log.toString().trim());
                    postLog(code == 0
                        ? "  Driver installed: " + inf.getName()
                        : "  pnputil returned " + code + " for " + inf.getName());
                }
            } else {
                postLog("  No .inf found, copying as-is to: " + dst.getAbsolutePath());
                FileUtils.copyRecursive(temp, dst, null);
                postLog("  Copied");
            }

            try { FileUtils.deleteRecursive(temp); } catch (Exception ignored) {}
            return;
        }

        // Case 3: single .inf file
        if (src.isFile() && src.getName().toLowerCase().endsWith(".inf")) {
            StringBuilder log = new StringBuilder();
            int code = FileUtils.installInfDriver(src, log);
            postLog(log.toString().trim());
            postLog(code == 0 ? "  Driver installed" : "  pnputil returned " + code);
            return;
        }

        // Fallback: plain copy
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        FileUtils.copyRecursive(src, dst, null);
        postLog("  Copied (no install step performed)");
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
