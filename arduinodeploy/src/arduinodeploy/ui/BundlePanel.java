package arduinodeploy.ui;

import arduinodeploy.model.DetectedItem;
import arduinodeploy.ui.components.CheckBoxTreeCellRenderer;
import arduinodeploy.ui.components.CheckBoxTreeNode;
import arduinodeploy.util.ArduinoDetector;
import arduinodeploy.util.BundleWorker;
import arduinodeploy.util.FileUtils;

import javax.swing.*;
import javax.swing.border.*;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * SOURCE PC panel: Scan -> review (3 main checkboxes: Arduino Setup / Libraries / Drivers)
 * -> bundle.
 *
 * Threading model — plain Thread + SwingUtilities.invokeLater only. No SwingWorker.
 *
 * Log messages from worker threads are NOT posted to the EDT one invokeLater() per line.
 * Instead they're pushed onto a thread-safe queue and a single javax.swing.Timer
 * (running ON the EDT, firing every 150ms) drains the queue and does ONE
 * logArea append per tick. This prevents EDT flooding when a scan finds
 * hundreds of libraries/cores/driver entries in a tight loop.
 */
public class BundlePanel extends JPanel {

    // ── UI components ────────────────────────────────────────────────────
    private JTabbedPane   tabbedPane;
    private JTree         setupTree, libraryTree, driverTree;
    private CheckBoxTreeNode setupRoot, libraryRoot, driverRoot;
    private JCheckBox     setupAllCheck, libraryAllCheck, driverAllCheck;
    private JTextField    bundleDirField;
    private JButton       scanBtn, cancelBtn, bundleBtn, selectAllBtn, selectNoneBtn;
    private JProgressBar  progressBar;
    private JTextArea     logArea;
    private JLabel        statusLabel;

    // ── State ────────────────────────────────────────────────────────────
    private List<DetectedItem> detectedItems = new ArrayList<DetectedItem>();

    // ── Thread handles and cancel flags ──────────────────────────────────
    private volatile Thread        scanThread         = null;
    private volatile Thread        sizeThread         = null;
    private volatile BundleWorker  activeBundleWorker = null;
    private volatile boolean       cancelRequested     = false;

    private ArduinoDetector.CancelFlag detectorCancel = new ArduinoDetector.CancelFlag();

    // ── Progress polling (diagnostic version) ──────────────────────────────
    // Worker thread ONLY ever writes to pendingLog/logVersion — never touches
    // Swing. A javax.swing.Timer on the EDT polls every 150ms and is the
    // ONLY code that reads them and updates logArea. This fully decouples
    // the scan from Swing to rule out the queue/Timer plumbing as a cause.
    private int lastSeenLogVersion = 0;
    private volatile int logVersion = 0;
    private final StringBuilder pendingLog = new StringBuilder(); // append only under synchronized(pendingLog)
    private javax.swing.Timer logFlushTimer;

    /** Thread-safe — callable from ANY thread, including worker threads. Pure field write, no Swing. */
    private void postStatus(String line) {
        synchronized (pendingLog) {
            pendingLog.append(line).append('\n');
            logVersion++;
        }
    }

