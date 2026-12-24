package objectview.viewconfig;

import objectview.Viewable;

import java.util.*;
import java.util.function.Consumer;

public class ViewConfig {
    public static final boolean SHOW_EMPTY_FIELDS_BY_DEFAULT = false;

    // Explicitly configured fields. These are shown regardless of minor/non-minor.
    private final Map<String, ViewConfig> fields = new LinkedHashMap<>();
    // Editor memory for fields hidden by a parent gate. Rendering deliberately ignores
    // these; reopening/rebuilding an editor can restore the exact child choices.
    private final Map<String, ViewConfig> rememberedFields = new LinkedHashMap<>();
    private Class<? extends Viewable> cls;

    // Means: include all non-minor fields by default.
    private boolean allFields = true;

    // Means: include all @Minor fields by default too.
    private boolean allMinorFields = false;
    // Editor-only gate state. Null means migrate from the legacy allMinorFields /
    // explicit-field representation; rendering uses only the effective fields above.
    private Boolean minorFieldsVisible;

    private boolean addListener = true;
    private boolean thumb = false;
    // Render images with their answer text blurred out (quiz query panels).
    private boolean blurImages = false;
    private AnswerType answerType = AnswerType.AUTO;
    // A view's root cards start folded to their caption (#407): the reader's choice,
    // made on the search bar. Presentation only — it changes no field selection. Null
    // until the view that shows this config fills in its own default where the config
    // enters it; every reader after that sees an explicit value.
    private Boolean rootsFolded;
    // Whether selected blank values and zero-member collections are painted. This is
    // one view-wide presentation choice like rootsFolded; null uses the default.
    // The setter carries it into every nested projection so a
    // nested Card, table cell and web walk receive the same answer.
    private Boolean emptyFieldsVisible;
    // A transient presentation choice; never changes the value or the selected paths.
    private Boolean instanceTextLinksVisible;
    // A field selection (quiz key / finite field picker) follows only the paths the
    // user ticked. A View, search or sort config instead inherits recursive fields.
    // This belongs to the config: a renderer cannot infer the distinction from an
    // otherwise identical literal field tree.
    private boolean finitePaths;
    // An automatic default can reuse the nearest ancestor projection of the same type
    // (#368). The back-edge is kept out of the field map, so a walk over the ticks never
    // loops. A manual child config always wins and can continue to any finite depth;
    // a finite field selection records that different meaning explicitly above.
    private ViewConfig inheritedFrom;

    /** Direct fields assigned to one tab. The first configured tab opens by default. */
    public record Tab(String name, List<String> fields) {
        public Tab {
            name = Objects.requireNonNull(name).strip();
            if (name.isEmpty()) throw new IllegalArgumentException("Enter a tab name.");
            fields = fields == null ? List.of() : List.copyOf(fields);
        }

        @Override public String toString() { return name; }
    }

    private List<Tab> fieldTabs = List.of();

    public List<Tab> fieldTabs() { return fieldTabs; }

    /** Arranges the fields the renderer will actually show. */
    public List<Tab> visibleFieldTabs(List<String> visibleFields) {
        if (fieldTabs.isEmpty()) return List.of();
        var unassigned = new LinkedHashSet<>(visibleFields);
        var visible = new ArrayList<Tab>();
        for (var tab : fieldTabs) {
            var fields = tab.fields().stream().filter(unassigned::remove).toList();
            if (!fields.isEmpty()) visible.add(new Tab(tab.name(), fields));
        }
        if (!unassigned.isEmpty()) {
            String name = "Other fields";
            var names = visible.stream().map(Tab::name).toList();
            while (names.contains(name)) name += "…";
            visible.add(new Tab(name, List.copyOf(unassigned)));
        }
        return List.copyOf(visible);
    }

    /** Tabs arrange selected fields. Unticked fields remain hidden. */
    public ViewConfig fieldTabs(List<Tab> tabs) {
        var names = new HashSet<String>();
        var assigned = new HashSet<String>();
        var copy = tabs == null ? List.<Tab>of() : List.copyOf(tabs);
        for (var tab : copy) {
            if (!names.add(tab.name())) throw new IllegalArgumentException("Duplicate tab " + tab.name());
            for (String field : tab.fields()) {
                if (!assigned.add(field)) throw new IllegalArgumentException(field + " is assigned to more than one tab.");
            }
        }
        fieldTabs = copy;
        return this;
    }


