package objectview.render;

import objectview.field.FieldProperties;
import objectview.field.FieldPath;
import objectview.field.LinkedTextSequence;
import objectview.plan.ScalarText;
import objectview.text.TextSelectable;
import objectview.text.TextSelection;
import objectview.text.TextSelectionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

public class TextRow extends JComponent implements TextSelectable {

    private static final Logger log = LoggerFactory.getLogger(TextRow.class);

    private static final int PAD_X = 6;
    private static final int PAD_Y = 4;
    private static final int GAP = 8;
    private static final int MAX_PREF_WIDTH = 420;
    /** One leading control gutter for every peer field row. Rows without a
     * disclosure glyph leave it empty, so their field names still align with
     * reference and collection field names. */
    static final int FIELD_GUTTER = 12;
    static final int FIELD_NAME_X = PAD_X + FIELD_GUTTER;

    private static final Color SEARCH_HIGHLIGHT =
            new Color(255, 245, 120);
    private static final Color SELECTION_BACKGROUND =
            new Color(80, 140, 255);
    private static final Color SELECTION_FOREGROUND =
            Color.WHITE;

    private record PaintLine(String text,
                             int x,
                             int baseline,
                             int top,
                             int bottom,
                             int lineIndex,
                             int sourceLineIndex,
                             int sourceStart) {
    }

    private record TextPosition(int lineIndex, int offset) {
    }

    private final String fieldName;
    private final FieldPath fieldPath;
    private final List<String> lines;
    private final LinkedTextSequence linkedText;
    private List<String> highlightTokens = List.of();
    private int selectedSearchSourceLine = -1;

    private final TextSelection selection =
            new TextSelection();

    private int cachedWidth = -1;
    private List<PaintLine> cachedPaintLines = new ArrayList<>();

    public TextRow(String fieldName,
                   FieldPath fieldPath,
                   Object rawValue) {
        this(fieldName, fieldPath,
                rawValue instanceof LinkedTextSequence sequence ? List.of(sequence.text().split("\n", -1))
                        : rawValue == null ? List.of() : List.of(ScalarText.of(rawValue)),
                rawValue instanceof LinkedTextSequence sequence ? sequence : null);
    }

    public TextRow(String fieldName,
                   FieldPath fieldPath,
                   List<String> lines) {
        this(fieldName, fieldPath, lines, null);
    }

    private TextRow(String fieldName,
                    FieldPath fieldPath,
                    List<String> lines,
                    LinkedTextSequence linkedText) {
        Card.RenderStats.textRows++;

        this.fieldName = fieldName == null ? "" : fieldName;
        this.fieldPath = fieldPath == null ? FieldPath.ROOT : fieldPath;
        this.lines = lines == null ? List.of() : new ArrayList<>(lines);
        this.linkedText = linkedText;

        setOpaque(false);
        setFocusable(true);
        if (linkedText != null && linkedText.hasLinks()) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        putClientProperty(FieldProperties.FIELD_NAME_PROPERTY, this.fieldName);
        putClientProperty(FieldProperties.FIELD_PATH_PROPERTY, this.fieldPath);
        putClientProperty(FieldProperties.FIELD_VALUE_PROPERTY,
                          String.join(" ", this.lines));

        addMouseListener(TextCopyMouseHandler.INSTANCE);
        addMouseMotionListener(TextCopyMouseHandler.INSTANCE);
        if (linkedText == null || !linkedText.hasLinks()) {
            setToolTipText("Drag to select · " + copyKeyName() + "/right-click to read or copy");
        } else {
            showLinkDestinationOnHover();
        }

        registerCopyShortcut();
    }

    /** Whether this rendered text is the on-screen representation of a configured
     * field path. Specialised text renderers (not search) own any projection from
     * a source value to the text they paint. */
    public boolean represents(FieldPath selectedPath) {
        return selectedPath != null && fieldPath.equals(selectedPath);
    }

    protected final FieldPath fieldPath() {
        return fieldPath;
    }