    /** Wraps a header "Select All" checkbox above a group's tree. */
    private JPanel buildTabPanel(final JCheckBox headerCheck, final JTree t, final CheckBoxTreeNode root) {
        headerCheck.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                root.setChecked(headerCheck.isSelected());
                ((DefaultTreeModel) t.getModel()).reload();
                for (int i = 0; i < t.getRowCount(); i++) t.expandRow(i);
                startSizeThread();
            }
        });

        JPanel headerBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        headerBar.add(headerCheck);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(headerBar, BorderLayout.NORTH);
        panel.add(new JScrollPane(t), BorderLayout.CENTER);
        return panel;
    }

    /** Recomputes whether ALL children of root are checked, and syncs the header checkbox (no event loop). */
    private void syncHeaderCheck(CheckBoxTreeNode root, JCheckBox headerCheck) {
        boolean allChecked = true;
        for (int i = 0; i < root.getChildCount(); i++) {
            Object child = root.getChildAt(i);
            if (child instanceof CheckBoxTreeNode && !((CheckBoxTreeNode) child).isChecked()) {
                allChecked = false;
                break;
            }
        }
        if (root.getChildCount() == 0) allChecked = true; // nothing to be "unchecked"
        headerCheck.setSelected(allChecked);
    }

    /** Builds one checkbox-style JTree for a single group (Setup/Libraries/Drivers). */
    private JTree createGroupTree(final CheckBoxTreeNode root) {
        final JTree t = new JTree(root);
        t.setCellRenderer(new CheckBoxTreeCellRenderer());
        t.setRootVisible(false);
        t.setShowsRootHandles(true);
        t.setRowHeight(36);
        t.setToggleClickCount(0);

        t.addMouseListener(new MouseAdapter() {
            public void mouseClicked(MouseEvent e) {
                int row = t.getRowForLocation(e.getX(), e.getY());
                if (row < 0) return;
                TreePath path = t.getPathForRow(row);
                if (path == null) return;
                Object last = path.getLastPathComponent();
                if (last instanceof CheckBoxTreeNode) {
                    CheckBoxTreeNode node = (CheckBoxTreeNode) last;
                    node.setChecked(!node.isChecked());
                    ((DefaultTreeModel) t.getModel()).nodeChanged(node);

                    // Keep this tab's header "Select All" checkbox in sync.
                    if (root == setupRoot)        syncHeaderCheck(setupRoot,   setupAllCheck);
                    else if (root == libraryRoot)  syncHeaderCheck(libraryRoot, libraryAllCheck);
                    else if (root == driverRoot)   syncHeaderCheck(driverRoot,  driverAllCheck);

                    startSizeThread();
                }
            }
        });
        return t;
    }

    // ── Constructor ──────────────────────────────────────────────────────
    public BundlePanel() {
        setLayout(new BorderLayout(8, 8));
        setBorder(new EmptyBorder(12, 12, 12, 12));
        buildUI();
        startLogFlushTimer();
    }

    // ════════════════════════════════════════════════════════════════════
    //  UI construction  (EDT only)
    // ════════════════════════════════════════════════════════════════════

    private void buildUI() {
        // ── Top bar ──────────────────────────────────────────────────────
        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));

        scanBtn       = new JButton("Scan This PC");
        scanBtn.setFont(scanBtn.getFont().deriveFont(Font.BOLD));

        cancelBtn     = new JButton("Cancel");
        cancelBtn.setEnabled(false);
        cancelBtn.setForeground(new Color(0xB71C1C));

        selectAllBtn  = new JButton("Select All");
        selectNoneBtn = new JButton("Deselect All");
        selectAllBtn.setEnabled(false);
        selectNoneBtn.setEnabled(false);

        topBar.add(scanBtn);
        topBar.add(cancelBtn);
        topBar.add(new JSeparator(SwingConstants.VERTICAL));
        topBar.add(selectAllBtn);
        topBar.add(selectNoneBtn);

        // ── Checkbox trees — one per tab: Arduino Setup / Libraries / Drivers ──
        setupRoot   = new CheckBoxTreeNode("Arduino Setup");
        libraryRoot = new CheckBoxTreeNode("Libraries");
        driverRoot  = new CheckBoxTreeNode("Drivers");

        setupTree   = createGroupTree(setupRoot);
        libraryTree = createGroupTree(libraryRoot);
        driverTree  = createGroupTree(driverRoot);

        setupAllCheck   = new JCheckBox("Select All", true);
        libraryAllCheck = new JCheckBox("Select All", true);
        driverAllCheck  = new JCheckBox("Select All", true);

        tabbedPane = new JTabbedPane();
        tabbedPane.addTab("Arduino Setup", buildTabPanel(setupAllCheck, setupTree, setupRoot));
        tabbedPane.addTab("Libraries",     buildTabPanel(libraryAllCheck, libraryTree, libraryRoot));
        tabbedPane.addTab("Drivers",       buildTabPanel(driverAllCheck, driverTree, driverRoot));
        tabbedPane.setPreferredSize(new Dimension(520, 380));

        // ── Bundle output folder ──────────────────────────────────────────
        JPanel destPanel = new JPanel(new BorderLayout(4, 0));
        destPanel.setBorder(BorderFactory.createTitledBorder("Bundle Output Folder"));
        bundleDirField = new JTextField(
                System.getProperty("user.home") + File.separator + "ArduinoBundle");
        JButton browseBtn = new JButton("Browse...");
        browseBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                JFileChooser fc = new JFileChooser(bundleDirField.getText());
                fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (fc.showSaveDialog(BundlePanel.this) == JFileChooser.APPROVE_OPTION) {
                    bundleDirField.setText(fc.getSelectedFile().getAbsolutePath());
                }
            }
        });
        destPanel.add(bundleDirField, BorderLayout.CENTER);
        destPanel.add(browseBtn,      BorderLayout.EAST);

        // ── Progress bar + log + bottom bar ──────────────────────────────
        progressBar = new JProgressBar(0, 100);
        progressBar.setStringPainted(true);
        progressBar.setString("Ready");

        logArea = new JTextArea(7, 40);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Log"));

        statusLabel = new JLabel("Click 'Scan This PC' to start.");
        statusLabel.setForeground(new Color(0x37474F));

        bundleBtn = new JButton("Create Bundle");
        bundleBtn.setFont(bundleBtn.getFont().deriveFont(Font.BOLD, 13f));
        bundleBtn.setEnabled(false);
        bundleBtn.setBackground(new Color(0x1565C0));
        bundleBtn.setForeground(Color.WHITE);
        bundleBtn.setOpaque(true);

        JPanel bottomBar = new JPanel(new BorderLayout(8, 0));
        bottomBar.add(statusLabel, BorderLayout.CENTER);
        bottomBar.add(bundleBtn,   BorderLayout.EAST);

        // ── Layout ───────────────────────────────────────────────────────
        JPanel centerPanel = new JPanel(new BorderLayout(0, 8));
        centerPanel.add(tabbedPane, BorderLayout.CENTER);
        centerPanel.add(destPanel,  BorderLayout.SOUTH);

        JPanel southPanel = new JPanel(new BorderLayout(0, 4));
        southPanel.add(progressBar, BorderLayout.NORTH);
        southPanel.add(logScroll,   BorderLayout.CENTER);
        southPanel.add(bottomBar,   BorderLayout.SOUTH);

        add(topBar,      BorderLayout.NORTH);
        add(centerPanel, BorderLayout.CENTER);
        add(southPanel,  BorderLayout.SOUTH);

        // ── Button wiring ─────────────────────────────────────────────────
        scanBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { startScanThread(); }
        });
        cancelBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { requestCancel(); }
        });
        selectAllBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { setAllChecked(true); }
        });
        selectNoneBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { setAllChecked(false); }
        });
        bundleBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { startBundleThread(); }
        });
    }

    // ════════════════════════════════════════════════════════════════════
    //  LOG BATCHING — javax.swing.Timer runs ON the EDT, drains the queue
    //  every 150ms in a single append/repaint instead of one per line.
    //  Worker threads only ever call queueLog() (thread-safe, no Swing touch).
    // ════════════════════════════════════════════════════════════════════

    private void startLogFlushTimer() {
        logFlushTimer = new javax.swing.Timer(150, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                flushLogQueue();
            }
        });
        logFlushTimer.setRepeats(true);
        logFlushTimer.start();
    }

    /** Thread-safe — callable from ANY thread, including worker threads. */
    private void queueLog(String line) {
        postStatus(line);
    }

    /** EDT only — called by the Timer. Polls the version counter; only touches Swing if it changed. */
    private void flushLogQueue() {
        if (logVersion == lastSeenLogVersion) return; // nothing new since last poll — zero Swing work
        String chunk;
        synchronized (pendingLog) {
            chunk = pendingLog.toString();
            pendingLog.setLength(0);
            lastSeenLogVersion = logVersion;
        }
        if (chunk.length() > 0) {
            logArea.append(chunk);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  SCAN  — plain daemon Thread
    // ════════════════════════════════════════════════════════════════════

    private void startScanThread() {
        cancelRequested  = false;
        detectorCancel   = new ArduinoDetector.CancelFlag();

        setBusy(true, "Scanning...");
        logArea.setText("");
        synchronized (pendingLog) { pendingLog.setLength(0); lastSeenLogVersion = logVersion; }
        progressBar.setIndeterminate(true);
        progressBar.setString("Scanning...");

        scanThread = new Thread(new Runnable() {
            public void run() {
                ArduinoDetector.ProgressCallback cb = new ArduinoDetector.ProgressCallback() {
                    public void onProgress(String message) {
                        // Thread-safe queue push — NOT invokeLater per line.
                        queueLog(message);
                    }
                };

                final List<DetectedItem> found;
                try {
                    found = ArduinoDetector.detect(cb, detectorCancel);
                } catch (Exception ex) {
                    final String err = ex.getMessage();
                    queueLog("Scan error: " + err);
                    SwingUtilities.invokeLater(new Runnable() {
                        public void run() {
                            setBusy(false, "Scan failed.");
                            progressBar.setIndeterminate(false);
                            progressBar.setString("Error");
                        }
                    });
                    return;
                }

                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        scanThread = null;
                        progressBar.setIndeterminate(false);
                        flushLogQueue();   // make sure last batch is shown immediately

                        if (cancelRequested) {
                            setBusy(false, "Scan cancelled.");
                            progressBar.setString("Cancelled");
                            return;
                        }

                        detectedItems = found;
                        populateTree(detectedItems);

                        selectAllBtn.setEnabled(true);
                        selectNoneBtn.setEnabled(true);
                        bundleBtn.setEnabled(!detectedItems.isEmpty());
                        setBusy(false, null);
                        progressBar.setString("Scan complete");

                        if (detectedItems.isEmpty()) {
                            statusLabel.setText("No Arduino components found. Is Arduino IDE installed?");
                        } else {
                            startSizeThread();
                        }
                    }
                });
            }
        });
        scanThread.setDaemon(true);
        scanThread.setName("ArduinoScan");
        // Keep the EDT responsive even under GC/CPU pressure from the
        // DriverStore enumeration — let the UI thread preempt this one.
        scanThread.setPriority(Thread.NORM_PRIORITY - 1);
        scanThread.start();
    }

    // ════════════════════════════════════════════════════════════════════
    //  SIZE CALCULATION  — plain daemon Thread
    // ════════════════════════════════════════════════════════════════════

    private void startSizeThread() {
        final List<DetectedItem> snapshot = new ArrayList<DetectedItem>(detectedItems);

        if (sizeThread != null && sizeThread.isAlive()) {
            sizeThread.interrupt();
        }

        SwingUtilities.invokeLater(new Runnable() {
            public void run() { statusLabel.setText("Calculating size..."); }
        });

        sizeThread = new Thread(new Runnable() {
            public void run() {
                long total = 0;
                int  count = 0;
                int  sinceRepaint = 0;
                for (DetectedItem item : snapshot) {
                    if (Thread.currentThread().isInterrupted()) return;
                    if (item.isSelected()) {
                        total += item.computeSizeBlocking(); // off-EDT, safe to walk disk here
                        count++;
                        sinceRepaint++;
                        // Repaint the tree every few items so labels update
                        // progressively instead of all snapping in at the end.
                        if (sinceRepaint >= 5) {
                            sinceRepaint = 0;
                            SwingUtilities.invokeLater(new Runnable() {
                                public void run() { repaintAllTrees(); }
                            });
                        }
                    }
                }
                final String result = count + " items selected  |  Estimated: "
                        + FileUtils.formatSize(total);
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        repaintAllTrees();
                        statusLabel.setText(result);
                    }
                });
            }
        });
        sizeThread.setDaemon(true);
        sizeThread.setName("SizeCalc");
        sizeThread.start();
    }

    // ════════════════════════════════════════════════════════════════════
    //  BUNDLE
    // ════════════════════════════════════════════════════════════════════

    private void startBundleThread() {
        File bundleDir = new File(bundleDirField.getText().trim());
        String[] existing = bundleDir.list();
        if (bundleDir.exists() && existing != null && existing.length > 0) {
            int choice = JOptionPane.showConfirmDialog(this,
                    "Bundle folder is not empty:\n" + bundleDir.getAbsolutePath()
                    + "\n\nContinue and overwrite?",
                    "Folder Not Empty",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (choice != JOptionPane.YES_OPTION) return;
        }

        cancelRequested = false;
        setBusy(true, "Bundling...");
        logArea.setText("");
        synchronized (pendingLog) { pendingLog.setLength(0); lastSeenLogVersion = logVersion; }
        progressBar.setValue(0);
        progressBar.setString("0%");

        final List<DetectedItem> itemsCopy = new ArrayList<DetectedItem>(detectedItems);
        final File               finalDir  = bundleDir;

        final BundleWorker worker = new BundleWorker(itemsCopy, finalDir,
                new BundleWorker.Listener() {
            public void onLog(final String message) {
                // Still posted via invokeLater by BundleWorker — bundle copy
                // produces far fewer log lines than a full scan, so this is fine.
                appendLog(message);
            }
            public void onProgress(final int percent, final String currentItem) {
                progressBar.setValue(percent);
                progressBar.setString(percent + "%  " + currentItem);
            }
            public void onDone(final boolean success, final String message) {
                activeBundleWorker = null;
                setBusy(false, message);
                progressBar.setValue(success ? 100 : 0);
                progressBar.setString(success ? "Done!" : cancelRequested ? "Cancelled" : "Failed");
                if (success) {
                    JOptionPane.showMessageDialog(BundlePanel.this,
                            "Bundle created successfully!\n\n"
                            + finalDir.getParentFile().getAbsolutePath()
                            + File.separator + finalDir.getName() + ".7z"
                            + "\n\nCopy this single .7z file to USB, then run Deploy on each target PC.",
                            "Bundle Complete", JOptionPane.INFORMATION_MESSAGE);
                }
            }
        });

        activeBundleWorker = worker;
        worker.execute();
    }

    // ════════════════════════════════════════════════════════════════════
    //  CANCEL
    // ════════════════════════════════════════════════════════════════════

    private void requestCancel() {
        cancelRequested = true;
        detectorCancel.cancel();

        if (scanThread != null && scanThread.isAlive()) {
            scanThread.interrupt();
            queueLog("Scan cancelled.");
        }
        if (sizeThread != null && sizeThread.isAlive()) {
            sizeThread.interrupt();
        }
        if (activeBundleWorker != null) {
            activeBundleWorker.cancel();
            appendLog("Bundle cancelled.");
        }

        cancelBtn.setEnabled(false);
        progressBar.setIndeterminate(false);
        progressBar.setString("Cancelled");
        statusLabel.setText("Cancelled.");
    }

    // ════════════════════════════════════════════════════════════════════
    //  EDT helpers
    // ════════════════════════════════════════════════════════════════════

    private void repaintAllTrees() {
        setupTree.repaint();
        libraryTree.repaint();
        driverTree.repaint();
    }

    private void setBusy(boolean busy, String statusText) {
        scanBtn.setEnabled(!busy);
        cancelBtn.setEnabled(busy);
        bundleBtn.setEnabled(!busy && !detectedItems.isEmpty());
        selectAllBtn.setEnabled(!busy && !detectedItems.isEmpty());
        selectNoneBtn.setEnabled(!busy && !detectedItems.isEmpty());
        if (statusText != null) statusLabel.setText(statusText);
    }

    /** Direct single-line append. EDT only. Used by BundleWorker callbacks (low volume). */
    private void appendLog(String line) {
        logArea.append(line + "\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    /**
     * Distributes scanned items into the 3 tab trees:
     *   Tab 0: Arduino Setup (IDE + CLI + cores + config)
     *   Tab 1: Libraries
     *   Tab 2: Drivers
     * Tab titles show item counts. All items checked by default.
     */
    private void populateTree(List<DetectedItem> items) {
        setupRoot.removeAllChildren();
        libraryRoot.removeAllChildren();
        driverRoot.removeAllChildren();

        Map<DetectedItem.Group, List<DetectedItem>> groups =
                new LinkedHashMap<DetectedItem.Group, List<DetectedItem>>();
        for (DetectedItem.Group g : DetectedItem.Group.values()) {
            groups.put(g, new ArrayList<DetectedItem>());
        }
        for (DetectedItem item : items) {
            groups.get(item.getGroup()).add(item);
        }

        populateGroup(setupRoot,   setupTree,   groups.get(DetectedItem.Group.ARDUINO_SETUP));
        populateGroup(libraryRoot, libraryTree, groups.get(DetectedItem.Group.LIBRARIES));
        populateGroup(driverRoot,  driverTree,  groups.get(DetectedItem.Group.DRIVERS));

        tabbedPane.setTitleAt(0, "Arduino Setup (" + groups.get(DetectedItem.Group.ARDUINO_SETUP).size() + ")");
        tabbedPane.setTitleAt(1, "Libraries ("     + groups.get(DetectedItem.Group.LIBRARIES).size()     + ")");
        tabbedPane.setTitleAt(2, "Drivers ("       + groups.get(DetectedItem.Group.DRIVERS).size()       + ")");

        // All items start selected — keep header checkboxes in sync.
        setupAllCheck.setSelected(true);
        libraryAllCheck.setSelected(true);
        driverAllCheck.setSelected(true);
    }

    private void populateGroup(CheckBoxTreeNode root, JTree t, List<DetectedItem> items) {
        for (DetectedItem item : items) {
            root.add(new CheckBoxTreeNode(item));
        }
        DefaultTreeModel model = (DefaultTreeModel) t.getModel();
        model.reload();
        for (int i = 0; i < t.getRowCount(); i++) t.expandRow(i);
    }

    private void setAllChecked(boolean checked) {
        setupRoot.setChecked(checked);
        libraryRoot.setChecked(checked);
        driverRoot.setChecked(checked);
        ((DefaultTreeModel) setupTree.getModel()).reload();
        ((DefaultTreeModel) libraryTree.getModel()).reload();
        ((DefaultTreeModel) driverTree.getModel()).reload();
        for (int i = 0; i < setupTree.getRowCount();   i++) setupTree.expandRow(i);
        for (int i = 0; i < libraryTree.getRowCount(); i++) libraryTree.expandRow(i);
        for (int i = 0; i < driverTree.getRowCount();  i++) driverTree.expandRow(i);
        setupAllCheck.setSelected(checked);
        libraryAllCheck.setSelected(checked);
        driverAllCheck.setSelected(checked);
        startSizeThread();
    }
}
