package arduinodeploy.model;

import java.io.*;
import java.util.*;

/**
 * Saved inside the bundle folder as manifest.properties.
 * Maps bundled sub-folder names → original absolute paths (for deploy).
 */
public class BundleManifest {

    public static final String MANIFEST_FILE = "manifest.properties";

    // key = relative path inside bundle, value = original absolute path on source PC
    private final Map<String, String> entries = new LinkedHashMap<>();
    // key = relative path inside bundle, value = category name
    private final Map<String, String> categories = new LinkedHashMap<>();
    // key = relative path inside bundle, value = description
    private final Map<String, String> descriptions = new LinkedHashMap<>();

    private String bundledOn = "";
    private String sourceHostname = "";

    public void addEntry(String relativePath, String originalAbsPath,
                         String category, String description) {
        entries.put(relativePath, originalAbsPath);
        categories.put(relativePath, category);
        descriptions.put(relativePath, description);
    }

    public Map<String, String> getEntries()      { return Collections.unmodifiableMap(entries); }
    public String getOriginalPath(String rel)    { return entries.get(rel); }
    public String getCategory(String rel)        { return categories.getOrDefault(rel, ""); }
    public String getDescription(String rel)     { return descriptions.getOrDefault(rel, rel); }

    public void setBundledOn(String ts)          { this.bundledOn = ts; }
    public void setSourceHostname(String h)      { this.sourceHostname = h; }
    public String getBundledOn()                 { return bundledOn; }
    public String getSourceHostname()            { return sourceHostname; }

    // ── Persistence ──────────────────────────────────────────────────────

    public void save(File bundleDir) throws IOException {
        Properties props = new Properties();
        props.setProperty("meta.bundledOn", bundledOn);
        props.setProperty("meta.sourceHostname", sourceHostname);
        props.setProperty("meta.entryCount", String.valueOf(entries.size()));

        int i = 0;
        for (Map.Entry<String, String> e : entries.entrySet()) {
            props.setProperty("entry." + i + ".rel",  e.getKey());
            props.setProperty("entry." + i + ".orig", e.getValue());
            props.setProperty("entry." + i + ".cat",  categories.getOrDefault(e.getKey(), ""));
            props.setProperty("entry." + i + ".desc", descriptions.getOrDefault(e.getKey(), ""));
            i++;
        }
        File mf = new File(bundleDir, MANIFEST_FILE);
        try (OutputStream out = new FileOutputStream(mf)) {
            props.store(out, "Arduino Deploy Bundle Manifest");
        }
    }

    public static BundleManifest load(File bundleDir) throws IOException {
        File mf = new File(bundleDir, MANIFEST_FILE);
        if (!mf.exists()) throw new FileNotFoundException("No manifest found in " + bundleDir);
        Properties props = new Properties();
        try (InputStream in = new FileInputStream(mf)) {
            props.load(in);
        }
        return fromProperties(props);
    }

    /** Builds a BundleManifest from an already-loaded Properties object (e.g. read directly out of a .7z entry). */
    public static BundleManifest fromProperties(Properties props) {
        BundleManifest m = new BundleManifest();
        m.bundledOn      = props.getProperty("meta.bundledOn", "");
        m.sourceHostname = props.getProperty("meta.sourceHostname", "");
        int count = Integer.parseInt(props.getProperty("meta.entryCount", "0"));
        for (int i = 0; i < count; i++) {
            String rel  = props.getProperty("entry." + i + ".rel",  "");
            String orig = props.getProperty("entry." + i + ".orig", "");
            String cat  = props.getProperty("entry." + i + ".cat",  "");
            String desc = props.getProperty("entry." + i + ".desc", "");
            if (!rel.isEmpty()) m.addEntry(rel, orig, cat, desc);
        }
        return m;
    }
}
