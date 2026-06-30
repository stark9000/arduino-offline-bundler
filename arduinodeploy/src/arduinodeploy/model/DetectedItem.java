package arduinodeploy.model;

import java.io.File;

public class DetectedItem {

    /** Fine-grained category — used for descriptive labels and bundle folder naming. */
    public enum Category {
        IDE("Arduino IDE"),
        CLI("Arduino CLI"),
        CORE("Board Core"),
        CONFIG("Config/Cache"),
        LIBRARY("Library"),
        DRIVER("Driver");

        private final String label;
        Category(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    /** Coarse grouping shown as the 3 main checkboxes in the UI. */
    public enum Group {
        ARDUINO_SETUP("Arduino Setup"),
        LIBRARIES("Libraries"),
        DRIVERS("Drivers");

        private final String label;
        Group(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    private final String path;
    private final Category category;
    private final String description;
    private boolean selected;
    private long sizeBytes = -1;

    public DetectedItem(String path, Category category, String description) {
        this.path = path;
        this.category = category;
        this.description = description;
        this.selected = true; // default selected
    }

    public String getPath()          { return path; }
    public Category getCategory()    { return category; }
    public String getDescription()   { return description; }
    public boolean isSelected()      { return selected; }
    public void setSelected(boolean selected) { this.selected = selected; }

    public File getFile()            { return new File(path); }

    /** Maps the fine-grained Category to one of the 3 main UI checkboxes. */
    public Group getGroup() {
        switch (category) {
            case LIBRARY: return Group.LIBRARIES;
            case DRIVER:  return Group.DRIVERS;
            default:      return Group.ARDUINO_SETUP;   // IDE, CLI, CORE, CONFIG
        }
    }

    /** Returns cached size, or -1 if not yet computed. NEVER touches disk — safe to call from the EDT. */
    public long getSizeBytes() {
        return sizeBytes;
    }

    /** Off-EDT only. Walks the filesystem and caches the result. Call this from a background thread. */
    public long computeSizeBlocking() {
        long computed = computeSize(new File(path));
        sizeBytes = computed;
        return computed;
    }

    private long computeSize(File f) {
        if (!f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) total += computeSize(c);
        }
        return total;
    }

    /** EDT-safe — never computes, just formats whatever's cached (or a placeholder). */
    public String getFormattedSize() {
        long b = getSizeBytes();
        if (b < 0) return "calculating...";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024.0);
        if (b < 1024 * 1024 * 1024) return String.format("%.1f MB", b / (1024.0 * 1024));
        return String.format("%.2f GB", b / (1024.0 * 1024 * 1024));
    }

    @Override
    public String toString() { return description + " [" + path + "]"; }
}
