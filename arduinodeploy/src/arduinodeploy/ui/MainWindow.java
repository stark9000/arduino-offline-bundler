package arduinodeploy.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

public class MainWindow extends JFrame {

    public MainWindow() {
        super("Arduino Deploy Tool");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setMinimumSize(new Dimension(700, 640));
        setPreferredSize(new Dimension(820, 720));
        buildUI();
        pack();
        setLocationRelativeTo(null);
    }

    private void buildUI() {
        // Header banner
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setBackground(new Color(0x1565C0));
        header.setBorder(new EmptyBorder(10, 16, 10, 16));

        JLabel titleLabel = new JLabel("Arduino Deploy Tool");
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 18));
        titleLabel.setForeground(Color.WHITE);

        JLabel subLabel = new JLabel("Bundle on source PC  →  deploy to offline target PCs");
        subLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));
        subLabel.setForeground(new Color(0xBBDEFB));

        JPanel titlePanel = new JPanel(new BorderLayout(0, 2));
        titlePanel.setOpaque(false);
        titlePanel.add(titleLabel, BorderLayout.NORTH);
        titlePanel.add(subLabel,   BorderLayout.SOUTH);
        header.add(titlePanel, BorderLayout.CENTER);

        // Arduino logo-ish circle
        JLabel logoLabel = new JLabel("⬡") {
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g;
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(0x00979D)); // Arduino teal
                g2.fillOval(0, 0, getWidth(), getHeight());
                super.paintComponent(g);
            }
        };
        logoLabel.setPreferredSize(new Dimension(44, 44));
        logoLabel.setHorizontalAlignment(SwingConstants.CENTER);
        header.add(logoLabel, BorderLayout.EAST);

        // Tabs
        JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP);
        tabs.setFont(tabs.getFont().deriveFont(Font.BOLD, 13f));

        BundlePanel bundlePanel = new BundlePanel();
        DeployPanel deployPanel = new DeployPanel();

        tabs.addTab("📦  Bundle  (Source PC)",  bundlePanel);
        tabs.addTab("🚀  Deploy  (Target PC)",   deployPanel);

        // Tab tooltip hints
        tabs.setToolTipTextAt(0, "Run this on YOUR PC to scan and bundle Arduino files");
        tabs.setToolTipTextAt(1, "Run this on the OFFLINE TARGET PC to deploy the bundle");

        // Footer
        JLabel footer = new JLabel(
            "  Tip: Run as Administrator for driver installation (pnputil). "
            + "Copy the whole bundle folder to USB, then run Deploy on each target PC.");
        footer.setFont(new Font("SansSerif", Font.ITALIC, 11));
        footer.setForeground(Color.GRAY);
        footer.setBorder(new EmptyBorder(4, 8, 4, 8));

        getContentPane().setLayout(new BorderLayout(0, 0));
        getContentPane().add(header, BorderLayout.NORTH);
        getContentPane().add(tabs,   BorderLayout.CENTER);
        getContentPane().add(footer, BorderLayout.SOUTH);
    }
}
