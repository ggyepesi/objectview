package objectview.viewconfig;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Edits tab names, order and field assignments separately from the checked field selection. */
final class ViewTabsEditor {
    private final DefaultListModel<ViewConfig.Tab> tabs = new DefaultListModel<>();
    private final JList<ViewConfig.Tab> tabList = new JList<>(tabs);
    private final JList<String> fieldList;
    private final JPanel form = new JPanel(new BorderLayout(8, 8));
    private boolean showingTab;

    private ViewTabsEditor(List<ViewConfig.Tab> initial, List<String> fields) {
        tabs.addAll(initial);
        var known = new java.util.LinkedHashSet<>(fields);
        initial.forEach(tab -> known.addAll(tab.fields()));
        fieldList = new JList<>(known.toArray(String[]::new));
        tabList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tabList.getAccessibleContext().setAccessibleName("Tabs");
        fieldList.getAccessibleContext().setAccessibleName("Fields in the selected tab");
        tabList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) showTab();
        });
        fieldList.addListSelectionListener(event -> {
            if (!showingTab && !event.getValueIsAdjusting()) assignFields();
        });

        var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
        buttons.add(button("Add tab…", () -> nameTab(false)));
        buttons.add(button("Rename…", () -> nameTab(true)));
        buttons.add(button("Remove", () -> {
            int index = tabList.getSelectedIndex();
            if (index >= 0) tabs.remove(index);
            tabList.setSelectedIndex(Math.min(index, tabs.size() - 1));
            showTab();
        }));
        buttons.add(button("Move up", () -> move(-1)));
        buttons.add(button("Move down", () -> move(1)));
        var names = new JScrollPane(tabList);
        names.setBorder(BorderFactory.createTitledBorder("Tabs"));
        names.setPreferredSize(new Dimension(165, 230));
        var fieldsPanel = new JScrollPane(fieldList);
        fieldsPanel.setBorder(BorderFactory.createTitledBorder("Fields in selected tab"));
        fieldsPanel.setPreferredSize(new Dimension(270, 230));
        form.add(names, BorderLayout.WEST);
        form.add(fieldsPanel, BorderLayout.CENTER);
        form.add(buttons, BorderLayout.NORTH);
        if (!tabs.isEmpty()) tabList.setSelectedIndex(0);
        showTab();
    }

    static List<ViewConfig.Tab> edit(Component parent, List<ViewConfig.Tab> initial, List<String> fields) {
        var editor = new ViewTabsEditor(initial, fields);
        int result = JOptionPane.showConfirmDialog(parent, editor.form, "Field tabs",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return result == JOptionPane.OK_OPTION ? Collections.list(editor.tabs.elements()) : null;
    }

    private static JButton button(String label, Runnable action) {
        var button = new JButton(label);
        button.addActionListener(event -> action.run());
        return button;
    }

    private void nameTab(boolean rename) {
        int index = tabList.getSelectedIndex();
        if (rename && index < 0) return;
        String oldName = rename ? tabs.get(index).name() : "";
        String name = JOptionPane.showInputDialog(form, "Tab name", oldName);
        if (name == null || name.isBlank()) return;
        String clean = name.strip();
        if (Collections.list(tabs.elements()).stream().anyMatch(tab -> tab.name().equals(clean)
                && !tab.name().equals(oldName))) {
            JOptionPane.showMessageDialog(form, "A tab already has that name.");
            return;
        }
        if (rename) tabs.set(index, new ViewConfig.Tab(clean, tabs.get(index).fields()));
        else {
            tabs.addElement(new ViewConfig.Tab(clean, List.of()));
            tabList.setSelectedIndex(tabs.size() - 1);
        }
    }

    private void move(int direction) {
        int index = tabList.getSelectedIndex();
        int other = index + direction;
        if (index < 0 || other < 0 || other >= tabs.size()) return;
        var tab = tabs.get(index);
        tabs.set(index, tabs.get(other));
        tabs.set(other, tab);
        tabList.setSelectedIndex(other);
    }

    private void showTab() {
        var tab = tabList.getSelectedValue();
        showingTab = true;
        try {
            fieldList.setEnabled(tab != null);
            fieldList.clearSelection();
            if (tab == null) return;
            for (int i = 0; i < fieldList.getModel().getSize(); i++) {
                if (tab.fields().contains(fieldList.getModel().getElementAt(i))) {
                    fieldList.addSelectionInterval(i, i);
                }
            }
        } finally {
            showingTab = false;
        }
    }

    private void assignFields() {
        int selected = tabList.getSelectedIndex();
        if (selected < 0) return;
        var chosen = new ArrayList<>(fieldList.getSelectedValuesList());
        for (int i = 0; i < tabs.size(); i++) {
            var tab = tabs.get(i);
            var fields = i == selected ? chosen : tab.fields().stream().filter(field -> !chosen.contains(field)).toList();
            if (!tab.fields().equals(fields)) tabs.set(i, new ViewConfig.Tab(tab.name(), fields));
        }
    }
}