    /** Match against the same text atoms this component paints. */
    public boolean matchesRenderedText(List<String> tokens, boolean exact) {
        if (tokens == null || tokens.isEmpty()) return false;
        List<String> wanted = tokens.stream()
                .map(s -> s == null ? "" : s.toLowerCase().trim())
                .filter(s -> !s.isBlank()).toList();
        if (wanted.isEmpty()) return false;
        List<String> atoms = lines.stream()
                .map(s -> s == null ? "" : s.toLowerCase().trim())
                .filter(s -> !s.isBlank()).toList();
        if (exact) {
            String value = String.join(" ", wanted);
            return atoms.stream().anyMatch(value::equals);
        }
        String rendered = String.join(" ", atoms);
        return wanted.stream().allMatch(rendered::contains);
    }

    protected Color valueColor() {
        return getForeground();
    }

    protected boolean underlineValue() {
        return false;
    }

    protected int underlineThickness() {
        return 1;
    }

    protected void valueClicked(MouseEvent e) {
    }

    protected void addExtraCopyMenuItems(JPopupMenu menu) {
    }

    /** Width reserved at the far left for a leading glyph (e.g. an expand
     *  triangle). Every row reserves the same gutter; subclasses that draw one
     *  override this only if their glyph requires a different width, and also override
     *  {@link #paintLeadingGlyph}. */
    protected int leadingGlyphWidth() {
        return FIELD_GUTTER;
    }

    /** Paint a leading glyph at {@code x} (the left pad), aligned to the first
     *  line's {@code baseline} / {@code ascent}. No-op by default. */
    protected void paintLeadingGlyph(Graphics2D g2, int x, int baseline, int ascent) {
    }

    protected void copyToClipboard(String text) {
        Toolkit.getDefaultToolkit()
               .getSystemClipboard()
               .setContents(new StringSelection(text == null ? "" : text),
                            null);
    }

    private static String copyKeyName() {
        return menuShortcutMask()
                == java.awt.event.InputEvent.META_DOWN_MASK
                ? "Cmd+C" : "Ctrl+C";
    }

