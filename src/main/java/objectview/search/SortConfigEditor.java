package objectview.search;

import objectview.Viewable;
import objectview.viewconfig.FieldTableContributor;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;

/** Search's reorderable field picker for configuring a sort. */
public final class SortConfigEditor extends ViewConfigEditor {
    public SortConfigEditor(ViewConfig config, Viewable sample, boolean inheritsRecursion) {
        super(config.copy(), true, sample, FieldTableContributor.REORDERABLE);
        setHideMedia(true);
        setInheritsRecursion(inheritsRecursion);
        setConnectedFieldSelection(true);
    }
}