    public static ViewConfig of(Class<? extends Viewable> cls) {
        ViewConfig c = new ViewConfig();
        c.cls = cls;
        c.allFields = true;
        return c;
    }

    /** The full default as shorthand, minor fields included. It is
     * rewritten into ticks where it enters ({@code ViewConfigDesugar}). */
    public static ViewConfig allWithMinorFields(Class<? extends Viewable> cls) {
        return of(cls).setAllMinorFields(true);
    }

    public static ViewConfig leaf() {
        ViewConfig cfg = new ViewConfig();
        cfg.setAllFields(false);
        cfg.setAllMinorFields(false);
        return cfg;
    }

    /** The config of a field that inherits {@code ancestor}'s: no ticks of its own. */
    public static ViewConfig inheriting(ViewConfig ancestor) {
        if (ancestor == null) throw new IllegalArgumentException("ancestor must not be null");
        ViewConfig cfg = leaf();
        cfg.inheritedFrom = ancestor;
        return cfg;
    }

    /** The ancestor config this field inherits, or null when it has its own. */
    public ViewConfig inheritedFrom() {
        return inheritedFrom;
    }

    /** The config this field's value renders under: the inherited one, else its own. */
    public ViewConfig effective() {
        return inheritedFrom == null ? this : inheritedFrom;
    }

    public ViewConfig copy() {
        return copy(new IdentityHashMap<>());
    }

    /** A deep copy whose inherited back-edges point at the copied ancestors. */
    private ViewConfig copy(Map<ViewConfig, ViewConfig> copies) {
        ViewConfig c = new ViewConfig();
        copies.put(this, c);

        c.cls = this.cls;
        c.allFields = this.allFields;
        c.allMinorFields = this.allMinorFields;
        c.minorFieldsVisible = this.minorFieldsVisible;
        c.addListener = this.addListener;
        c.copyPresentationFrom(this);
        c.finitePaths = this.finitePaths;

        c.inheritedFrom = inheritedFrom == null ? null
                : copies.getOrDefault(inheritedFrom, inheritedFrom);

        for (Map.Entry<String, ViewConfig> e : fields.entrySet()) {
            c.addField(e.getKey(), e.getValue().copy(copies));
        }
        for (Map.Entry<String, ViewConfig> e : rememberedFields.entrySet()) {
            c.rememberField(e.getKey(), e.getValue().copy(copies));
        }

        return c;
    }

    /** Adds explicitly selected fields from a subtype configuration while retaining
     * this configuration's base-field choices and display flags. */
    public ViewConfig withAdditionalFields(ViewConfig additional) {
        Map<ViewConfig, ViewConfig> copies = new IdentityHashMap<>();
        ViewConfig merged = copy(copies);
        if (additional == null) return merged;
        copies.put(additional, merged);
        for (Map.Entry<String, ViewConfig> entry : additional.fields.entrySet()) {
            merged.addField(entry.getKey(), entry.getValue().copy(copies));
        }
        return merged;
    }

    public boolean hasField(String name) {
        return getFieldConfig(name) != null;
    }

    public ViewConfig getFieldConfig(String name) {
        return name == null ? null : fields.get(name);
    }

    public void addField(String name, ViewConfig config) {
        inheritViewSettings(config);
        fields.put(name, config);
    }

    public Map<String, ViewConfig> getFields() {
        return fields;
    }

    public ViewConfig getRememberedFieldConfig(String name) {
        return name == null ? null : rememberedFields.get(name);
    }

    public void rememberField(String name, ViewConfig config) {
        if (name != null && config != null) {
            inheritViewSettings(config);
            rememberedFields.put(name, config);
        }
    }

    public Map<String, ViewConfig> getRememberedFields() {
        return rememberedFields;
    }

    public boolean isAllFields() {
        return allFields;
    }

    public void setAllFields(boolean v) {
        allFields = v;
    }

    public boolean isAllMinorFields() {
        return allMinorFields;
    }

    public ViewConfig setAllMinorFields(boolean allMinorFields) {
        this.allMinorFields = allMinorFields;
        return this;
    }

    public Boolean minorFieldsVisible() {
        return minorFieldsVisible;
    }

    public ViewConfig minorFieldsVisible(Boolean visible) {
        minorFieldsVisible = visible;
        return this;
    }

    public Class<? extends Viewable> getCls() {
        return cls;
    }

