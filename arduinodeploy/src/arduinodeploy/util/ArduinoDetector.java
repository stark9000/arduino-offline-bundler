package arduinodeploy.util;

import arduinodeploy.model.DetectedItem;
import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scans the current Windows PC for all Arduino-related files and folders.
 *
 * Responsiveness rules:
 *  - File.list() (names only, no per-entry stat) instead of listFiles(FileFilter)
 *    on large directories — DriverStore can have 2000+ entries.
 *  - CancelFlag checked between every entry so scan stops instantly.
 *  - cb.onProgress() is throttled for per-item discoveries (every Nth item,
 *    not every single one) so the UI isn't flooded with hundreds of
 *    individual invokeLater() calls when a PC has many libraries/cores.
 *    Stage-level messages ("Scanning libraries...") are always sent though,
 *    since there are only ~8 of those total.
 */
public class ArduinoDetector {

    // How many discoveries between progress pings, for stages that can have
    // many results (libraries, board cores, driver store entries).
    private static final int ITEM_LOG_THROTTLE = 10;

    // ── Public interfaces ─────────────────────────────────────────────────

    public interface ProgressCallback {
        void onProgress(String message);
    }

    public static class CancelFlag {
        private final AtomicBoolean flag = new AtomicBoolean(false);
        public void cancel()         { flag.set(true); }
        public boolean isCancelled() { return flag.get(); }
    }

    // ── Entry points ──────────────────────────────────────────────────────

    public static List<DetectedItem> detect() {
        return detect(new ProgressCallback() {
            public void onProgress(String m) {}
        }, new CancelFlag());
    }

    public static List<DetectedItem> detect(ProgressCallback cb) {
        return detect(cb, new CancelFlag());
    }

    public static List<DetectedItem> detect(ProgressCallback cb, CancelFlag cancel) {
        List<DetectedItem> items = new ArrayList<DetectedItem>();

        String userHome        = System.getProperty("user.home");
        String programFiles    = nvl(System.getenv("ProgramFiles"),      "C:\\Program Files");
        String programFilesX86 = nvl(System.getenv("ProgramFiles(x86)"), "C:\\Program Files (x86)");
        String localAppData    = nvl(System.getenv("LOCALAPPDATA"),      userHome + "\\AppData\\Local");
        String appData         = nvl(System.getenv("APPDATA"),           userHome + "\\AppData\\Roaming");

        // ── Arduino IDE ───────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Scanning for Arduino IDE installations...");
        String[] idePaths = {
            programFiles    + "\\Arduino IDE",
            programFilesX86 + "\\Arduino IDE",
            programFiles    + "\\Arduino",
            programFilesX86 + "\\Arduino",
            userHome + "\\AppData\\Local\\Arduino IDE",
            userHome + "\\AppData\\Local\\Programs\\Arduino IDE",
            "C:\\Arduino",
            "C:\\Arduino IDE"
        };
        for (String p : idePaths) {
            addIfExists(items, p, DetectedItem.Category.IDE, "Arduino IDE Installation");
        }

        // ── Arduino CLI ───────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Looking for Arduino CLI...");
        String[] cliPaths = {
            localAppData + "\\Arduino15\\arduino-cli.exe",
            "C:\\arduino-cli.exe",
            "C:\\tools\\arduino-cli.exe"
        };
        for (String p : cliPaths) {
            addIfExists(items, p, DetectedItem.Category.CLI, "Arduino CLI");
        }

        // ── Board cores ───────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Scanning board cores and packages...");
        String[] packageRoots = {
            localAppData + "\\Arduino15\\packages",
            appData      + "\\Arduino15\\packages"
        };
        int coreCount = 0;
        for (String p : packageRoots) {
            File dir = new File(p);
            if (dir.exists() && dir.isDirectory()) {
                String[] names = dir.list();
                if (names != null) {
                    for (String name : names) {
                        if (cancel.isCancelled()) return items;
                        File board = new File(dir, name);
                        if (board.isDirectory()) {
                            coreCount++;
                            if (coreCount % ITEM_LOG_THROTTLE == 0) {
                                cb.onProgress("  Found " + coreCount + " board core(s) so far...");
                            }
                            addIfExists(items, board.getAbsolutePath(),
                                DetectedItem.Category.CORE, "Board Core: " + name);
                        }
                    }
                }
            }
        }
        if (coreCount > 0) cb.onProgress("  Found " + coreCount + " board core(s) total.");

        // ── Arduino15 config (excluding packages subfolder) ───────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Scanning Arduino15 config files...");
        String[] stagingPaths = {
            localAppData + "\\Arduino15",
            appData      + "\\Arduino15"
        };
        for (String p : stagingPaths) {
            File dir = new File(p);
            if (dir.exists()) {
                String[] names = dir.list();
                if (names != null) {
                    for (String name : names) {
                        if (cancel.isCancelled()) return items;
                        if (name.equals("packages")) continue;
                        if (name.endsWith(".txt") || name.endsWith(".json")
                                || new File(dir, name).isDirectory()) {
                            addIfExists(items, new File(dir, name).getAbsolutePath(),
                                DetectedItem.Category.CONFIG, "Arduino15 Config: " + name);
                        }
                    }
                }
            }
        }

        // ── User libraries ────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Scanning user libraries...");
        String[] libPaths = {
            userHome + "\\Documents\\Arduino\\libraries",
            userHome + "\\Arduino\\libraries"
        };
        int libCount = 0;
        for (String p : libPaths) {
            File dir = new File(p);
            if (dir.exists() && dir.isDirectory()) {
                String[] names = dir.list();
                if (names != null) {
                    for (String name : names) {
                        if (cancel.isCancelled()) return items;
                        File lib = new File(dir, name);
                        if (lib.isDirectory()) {
                            libCount++;
                            if (libCount % ITEM_LOG_THROTTLE == 0) {
                                cb.onProgress("  Found " + libCount + " library/ies so far...");
                            }
                            addIfExists(items, lib.getAbsolutePath(),
                                DetectedItem.Category.LIBRARY, "Library: " + name);
                        }
                    }
                }
            }
        }
        if (libCount > 0) cb.onProgress("  Found " + libCount + " library/ies total.");

        // ── DriverStore ───────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Scanning Windows DriverStore for serial drivers...");
        scanDriverStore(items, cb, cancel);

        // ── Driver EXEs ───────────────────────────────────────────────────
        if (cancel.isCancelled()) return items;
        cb.onProgress("Looking for driver installer executables...");
        String[] driverExeDirs = {
            programFiles    + "\\Arduino IDE\\drivers",
            programFilesX86 + "\\Arduino IDE\\drivers",
            programFiles    + "\\Arduino\\drivers",
            programFilesX86 + "\\Arduino\\drivers",
            userHome + "\\Downloads"
        };
        for (String dirPath : driverExeDirs) {
            if (cancel.isCancelled()) return items;
            File dir = new File(dirPath);
            if (!dir.exists()) continue;
            String[] names = dir.list();
            if (names == null) continue;
            for (String name : names) {
                String lo = name.toLowerCase();
                if (lo.endsWith(".exe") && (lo.contains("ch340") || lo.contains("ftdi")
                        || lo.contains("cp210") || lo.contains("usbasp") || lo.contains("driver"))) {
                    File exe = new File(dir, name);
                    if (exe.isFile()) {
                        cb.onProgress("  Found driver EXE: " + name);
                        addIfExists(items, exe.getAbsolutePath(),
                            DetectedItem.Category.DRIVER, "Driver Installer: " + name);
                    }
                }
            }
        }

        cb.onProgress("Scan complete - found " + items.size() + " component(s).");
        return items;
    }

