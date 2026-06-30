package arduinodeploy.ui.components;

import arduinodeploy.model.DetectedItem;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.event.*;

/**
 * A JTree node that wraps a DetectedItem (or is just a category group header).
 */
public class CheckBoxTreeNode extends DefaultMutableTreeNode {

    private boolean checked;
    private final DetectedItem item; // null for group nodes
    private final String label;

    /** Group/header node */
    public CheckBoxTreeNode(String label) {
        super(label);
        this.label   = label;
        this.item    = null;
        this.checked = false;
    }

    /** Item node */
    public CheckBoxTreeNode(DetectedItem item) {
        super(item);
        this.item    = item;
        this.label   = item.getDescription();
        this.checked = item.isSelected();
    }

    public boolean isChecked()  { return checked; }
    public DetectedItem getItem() { return item; }
    public boolean isGroupNode()  { return item == null; }

    public void setChecked(boolean checked) {
        this.checked = checked;
        if (item != null) item.setSelected(checked);
        // propagate to children
        for (int i = 0; i < getChildCount(); i++) {
            Object child = getChildAt(i);
            if (child instanceof CheckBoxTreeNode) {
                ((CheckBoxTreeNode) child).setChecked(checked);
            }
        }
    }

    public void updateGroupState() {
        if (!isGroupNode()) return;
        int childCount = getChildCount();
        if (childCount == 0) { checked = false; return; }
        int checkedCount = 0;
        for (int i = 0; i < childCount; i++) {
            Object child = getChildAt(i);
            if (child instanceof CheckBoxTreeNode && ((CheckBoxTreeNode)child).isChecked()) {
                checkedCount++;
            }
        }
        checked = (checkedCount > 0);
    }

    @Override
    public String toString() {
        if (item != null) {
            return item.getDescription() + "  [" + item.getFormattedSize() + "]";
        }
        return label;
    }
}