    public ViewConfig setCls(Class<? extends Viewable> c) {
        cls = c;
        return this;
    }

    public boolean isAddListener() {
        return addListener;
    }

    public ViewConfig setAddListener(boolean v) {
        addListener = v;
        return this;
    }

    public boolean isThumb() {
        return thumb;
    }

    public ViewConfig setThumb(boolean v) {
        thumb = v;
        return this;
    }

    public boolean isBlurImages() {
        return blurImages;
    }

    public ViewConfig setBlurImages(boolean v) {
        blurImages = v;
        return this;
    }

    /** Whether the view's root cards start as captions only; null while the view has
     *  not yet given it its default (#407). */
    public Boolean rootsFolded() {
        return rootsFolded;
    }

    public ViewConfig rootsFolded(Boolean folded) {
        rootsFolded = folded;
        return this;
    }

    /** Stored presentation choice, or null to use the default. */
    public Boolean emptyFieldsVisible() {
        return emptyFieldsVisible;
    }

    public boolean showsEmptyFields() {
        return emptyFieldsVisible == null ? SHOW_EMPTY_FIELDS_BY_DEFAULT : emptyFieldsVisible;
    }

    public ViewConfig emptyFieldsVisible(Boolean visible) {
        propagateViewSetting(config -> config.emptyFieldsVisible = visible,
                Collections.newSetFromMap(new IdentityHashMap<>()));
        return this;
    }

    public boolean showsInstanceTextLinks() {
        return !Boolean.FALSE.equals(instanceTextLinksVisible);
    }

    public ViewConfig instanceTextLinksVisible(Boolean visible) {
        propagateViewSetting(config -> config.instanceTextLinksVisible = visible,
                Collections.newSetFromMap(new IdentityHashMap<>()));
        return this;
    }

    private void inheritViewSettings(ViewConfig child) {
        if (child == null) return;
        if (emptyFieldsVisible != null) child.emptyFieldsVisible(emptyFieldsVisible);
        if (instanceTextLinksVisible != null) {
            child.instanceTextLinksVisible(instanceTextLinksVisible);
        }
    }

    private void propagateViewSetting(Consumer<ViewConfig> setting, Set<ViewConfig> seen) {
        if (!seen.add(this)) return;
        setting.accept(this);
        for (ViewConfig child : fields.values()) {
            if (child != null) child.propagateViewSetting(setting, seen);
        }
        for (ViewConfig child : rememberedFields.values()) {
            if (child != null) child.propagateViewSetting(setting, seen);
        }
    }

    /**
     * Takes {@code source}'s presentation settings — how this config is shown, never what
     * it selects. Every path that rebuilds a config from another (a copy, the literal
     * form, the editor's result) carries them through this one method, so a new setting
     * cannot be dropped by the one copy that forgot it.
     */
    public ViewConfig copyPresentationFrom(ViewConfig source) {
        if (source == null) return this;
        addListener = source.addListener;
        thumb = source.thumb;
        blurImages = source.blurImages;
        answerType = source.answerType;
        rootsFolded = source.rootsFolded;
        fieldTabs = source.fieldTabs;
        emptyFieldsVisible(source.emptyFieldsVisible);
        instanceTextLinksVisible(source.instanceTextLinksVisible);
        return this;
    }

    public AnswerType getAnswerType() {
        return answerType;
    }

    public void setAnswerType(AnswerType t) {
        answerType = t;
    }

    /** Whether recursive object fields stop at the explicitly stored child paths. */
    public boolean isFinitePaths() {
        return finitePaths;
    }

    /** Marks this level as a finite field selection rather than a recursive View. */
    public ViewConfig setFinitePaths(boolean finite) {
        finitePaths = finite;
        return this;
    }

    @Override
    public String toString() {
        return "Config{" + "cls=" + (cls == null ? "?" : cls.getSimpleName()) +
                ", allFields=" + allFields + ", allMinorFields=" + allMinorFields +
                ", addListener=" + addListener + ", thumb=" + thumb + ", type=" +
                answerType + ", showEmpty=" + showsEmptyFields()
                + ", fields=" + fields.keySet()
                + (finitePaths ? ", finitePaths" : "")
                + (inheritedFrom == null ? "" : ", inherited") + '}';
    }

    public enum AnswerType {
        AUTO, TEXT, NUMBER, BOOLEAN, MULTIPLE_CHOICE, IMAGE
    }
}
