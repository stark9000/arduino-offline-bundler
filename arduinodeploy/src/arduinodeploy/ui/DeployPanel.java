package arduinodeploy.ui;

import arduinodeploy.model.BundleManifest;
import arduinodeploy.util.DeployWorker;
import arduinodeploy.util.FileUtils;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Panel used on TARGET PCs (offline).
 * Open a bundle folder -> review items -> Deploy.
 *
 * DeployWorker is a plain daemon Thread (see DeployWorker.java) — no SwingWorker.
 * Cancel button calls activeWorker.cancel(), which sets a volatile flag and
 * interrupts the worker thread; the next file-copy check (or loop iteration)
 * notices and stops within a couple of MB.
 */
public class DeployPanel extends JPanel {

    private JTextField bundleDirField;
    private JButton browseBtn, loadBtn, deployBtn, deployToFolderBtn, cancelBtn, selectAllBtn, selectNoneBtn;
    private JCheckBox skipExistingCheck;
    private JProgressBar progressBar;
    private JTextArea logArea;
    private JLabel statusLabel;
    private JLabel metaLabel;

    private BundleManifest manifest;
    private File bundleDir;
    private File tempExtractDir = null;  // set once a .7z has actually been extracted (only happens at deploy time)
    private File pendingArchiveFile = null; // set when a .7z is loaded but not yet extracted

    // Set when a deploy starts, cleared in onDone(). Cancel button reads this.
    private volatile DeployWorker activeWorker = null;

    private DefaultListModel<EntryItem> listModel;

    public DeployPanel() {
        setLayout(new BorderLayout(8, 8));
        setBorder(new EmptyBorder(12, 12, 12, 12));
        buildUI();
    }

    /** Maps a manifest Category string back to its Group tab — mirrors DetectedItem.getGroup(). */
    private static String groupOf(String category) {
        if ("LIBRARY".equals(category)) return "LIBRARIES";
        if ("DRIVER".equals(category))  return "DRIVERS";
        return "ARDUINO_SETUP"; // IDE, CLI, CORE, CONFIG
    }

    private DefaultListModel<EntryItem> setupListModel, libraryListModel, driverListModel;
    private JList<EntryItem> setupList, libraryList, driverList;
    private JTabbedPane entryTabs;

    /** Builds one checkbox-style JList for a single group tab (shares EntryItem objects with the master listModel). */
    private JList<EntryItem> createGroupList(final DefaultListModel<EntryItem> model) {
        final JList<EntryItem> list = new JList<EntryItem>(model);
        list.setCellRenderer(new CheckboxListRenderer());
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(28);
        list.addMouseListener(new java.awt.event.MouseAdapter() {
            public void mouseClicked(java.awt.event.MouseEvent e) {
                int index = list.locationToIndex(e.getPoint());
                if (index >= 0) {
                    EntryItem item = model.getElementAt(index);
                    item.selected = !item.selected;
                    list.repaint();
                }
            }
        });
        return list;
    }

    // ── Inner model for JList ────────────────────────────────────────────
    private static class EntryItem {
        final String rel;
        final String description;
        final String category;
        boolean selected;

        EntryItem(String rel, String description, String category) {
            this.rel         = rel;
            this.description = description;
            this.category    = category;
            this.selected    = true;
        }

        public String toString() {
            return "[" + category + "]  " + description;
        }
    }

