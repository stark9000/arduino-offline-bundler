package arduinodeploy;

import arduinodeploy.ui.MainWindow;
import javax.swing.*;

public class Main {
    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {}

        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                MainWindow win = new MainWindow();
                win.setVisible(true);
            }
        });
    }
}
