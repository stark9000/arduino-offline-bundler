package arduinodeploy.ui.components;

import arduinodeploy.model.DetectedItem;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;

public class CheckBoxTreeCellRenderer extends DefaultTreeCellRenderer {

    private final JPanel panel = new JPanel(new BorderLayout(4, 0));
    private final JCheckBox checkBox = new JCheckBox();
    private final JLabel textLabel = new JLabel();
    private final JLabel pathLabel = new JLabel();
    private final JPanel textPanel = new JPanel(new BorderLayout(0, 1));

    // Category colors
    private static final Color IDE_COLOR    = new Color(0x1565C0);
    private static final Color CORE_COLOR   = new Color(0x2E7D32);
    private static final Color LIB_COLOR    = new Color(0x6A1B9A);
    private static final Color DRIVER_COLOR = new Color(0xBF360C);
    private static final Color CONFIG_COLOR = new Color(0x558B2F);
    private static final Color CLI_COLOR    = new Color(0x283593);
    private static final Color GROUP_COLOR  = new Color(0x37474F);

    public CheckBoxTreeCellRenderer() {
        panel.setOpaque(false);
        textPanel.setOpaque(false);
        checkBox.setOpaque(false);
        textLabel.setFont(UIManager.getFont("Tree.font"));
        pathLabel.setFont(UIManager.getFont("Tree.font").deriveFont(Font.PLAIN, 10f));
        pathLabel.setForeground(Color.GRAY);
        textPanel.add(textLabel, BorderLayout.NORTH);
        textPanel.add(pathLabel, BorderLayout.SOUTH);
        panel.add(checkBox, BorderLayout.WEST);
        panel.add(textPanel, BorderLayout.CENTER);
    }

    @Override
    public Component getTreeCellRendererComponent(JTree tree, Object value,
            boolean sel, boolean expanded, boolean leaf, int row, boolean hasFocus) {

        if (!(value instanceof CheckBoxTreeNode)) {
            return super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus);
        }

        CheckBoxTreeNode node = (CheckBoxTreeNode) value;

        checkBox.setSelected(node.isChecked());

        if (node.isGroupNode()) {
            textLabel.setText(node.toString());
            textLabel.setFont(textLabel.getFont().deriveFont(Font.BOLD, 12f));
            textLabel.setForeground(GROUP_COLOR);
            pathLabel.setText("");
            checkBox.setVisible(true);
        } else {
            DetectedItem item = node.getItem();
            textLabel.setText(node.toString());
            textLabel.setFont(UIManager.getFont("Tree.font").deriveFont(Font.PLAIN, 12f));
            textLabel.setForeground(categoryColor(item.getCategory()));
            pathLabel.setText(item.getPath());
            checkBox.setVisible(true);
        }

        if (sel) {
            panel.setBackground(UIManager.getColor("Tree.selectionBackground"));
            panel.setOpaque(true);
        } else {
            panel.setOpaque(false);
        }

        return panel;
    }

    private Color categoryColor(DetectedItem.Category cat) {
        switch (cat) {
            case IDE:    return IDE_COLOR;
            case CLI:    return CLI_COLOR;
            case CORE:   return CORE_COLOR;
            case LIBRARY:return LIB_COLOR;
            case DRIVER: return DRIVER_COLOR;
            case CONFIG: return CONFIG_COLOR;
            default:     return Color.DARK_GRAY;
        }
    }
}