    // ── UI construction ──────────────────────────────────────────────────
    private void buildUI() {

        JPanel sourceRow = new JPanel(new BorderLayout(4, 0));
        sourceRow.setBorder(new TitledBorder("Bundle Folder (from USB / network share)"));
        bundleDirField = new JTextField();
        browseBtn = new JButton("Browse...");
        loadBtn   = new JButton("Load Bundle");
        loadBtn.setFont(loadBtn.getFont().deriveFont(Font.BOLD));
        JPanel sourceButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        sourceButtons.add(browseBtn);
        sourceButtons.add(loadBtn);
        sourceRow.add(bundleDirField, BorderLayout.CENTER);
        sourceRow.add(sourceButtons, BorderLayout.EAST);

        metaLabel = new JLabel("  Load a bundle to see its contents.");
        metaLabel.setForeground(Color.GRAY);
        metaLabel.setFont(metaLabel.getFont().deriveFont(Font.ITALIC));

        JPanel selBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        selectAllBtn  = new JButton("Select All");
        selectNoneBtn = new JButton("Deselect All");
        selectAllBtn.setEnabled(false);
        selectNoneBtn.setEnabled(false);
        selBar.add(selectAllBtn);
        selBar.add(selectNoneBtn);

        listModel = new DefaultListModel<EntryItem>(); // master list — used by deploy/select-all logic
        setupListModel   = new DefaultListModel<EntryItem>();
        libraryListModel = new DefaultListModel<EntryItem>();
        driverListModel  = new DefaultListModel<EntryItem>();

        setupList   = createGroupList(setupListModel);
        libraryList = createGroupList(libraryListModel);
        driverList  = createGroupList(driverListModel);

        entryTabs = new JTabbedPane();
        entryTabs.addTab("Arduino Setup", new JScrollPane(setupList));
        entryTabs.addTab("Libraries",     new JScrollPane(libraryList));
        entryTabs.addTab("Drivers",       new JScrollPane(driverList));
        entryTabs.setPreferredSize(new Dimension(500, 300));
        entryTabs.setBorder(new TitledBorder("Bundle Contents (check items to deploy)"));

        progressBar = new JProgressBar(0, 100);
        progressBar.setStringPainted(true);
        progressBar.setString("Ready");

        logArea = new JTextArea(8, 40);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(new TitledBorder("Deploy Log"));

        statusLabel = new JLabel("Load a bundle folder first.");
        statusLabel.setForeground(new Color(0x37474F));

        deployBtn = new JButton("Deploy to This PC");
        deployBtn.setFont(deployBtn.getFont().deriveFont(Font.BOLD, 13f));
        deployBtn.setEnabled(false);
        deployBtn.setBackground(new Color(0x1B5E20));
        deployBtn.setForeground(Color.WHITE);
        deployBtn.setOpaque(true);

        deployToFolderBtn = new JButton("Deploy to Folder...");
        deployToFolderBtn.setEnabled(false);

        cancelBtn = new JButton("Cancel");
        cancelBtn.setEnabled(false);
        cancelBtn.setForeground(new Color(0xB71C1C));

        skipExistingCheck = new JCheckBox("Skip files that already exist (don't overwrite)", true);

        JPanel deployButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        deployButtons.add(cancelBtn);
        deployButtons.add(deployToFolderBtn);
        deployButtons.add(deployBtn);

        JPanel bottomBar = new JPanel(new BorderLayout(8, 0));
        bottomBar.add(statusLabel,   BorderLayout.CENTER);
        bottomBar.add(deployButtons, BorderLayout.EAST);

        JPanel optionsBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        optionsBar.add(skipExistingCheck);

        JPanel topPanel = new JPanel(new BorderLayout(0, 4));
        topPanel.add(sourceRow, BorderLayout.NORTH);
        topPanel.add(metaLabel, BorderLayout.CENTER);
        topPanel.add(selBar,    BorderLayout.SOUTH);

        JPanel centerPanel = new JPanel(new BorderLayout(0, 4));
        centerPanel.add(entryTabs, BorderLayout.CENTER);
        centerPanel.add(optionsBar, BorderLayout.SOUTH);

        JPanel southPanel = new JPanel(new BorderLayout(0, 4));
        southPanel.add(progressBar, BorderLayout.NORTH);
        southPanel.add(logScroll,   BorderLayout.CENTER);
        southPanel.add(bottomBar,   BorderLayout.SOUTH);

        add(topPanel,    BorderLayout.NORTH);
        add(centerPanel, BorderLayout.CENTER);
        add(southPanel,  BorderLayout.SOUTH);

        // ── Actions ──────────────────────────────────────────────────────
        browseBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                JFileChooser fc = new JFileChooser(bundleDirField.getText());
                fc.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
                fc.setFileFilter(new javax.swing.filechooser.FileFilter() {
                    public boolean accept(File f) {
                        return f.isDirectory() || f.getName().toLowerCase().endsWith(".7z");
                    }
                    public String getDescription() { return "7z Bundle (*.7z) or Bundle Folder"; }
                });
                if (fc.showOpenDialog(DeployPanel.this) == JFileChooser.APPROVE_OPTION) {
                    bundleDirField.setText(fc.getSelectedFile().getAbsolutePath());
                }
            }
        });

        loadBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { doLoadBundle(); }
        });

        selectAllBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { setAllSelected(true); }
        });

        selectNoneBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { setAllSelected(false); }
        });

        deployBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) { doDeploy(null); }
        });

        deployToFolderBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                JFileChooser fc = new JFileChooser();
                fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                fc.setDialogTitle("Choose Destination Folder");
                if (fc.showOpenDialog(DeployPanel.this) == JFileChooser.APPROVE_OPTION) {
                    doDeploy(fc.getSelectedFile());
                }
            }
        });

        cancelBtn.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                if (activeWorker != null) {
                    activeWorker.cancel();
                    cancelBtn.setEnabled(false);
                    progressBar.setString("Cancelling...");
                    statusLabel.setText("Cancelling deploy...");
                }
            }
        });
    }

    // ── Load bundle ──────────────────────────────────────────────────────
    private void doLoadBundle() {
        String path = bundleDirField.getText().trim();
        if (path.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Please enter or browse to the bundle (.7z file or folder).",
                "Nothing Selected", JOptionPane.WARNING_MESSAGE);
            return;
        }
        File selected = new File(path);
        if (!selected.exists()) {
            JOptionPane.showMessageDialog(this, "Path does not exist:\n" + path,
                "Not Found", JOptionPane.WARNING_MESSAGE);
            return;
        }

        // Clean up any previous extraction before loading a new one.
        cleanupTempExtractDir();
        pendingArchiveFile = null;

        if (selected.isDirectory()) {
            bundleDir = selected;
            try {
                finishLoadBundle(BundleManifest.load(bundleDir));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this,
                    "Could not read bundle manifest:\n" + ex.getMessage(),
                    "Load Error", JOptionPane.ERROR_MESSAGE);
            }
            return;
        }

        // Fast path: a plain sidecar manifest file sits right next to the .7z
        // (written by newer Bundle runs) — tiny plain-text file, instant to read.
        File sidecar = new File(selected.getParentFile(), selected.getName() + ".manifest.properties");
        if (sidecar.exists()) {
            try {
                java.util.Properties props = new java.util.Properties();
                java.io.InputStream in = new java.io.FileInputStream(sidecar);
                try { props.load(in); } finally { in.close(); }
                bundleDir = null;
                pendingArchiveFile = selected;
                finishLoadBundle(BundleManifest.fromProperties(props));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this,
                    "Could not read sidecar manifest:\n" + ex.getMessage(),
                    "Load Error", JOptionPane.ERROR_MESSAGE);
            }
            return;
        }

        // Fallback (older bundles with no sidecar yet): read manifest.properties
        // out of the archive itself, off the EDT since it touches the 7z reader.
        loadBtn.setEnabled(false);
        browseBtn.setEnabled(false);
        statusLabel.setText("Reading bundle contents...");
        logArea.setText("");

        final File archiveFile = selected;
        Thread peekThread = new Thread(new Runnable() {
            public void run() {
                BundleManifest loaded = null;
                Exception error = null;
                try {
                    loaded = BundleManifest.fromProperties(
                            FileUtils.readManifestFromArchive(archiveFile));
                } catch (Exception ex) {
                    error = ex;
                }
                final BundleManifest finalManifest = loaded;
                final Exception finalError = error;
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        loadBtn.setEnabled(true);
                        browseBtn.setEnabled(true);
                        if (finalError != null) {
                            statusLabel.setText("Failed to read bundle.");
                            JOptionPane.showMessageDialog(DeployPanel.this,
                                "Could not read bundle manifest:\n" + finalError.getMessage(),
                                "Load Error", JOptionPane.ERROR_MESSAGE);
                            return;
                        }
                        bundleDir = null;                 // not extracted yet
                        pendingArchiveFile = archiveFile;  // extraction happens at deploy time
                        finishLoadBundle(finalManifest);
                    }
                });
            }
        });
        peekThread.setDaemon(true);
        peekThread.setName("ManifestPeek");
        peekThread.start();
    }

    /** EDT only — populates the entry list from an already-loaded manifest. */
    private void finishLoadBundle(BundleManifest loadedManifest) {
        manifest = loadedManifest;

        metaLabel.setText("  Bundled on: " + manifest.getBundledOn()
            + "   |   Items: " + manifest.getEntries().size());
        metaLabel.setForeground(new Color(0x1565C0));

        listModel.clear();
        setupListModel.clear();
        libraryListModel.clear();
        driverListModel.clear();

        int setupCount = 0, libraryCount = 0, driverCount = 0;
        for (Map.Entry<String, String> e : manifest.getEntries().entrySet()) {
            String category = manifest.getCategory(e.getKey());
            EntryItem item = new EntryItem(
                e.getKey(),
                manifest.getDescription(e.getKey()) + "\n  -> " + e.getValue(),
                category
            );
            listModel.addElement(item);

            String group = groupOf(category);
            if ("LIBRARIES".equals(group)) {
                libraryListModel.addElement(item);
                libraryCount++;
            } else if ("DRIVERS".equals(group)) {
                driverListModel.addElement(item);
                driverCount++;
            } else {
                setupListModel.addElement(item);
                setupCount++;
            }
        }

        entryTabs.setTitleAt(0, "Arduino Setup (" + setupCount + ")");
        entryTabs.setTitleAt(1, "Libraries ("     + libraryCount + ")");
        entryTabs.setTitleAt(2, "Drivers ("       + driverCount + ")");

        selectAllBtn.setEnabled(true);
        selectNoneBtn.setEnabled(true);
        deployBtn.setEnabled(true);
        deployToFolderBtn.setEnabled(true);
        statusLabel.setText(manifest.getEntries().size() + " items in bundle. Select what to deploy.");
    }

    /** EDT only. Deletes the temp folder from a previous .7z extraction, if any. */
    private void cleanupTempExtractDir() {
        if (tempExtractDir != null) {
            try { FileUtils.deleteRecursive(tempExtractDir); } catch (Exception ignored) {}
            tempExtractDir = null;
        }
    }

    // ── Deploy ───────────────────────────────────────────────────────────
    /** destFolder == null means deploy to original recorded locations; non-null means deploy under that folder instead. */
    private void doDeploy(final File destFolder) {
        boolean hasDrivers = false;
        final Set<String> selectedRels = new HashSet<String>();
        for (int i = 0; i < listModel.getSize(); i++) {
            EntryItem item = listModel.getElementAt(i);
            if (item.selected) {
                selectedRels.add(item.rel);
                if (item.category.equals("DRIVER")) hasDrivers = true;
            }
        }

        if (selectedRels.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Nothing selected to deploy.",
                "Nothing Selected", JOptionPane.WARNING_MESSAGE);
            return;
        }

        if (hasDrivers && destFolder == null) {
            JOptionPane.showMessageDialog(this,
                "Driver installation detected.\n\n"
                + "Make sure you are running this app as Administrator,\n"
                + "otherwise pnputil will fail.\n\n"
                + "Right-click the .jar or .exe and choose 'Run as administrator'.",
                "Admin Required for Drivers", JOptionPane.WARNING_MESSAGE);
        } else if (hasDrivers && destFolder != null) {
            JOptionPane.showMessageDialog(this,
                "Driver entries will be copied as plain files into the chosen folder\n"
                + "(no pnputil/silent install runs in 'Deploy to Folder' mode).",
                "Drivers Will Be Copied Only", JOptionPane.INFORMATION_MESSAGE);
        }

        deployBtn.setEnabled(false);
        deployToFolderBtn.setEnabled(false);
        cancelBtn.setEnabled(true);
        loadBtn.setEnabled(false);
        browseBtn.setEnabled(false);
        logArea.setText("");
        progressBar.setValue(0);
        progressBar.setString("0%");

        if (pendingArchiveFile != null) {
            extractThenDeploy(selectedRels, destFolder);
        } else {
            launchDeployWorker(selectedRels, destFolder);
        }
    }

    /** Extracts the .7z archive (deferred from load time) before deploying, off the EDT. */
    private void extractThenDeploy(final Set<String> selectedRels, final File destFolder) {
        statusLabel.setText("Extracting bundle...");
        progressBar.setIndeterminate(true);
        progressBar.setString("Extracting...");

        final File archiveFile = pendingArchiveFile;
        final File extractDir = new File(System.getProperty("java.io.tmpdir"),
                "arduino_deploy_extract_" + System.currentTimeMillis());

        Thread extractThread = new Thread(new Runnable() {
            public void run() {
                try {
                    FileUtils.extract7z(archiveFile, extractDir,
                            new FileUtils.BulkProgressListener() {
                                public void onFile(final int index, final int total, final String relativePath) {
                                    SwingUtilities.invokeLater(new Runnable() {
                                        public void run() {
                                            logArea.append("Extracting: " + relativePath + "\n");
                                            logArea.setCaretPosition(logArea.getDocument().getLength());
                                            progressBar.setString("Extracting " + index + " / " + total);
                                        }
                                    });
                                }
                            });
                } catch (final Exception ex) {
                    SwingUtilities.invokeLater(new Runnable() {
                        public void run() {
                            progressBar.setIndeterminate(false);
                            deployBtn.setEnabled(true);
                            deployToFolderBtn.setEnabled(true);
                            cancelBtn.setEnabled(false);
                            loadBtn.setEnabled(true);
                            browseBtn.setEnabled(true);
                            statusLabel.setText("Extraction failed.");
                            JOptionPane.showMessageDialog(DeployPanel.this,
                                "Could not extract archive:\n" + ex.getMessage(),
                                "Extract Error", JOptionPane.ERROR_MESSAGE);
                        }
                    });
                    return;
                }
                SwingUtilities.invokeLater(new Runnable() {
                    public void run() {
                        progressBar.setIndeterminate(false);
                        bundleDir = extractDir;
                        tempExtractDir = extractDir;
                        pendingArchiveFile = null;
                        launchDeployWorker(selectedRels, destFolder);
                    }
                });
            }
        });
        extractThread.setDaemon(true);
        extractThread.setName("BundleExtract");
        extractThread.start();
    }

    /** EDT only — actually starts copying/installing selected items from bundleDir (already a real folder). */
    private void launchDeployWorker(Set<String> selectedRels, final File destFolder) {
        progressBar.setValue(0);
        progressBar.setString("0%");

        boolean skipExisting = skipExistingCheck.isSelected();

        DeployWorker worker = new DeployWorker(bundleDir, manifest, selectedRels,
            destFolder, skipExisting,
            new DeployWorker.Listener() {
                public void onLog(String message) {
                    logArea.append(message + "\n");
                    logArea.setCaretPosition(logArea.getDocument().getLength());
                }
                public void onProgress(int percent, String currentItem) {
                    progressBar.setValue(percent);
                    progressBar.setString(percent + "%  " + currentItem);
                }
                public void onDone(boolean success, String message) {
                    activeWorker = null;
                    statusLabel.setText(message);
                    deployBtn.setEnabled(true);
                    deployToFolderBtn.setEnabled(true);
                    cancelBtn.setEnabled(false);
                    loadBtn.setEnabled(true);
                    browseBtn.setEnabled(true);
                    progressBar.setValue(success ? 100 : 0);
                    boolean wasCancelled = message != null
                            && message.toLowerCase().indexOf("cancel") >= 0;
                    progressBar.setString(success ? "Done!" : (wasCancelled ? "Cancelled" : "Failed"));

                    if (success) {
                        cleanupTempExtractDir(); // temp .7z extraction is no longer needed
                        String where = destFolder != null
                                ? "into:\n" + destFolder.getAbsolutePath()
                                : "to their original locations.";
                        JOptionPane.showMessageDialog(DeployPanel.this,
                            "Deploy complete!\n\nAll selected items have been copied " + where,
                            "Deploy Complete", JOptionPane.INFORMATION_MESSAGE);
                    } else if (!wasCancelled) {
                        JOptionPane.showMessageDialog(DeployPanel.this,
                            "Deploy finished with errors.\nCheck the log for details.",
                            "Deploy Errors", JOptionPane.WARNING_MESSAGE);
                    }
                }
            });

        activeWorker = worker;
        worker.execute();
    }

    private void setAllSelected(boolean selected) {
        for (int i = 0; i < listModel.getSize(); i++) {
            listModel.getElementAt(i).selected = selected;
        }
        setupList.repaint();
        libraryList.repaint();
        driverList.repaint();
    }

    // ── Custom checkbox list cell renderer ───────────────────────────────
    private static class CheckboxListRenderer implements javax.swing.ListCellRenderer<EntryItem> {
        private final JCheckBox checkBox = new JCheckBox();

        public Component getListCellRendererComponent(
                JList<? extends EntryItem> list, EntryItem value,
                int index, boolean isSelected, boolean cellHasFocus) {

            checkBox.setText(value.toString());
            checkBox.setSelected(value.selected);
            checkBox.setBackground(isSelected
                ? list.getSelectionBackground()
                : list.getBackground());
            checkBox.setForeground(isSelected
                ? list.getSelectionForeground()
                : list.getForeground());
            checkBox.setFont(list.getFont());
            checkBox.setOpaque(true);
            return checkBox;
        }
    }
}
