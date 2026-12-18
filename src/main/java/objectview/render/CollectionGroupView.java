package objectview.render;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.field.TypedMapEntries;
import objectview.group.MultiRootGroup;
import objectview.plan.RenderExecutor;
import objectview.search.SearchPanel;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Opens just the selected field as a temporary group of its existing values. */
final class CollectionGroupView {
    private CollectionGroupView() { }

    static GroupView create(Viewable owner, RenderExecutor.Decision field, RenderContext context) {
        var descriptor = field.field().field();
        String title = owner.getDisplayName() + "." + descriptor.label();
        if (field.value() instanceof Map<?, ?> map) {
            var snapshot = RenderSnapshot.map(map);
            boolean typed = !descriptor.mapKeyType().isBlank();
            List<? extends Viewable> entries = typed ? TypedMapEntries.entries(snapshot, descriptor, context::fieldSchema)
                    : snapshot.entrySet().stream().map(entry -> new MapMember(entry.getKey(), entry.getValue())).toList();
            var viewConfig = typed ? new SearchPanel.ConfigState(null, null, field.field().child()) : null;
            return GroupView.collection(MultiRootGroup.members(title, entries),
                    context.collectionWindowContext(), descriptor, RenderingMode.TABLE, viewConfig);
        }

        var members = RenderExecutor.members(field.value()).stream()
                .filter(Objects::nonNull)
                .map(value -> value instanceof Viewable member ? member : new ValueMember(value)).toList();
        return GroupView.collection(MultiRootGroup.members(title, members),
                context.collectionWindowContext(), descriptor, RenderingMode.CARD, null);
    }

    private static class ValueMember extends ViewableAdapter {
        private final Object value;

        ValueMember(Object value) { this.value = value; }

        @Override public String getIdentifier() { return ""; }
        @Override public String getDisplayName() { return ""; }
    }

    private static final class MapMember extends ValueMember {
        @DisplayField private final Object key;

        MapMember(Object key, Object value) {
            super(value);
            this.key = key;
        }

        @Override public String getDisplayName() { return String.valueOf(key); }
    }
}