    // ── DriverStore scan ──────────────────────────────────────────────────
    // File.list() = names only, no per-entry stat(). Only the handful of
    // matched names get isDirectory() called on them.

    private static void scanDriverStore(List<DetectedItem> items,
                                        ProgressCallback cb,
                                        CancelFlag cancel) {
        File driverStore = new File("C:\\Windows\\System32\\DriverStore\\FileRepository");
        if (!driverStore.exists()) {
            cb.onProgress("  DriverStore not found (skipping).");
            return;
        }

        String[] names = driverStore.list();
        if (names == null) {
            cb.onProgress("  Could not read DriverStore (access denied?).");
            return;
        }

        cb.onProgress("  DriverStore: " + names.length + " entries to check...");
        int checked = 0;
        int found   = 0;
        for (String name : names) {
            if (cancel.isCancelled()) {
                cb.onProgress("  DriverStore scan cancelled.");
                return;
            }

            String lo = name.toLowerCase();
            if (lo.contains("ch341") || lo.contains("ch340") ||
                lo.contains("ftdibus") || lo.contains("silabser") ||
                lo.contains("usbser") ||
                lo.contains("usbasp") || lo.contains("libusbk") || lo.contains("libusb0")) {
                File f = new File(driverStore, name);
                if (f.isDirectory()) {
                    found++;
                    cb.onProgress("  Found driver: " + name);
                    addIfExists(items, f.getAbsolutePath(),
                        DetectedItem.Category.DRIVER, "Driver Package: " + name);
                }
            }

            // Heartbeat every 200 names — only ~10-15 of these for a typical
            // 2000-3000 entry DriverStore, keeps publish() flowing without
            // flooding the EDT.
            checked++;
            if (checked % 200 == 0) {
                cb.onProgress("  Checked " + checked + " / " + names.length + " entries...");
            }
        }
        if (found == 0) {
            cb.onProgress("  No matching serial drivers found in DriverStore.");
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private static void addIfExists(List<DetectedItem> items, String path,
                                    DetectedItem.Category cat, String label) {
        if (path == null) return;
        File f = new File(path);
        if (!f.exists()) return;
        String absPath = f.getAbsolutePath();
        for (DetectedItem existing : items) {
            if (existing.getPath().equalsIgnoreCase(absPath)) return;
        }
        items.add(new DetectedItem(absPath, cat, label));
    }

    private static String nvl(String s, String fallback) {
        return (s != null) ? s : fallback;
    }
}