    private void registerCopyShortcut() {
        int menuMask = menuShortcutMask();

        getInputMap(WHEN_FOCUSED).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_C, menuMask), "copy");

        getActionMap().put("copy", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                String sel = selectedText();
                copyToClipboard(sel.isBlank() ? valueText() : sel);
            }
        });
    }

    private static int menuShortcutMask() {
        try {
            return Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (HeadlessException ignored) {
            return java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
    }

    public void beginSelection(Point p) {
        TextSelectionManager.activate(this);

        pressPoint = p;
        requestFocusInWindow();
        TextPosition pos = positionAt(p, computePaintLines(getWidth()));
        selection.setAnchor(pos.lineIndex(), pos.offset());
        repaint();
    }

    // The press point, so a near-stationary release counts as a CLICK even if it
    // lands on a different character offset (a hand-click wobbles a pixel or two;
    // without this it was mistaken for a text-selection drag and the click — e.g. a
    // reference navigation — silently did nothing).
    private Point pressPoint;
    private static final int CLICK_SLOP = 4;   // px

    public void updateSelection(Point p) {
        if (!selection.hasAnchor()) {
            beginSelection(p);
            return;
        }

        TextPosition pos = positionAt(p, computePaintLines(getWidth()));
        selection.setFocus(pos.lineIndex(), pos.offset());
        repaint();
    }

    public void endSelection(Point p) {
        updateSelection(p);

        boolean nearStationary = pressPoint != null && p.distance(pressPoint) <= CLICK_SLOP;
        boolean click = selection.isEmpty() || nearStationary;
        if (NAV_DEBUG) {
            log.debug("[click] end on '" + valueText() + "' empty="
                    + selection.isEmpty() + " moved="
                    + (pressPoint == null ? "?" : (int) p.distance(pressPoint))
                    + (click ? " -> valueClicked" : " -> text SELECTION (no click)"));
        }
        pressPoint = null;
        if (click) {
            selectAll();
            valueClickedAt(p);
        }
    }

    /** Click dispatch is value-sensitive: subclasses such as LinkRow may decline a
     * click in the row's padding or field-label area. */
    protected void valueClickedAt(Point point) {
        if (openLinkedPartAt(point)) return;
        valueClicked(null);
    }

    /** Opens the independently linked text run under {@code point}. Subclasses whose
     * ordinary click owns navigation or disclosure call this first so hit-testing and
     * painting keep the same meaning. */
    protected final boolean openLinkedPartAt(Point point) {
        var host = RenderedInstanceHost.hostOf(this);
        var context = host == null ? null : host.renderedInstanceContext();
        return TextLinkNavigation.open(linkedPartAt(point), context,
                target -> context != null && context.focusTopLevel(target, this));
    }

    /**
     * A link's hover text is its destination, exactly as a browser shows it: the URL a
     * click at that point would open, and nothing over plain text. Usage help such as
     * "click to open" is not shown over a link (the hand cursor already says it).
     */
    @Override public String getToolTipText(MouseEvent event) {
        if (!hasLinkDestination()) return super.getToolTipText(event);
        return event == null ? null : hoverUrlAt(event.getPoint());
    }

    /** Registers hover without a fixed help text; {@link #getToolTipText(MouseEvent)}
     * answers per point. */
    protected final void showLinkDestinationOnHover() {
        setToolTipText(null);
        ToolTipManager.sharedInstance().registerComponent(this);
    }

    /** Whether some point of this row opens a URL. */
    protected boolean hasLinkDestination() {
        return linkedText != null && linkedText.hasLinks();
    }

    /** The URL a click at {@code point} opens, or null. Must agree with click dispatch. */
    protected String hoverUrlAt(Point point) {
        return TextLinkNavigation.destination(linkedPartAt(point));
    }

    /** Destinations painted inside this row, in reading order. */
    public List<String> linkedUrls() {
        return linkedText == null ? List.of() : linkedText.urls();
    }

    /** Package-visible seam for rendering tests: null over ordinary text/padding. */
    String linkedUrlAt(Point point) {
        var part = linkedPartAt(point);
        return part == null || part.url().isBlank() ? null : part.url();
    }

    private LinkedTextSequence.Part linkedPartAt(Point point) {
        if (linkedText == null || point == null) return null;
        FontMetrics metrics = getFontMetrics(valueFont());
        for (PaintLine line : computePaintLines(getWidth())) {
            if (point.y < line.top() || point.y > line.bottom()
                    || point.x < line.x()) continue;
            int local = characterAt(metrics, line.text(), point.x - line.x());
            if (local >= 0) {
                return linkedText.linkedPartAt(line.sourceStart() + local);
            }
        }
        return null;
    }

    private static int characterAt(FontMetrics metrics, String text, int x) {
        if (text == null || text.isEmpty() || x < 0
                || x > metrics.stringWidth(text)) return -1;
        for (int index = 0; index < text.length(); index++) {
            if (x < metrics.stringWidth(text.substring(0, index + 1))) return index;
        }
        return text.length() - 1;
    }

    boolean isPointOverValue(Point point) {
        if (point == null) return false;
        FontMetrics metrics = getFontMetrics(valueFont());
        for (PaintLine line : computePaintLines(getWidth())) {
            if (point.y >= line.top() && point.y <= line.bottom()
                    && point.x >= line.x()
                    && point.x <= line.x() + metrics.stringWidth(line.text())) {
                return true;
            }
        }
        return false;
    }

    static final boolean NAV_DEBUG = Boolean.getBoolean("quiz.nav.debug");

    private void selectAll() {
        List<PaintLine> lines = computePaintLines(getWidth());
        if (lines.isEmpty()) {
            return;
        }

        PaintLine last = lines.get(lines.size() - 1);
        selection.setAnchor(0, 0);
        selection.setFocus(last.lineIndex(), last.text().length());
        repaint();
    }

    public void showCopyPopup(Point p) {
        TextSelectionManager.activate(this);
        textMenu().show(this, p.x, p.y);
    }

    JPopupMenu textMenu() {
        JPopupMenu menu = new JPopupMenu();
        TextReader.addAction(menu, this, fieldName, fieldPath, linkedText == null ? valueText() : linkedText);

        String selectedText = selectedText();

        if (!selectedText.isBlank()) {
            JMenuItem copySelection = new JMenuItem("Copy selection");
            copySelection.addActionListener(e -> copyToClipboard(selectedText));
            menu.add(copySelection);
            menu.addSeparator();
        }

        JMenuItem copyRow = new JMenuItem("Copy row");
        copyRow.addActionListener(e -> copyToClipboard(fullText()));

        JMenuItem copyValue = new JMenuItem("Copy value");
        copyValue.addActionListener(e -> copyToClipboard(valueText()));

        menu.add(copyRow);
        menu.add(copyValue);

        if (!fieldName.isBlank()) {
            JMenuItem copyField = new JMenuItem("Copy field name");
            copyField.addActionListener(e -> copyToClipboard(fieldName));

            JMenuItem copyPath = new JMenuItem("Copy field path");
            copyPath.addActionListener(e -> copyToClipboard(pathText()));

            menu.addSeparator();
            menu.add(copyField);
            menu.add(copyPath);
        }

        addExtraCopyMenuItems(menu);
        return menu;
    }

    private String selectedText() {
        if (selection.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();

        for (PaintLine line : computePaintLines(getWidth())) {
            if (!selection.intersectsLine(line.lineIndex())) {
                continue;
            }

            int start = clamp(selection.selectedStartForLine(line.lineIndex()),
                              0, line.text().length());
            int end = clamp(selection.selectedEndForLine(line.lineIndex(),
                                                         line.text().length()),
                            0, line.text().length());

            if (end < start) {
                int t = start;
                start = end;
                end = t;
            }

            if (sb.length() > 0) {
                sb.append('\n');
            }

            sb.append(line.text(), start, end);
        }

        return sb.toString();
    }

    private String fullText() {
        String value = valueText();
        return fieldName.isBlank() ? value : fieldName + ": " + value;
    }

    private String valueText() {
        return String.join("\n", lines);
    }

    private String pathText() {
        return fieldPath.dotted();
    }

    private List<String> wrappedLines(FontMetrics fm, int valueWidth) {
        List<String> out = new ArrayList<>();

        for (String line : lines) {
            wrapOneLine(line, fm, valueWidth, out);
        }

        return out.isEmpty() ? List.of("") : out;
    }

    private void wrapOneLine(String line,
                             FontMetrics fm,
                             int maxWidth,
                             List<String> out) {
        if (line == null || line.isBlank()) {
            out.add("");
            return;
        }

        // Keep each painted line an exact substring of its source. Link offsets
        // must still identify the same characters when a passage has repeated whitespace.
        var words = WORD.matcher(line);
        int start = -1;
        int end = 0;
        while (words.find()) {
            String word = words.group();
            if (fm.stringWidth(word) > maxWidth) {
                if (start >= 0) out.add(line.substring(start, end));
                start = -1;
                breakLongWord(word, fm, maxWidth, out);
                continue;
            }
            if (start >= 0 && fm.stringWidth(line.substring(start, words.end())) > maxWidth) {
                out.add(line.substring(start, end));
                start = -1;
            }
            if (start < 0) start = words.start();
            end = words.end();
        }
        if (start >= 0) out.add(line.substring(start, end));
    }

    private static final java.util.regex.Pattern WORD = java.util.regex.Pattern.compile("\\S+");

    private static void breakLongWord(String word, FontMetrics fm,
                                      int maxWidth, List<String> out) {
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (chunk.length() > 0 && fm.stringWidth(chunk.toString() + c) > maxWidth) {
                out.add(chunk.toString());
                chunk.setLength(0);
            }
            chunk.append(c);
        }
        if (chunk.length() > 0) {
            out.add(chunk.toString());
        }
    }

    public void setHighlightTokens(List<String> tokens) {
        highlightTokens = tokens == null ? List.of() : new ArrayList<>(tokens);
        repaint();
    }

    /** Whether this renderer currently owns the requested text highlight. */
    public boolean isHighlighting(List<String> tokens) {
        return highlightTokens.equals(tokens == null ? List.of() : tokens);
    }

    public void clearHighlight() {
        highlightTokens = List.of();
        clearSelectedSearchOccurrence();
    }

    /** Clears only the per-navigation marker; query-wide text highlighting stays. */
    public void clearSelectedSearchOccurrence() {
        selectedSearchSourceLine = -1;
        repaint();
    }

    /** Selects the Nth matching source value in this possibly multi-value row. */
    public boolean selectMatchingOccurrence(
            List<String> tokens, boolean exact, int occurrence) {
        int found = 0;
        for (int sourceLine = 0; sourceLine < lines.size(); sourceLine++) {
            if (!sourceLineMatches(lines.get(sourceLine), tokens, exact)) continue;
            if (found++ != occurrence) continue;
            selectedSearchSourceLine = sourceLine;
            repaint();
            return true;
        }
        selectedSearchSourceLine = -1;
        repaint();
        return false;
    }

    public String selectedOccurrenceValue() {
        return selectedSearchSourceLine < 0 || selectedSearchSourceLine >= lines.size()
                ? null : lines.get(selectedSearchSourceLine);
    }

    public Rectangle selectedOccurrenceBounds() {
        if (selectedSearchSourceLine < 0) return null;
        Rectangle bounds = null;
        for (PaintLine line : computePaintLines(getWidth())) {
            if (line.sourceLineIndex() != selectedSearchSourceLine) continue;
            Rectangle part = new Rectangle(
                    PAD_X - 2, line.top() - 1,
                    Math.max(1, getWidth() - 2 * PAD_X + 4),
                    line.bottom() - line.top() + 2);
            bounds = bounds == null ? part : bounds.union(part);
        }
        return bounds;
    }

    private static boolean sourceLineMatches(
            String line, List<String> tokens, boolean exact) {
        if (line == null || tokens == null || tokens.isEmpty()) return false;
        String sourceText = line.startsWith("• ") ? line.substring(2) : line;
        String rendered = sourceText.toLowerCase().trim();
        List<String> wanted = tokens.stream()
                .map(value -> value == null ? "" : value.toLowerCase().trim())
                .filter(value -> !value.isBlank()).toList();
        if (wanted.isEmpty()) return false;
        if (exact) return rendered.equals(String.join(" ", wanted));
        return wanted.stream().allMatch(rendered::contains);
    }

    private Font fieldFont() {
        Font base = UIManager.getFont("Label.font");
        if (base == null) {
            base = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        }
        return base.deriveFont(Font.BOLD);
    }

    private Font valueFont() {
        Font base = UIManager.getFont("Label.font");
        if (base == null) {
            base = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        }
        return base;
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics fmField = getFontMetrics(fieldFont());
        FontMetrics fmValue = getFontMetrics(valueFont());

        String prefix = fieldName.isEmpty() ? "" : fieldName + ":";
        int prefixWidth = fmField.stringWidth(prefix);
        int lead = leadingGlyphWidth();

        int longest = 0;
        for (String line : lines) {
            longest = Math.max(longest, fmValue.stringWidth(line));
        }

        int naturalWidth = PAD_X
                + lead
                + prefixWidth
                + (prefix.isEmpty() ? 0 : GAP)
                + longest
                + PAD_X;

        int prefWidth = Math.max(160, Math.min(MAX_PREF_WIDTH, naturalWidth));

        int layoutWidth = getWidth() > 0 ? getWidth() : prefWidth;
        int valueWidth = Math.max(
                80,
                layoutWidth - PAD_X - lead - prefixWidth - GAP - PAD_X);

        List<String> wrapped = wrappedLines(fmValue, valueWidth);
        int height = PAD_Y * 2 + wrapped.size() * fmValue.getHeight();

        return new Dimension(prefWidth, height);
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        boolean widthChanged = width != getWidth();
        super.setBounds(x, y, width, height);

        if (widthChanged) {
            cachedWidth = -1;
            cachedPaintLines = new ArrayList<>();
            revalidate();
        }
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(80, getPreferredSize().height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);

        Graphics2D g2 = (Graphics2D) g.create();

        try {
            Font fieldFont = fieldFont();
            Font valueFont = valueFont();

            FontMetrics fmField = g2.getFontMetrics(fieldFont);
            FontMetrics fmValue = g2.getFontMetrics(valueFont);

            String prefix = fieldName.isEmpty() ? "" : fieldName + ":";

            int lead = leadingGlyphWidth();
            int firstBaseline = PAD_Y + fmValue.getAscent();

            if (lead > 0) {
                paintLeadingGlyph(g2, PAD_X, firstBaseline, fmValue.getAscent());
            }

            int x = PAD_X + lead;

            if (!prefix.isEmpty()) {
                g2.setFont(fieldFont);
                g2.setColor(getForeground());
                g2.drawString(prefix, x, firstBaseline);
            }

            g2.setFont(valueFont);

            List<PaintLine> paintLines = computePaintLines(getWidth());
            for (PaintLine line : paintLines) {
                paintTextLine(g2, line, fmValue);
            }
            InstancePaint.paintCurrentSearchOccurrence(
                    g2, selectedOccurrencePaintBounds(paintLines, fmValue));
        } finally {
            g2.dispose();
        }
    }

    private Rectangle selectedOccurrencePaintBounds(
            List<PaintLine> paintLines, FontMetrics metrics) {
        if (selectedSearchSourceLine < 0) return null;
        Rectangle bounds = null;
        for (PaintLine line : paintLines) {
            if (line.sourceLineIndex() != selectedSearchSourceLine) continue;
            Rectangle part = new Rectangle(
                    line.x() - 2, line.top() - 1,
                    metrics.stringWidth(line.text()) + 4,
                    line.bottom() - line.top() + 2);
            bounds = bounds == null ? part : bounds.union(part);
        }
        return bounds;
    }

    private List<PaintLine> computePaintLines(int width) {
        if (width == cachedWidth && !cachedPaintLines.isEmpty()) {
            return cachedPaintLines;
        }

        FontMetrics fmField = getFontMetrics(fieldFont());
        FontMetrics fmValue = getFontMetrics(valueFont());

        String prefix = fieldName.isEmpty() ? "" : fieldName + ":";
        int prefixWidth = fmField.stringWidth(prefix);
        int valueX = PAD_X + leadingGlyphWidth()
                + (prefix.isEmpty() ? 0 : prefixWidth + GAP);
        int valueWidth = Math.max(80, width - valueX - PAD_X);

        List<PaintLine> out = new ArrayList<>();

        int y = PAD_Y + fmValue.getAscent();
        int paintLine = 0;
        int globalSourceStart = 0;
        List<String> sourceLines = lines.isEmpty() ? List.of("") : lines;
        for (int sourceLine = 0; sourceLine < sourceLines.size(); sourceLine++) {
            String sourceText = sourceLines.get(sourceLine);
            List<String> wrapped = new ArrayList<>();
            wrapOneLine(sourceText, fmValue, valueWidth, wrapped);
            if (wrapped.isEmpty()) wrapped.add("");
            int sourceCursor = 0;
            for (String line : wrapped) {
                int found = sourceText.indexOf(line, sourceCursor);
                if (found < 0) found = sourceCursor;
                out.add(new PaintLine(line, valueX, y,
                                      y - fmValue.getAscent(),
                                      y + fmValue.getDescent(),
                                      paintLine++, sourceLine,
                                      globalSourceStart + found));
                sourceCursor = Math.min(sourceText.length(), found + line.length());
                y += fmValue.getHeight();
            }
            globalSourceStart += sourceText.length() + 1;
        }

        cachedWidth = width;
        cachedPaintLines = out;
        return out;
    }

    private void paintTextLine(Graphics2D g2, PaintLine line, FontMetrics fm) {
        String text = line.text();
        if (text == null || text.isEmpty()) {
            return;
        }

        boolean[] searchMark = searchMarks(text);

        int selectedStart = selection.selectedStartForLine(line.lineIndex());
        int selectedEnd = selection.selectedEndForLine(line.lineIndex(), text.length());

        selectedStart = selectedStart < 0
                ? -1
                : clamp(selectedStart, 0, text.length());
        selectedEnd = selectedEnd < 0
                ? -1
                : clamp(selectedEnd, 0, text.length());

        int pos = 0;

        while (pos < text.length()) {
            int start = pos;
            boolean highlighted = searchMark[pos];
            boolean selected = selectedStart >= 0
                    && selectedEnd >= 0
                    && pos >= selectedStart
                    && pos < selectedEnd;
            LinkedTextSequence.Part linked = linkedText == null ? null
                    : linkedText.linkedPartAt(line.sourceStart() + pos);

            while (pos < text.length()
                    && searchMark[pos] == highlighted
                    && ((selectedStart >= 0
                    && selectedEnd >= 0
                    && pos >= selectedStart
                    && pos < selectedEnd) == selected)
                    && java.util.Objects.equals(linked,
                            linkedText == null ? null
                                    : linkedText.linkedPartAt(
                                            line.sourceStart() + pos))) {
                pos++;
            }

            String part = text.substring(start, pos);
            int partX = line.x() + fm.stringWidth(text.substring(0, start));
            int partW = fm.stringWidth(part);

            if (selected) {
                g2.setColor(SELECTION_BACKGROUND);
                g2.fillRect(partX,
                            line.baseline() - fm.getAscent(),
                            partW,
                            fm.getHeight());
                g2.setColor(SELECTION_FOREGROUND);
            } else {
                if (highlighted) {
                    g2.setColor(SEARCH_HIGHLIGHT);
                    g2.fillRect(partX,
                                line.baseline() - fm.getAscent(),
                                partW,
                                fm.getHeight());
                }
                g2.setColor(linked == null ? valueColor() : LinkRow.LINK_COLOR);
            }

            g2.drawString(part, partX, line.baseline());

            if (!selected && (underlineValue() || linked != null)) {
                int underY = line.baseline() + 1;
                g2.fillRect(partX, underY, partW, underlineThickness());
            }
        }
    }

    private boolean[] searchMarks(String text) {
        boolean[] mark = new boolean[text.length()];
        String lower = text.toLowerCase();

        // Highlight only in text that itself contains ALL the query tokens — so a
        // token doesn't light up in an unrelated row (searching "qualifier lo" must
        // NOT mark "qualifier" in a "qualifier value" row that lacks "lo"). This
        // matches the token-AND search semantics, at the row level.
        for (String token : highlightTokens) {
            if (token != null && !token.isBlank()
                    && !lower.contains(token.toLowerCase())) {
                return mark;   // a required token is absent here → highlight nothing
            }
        }

        for (String token : highlightTokens) {
            if (token == null || token.isBlank()) {
                continue;
            }

            String tok = token.toLowerCase();
            int idx = 0;

            while ((idx = lower.indexOf(tok, idx)) >= 0) {
                for (int i = idx;
                     i < idx + tok.length() && i < mark.length;
                     i++) {
                    mark[i] = true;
                }

                idx += Math.max(1, tok.length());
            }
        }

        return mark;
    }

    private TextPosition positionAt(Point p, List<PaintLine> paintLines) {
        if (paintLines.isEmpty()) {
            return new TextPosition(0, 0);
        }

        PaintLine best = paintLines.get(0);

        for (PaintLine line : paintLines) {
            if (p.y >= line.top() && p.y <= line.bottom()) {
                best = line;
                break;
            }

            if (Math.abs(p.y - line.baseline())
                    < Math.abs(p.y - best.baseline())) {
                best = line;
            }
        }

        return new TextPosition(best.lineIndex(),
                                offsetForX(best.text(), p.x, best.x()));
    }

    private int offsetForX(String text, int mouseX, int textX) {
        FontMetrics fm = getFontMetrics(valueFont());

        if (mouseX <= textX) {
            return 0;
        }

        for (int i = 0; i < text.length(); i++) {
            int mid = textX
                    + fm.stringWidth(text.substring(0, i))
                    + fm.charWidth(text.charAt(i)) / 2;

            if (mouseX < mid) {
                return i;
            }
        }

        return text.length();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    @Override
    public void clearSelectionFromManager() {
        selection.clear();
        repaint();
    }

    @Override
    public boolean hasActiveSelection() {
        return !selection.isEmpty();
    }
}
