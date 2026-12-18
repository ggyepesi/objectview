package objectview.demo;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
import objectview.annotations.Inline;
import objectview.annotations.Label;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.plan.TypeShape;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** An offline example of navigable map keys with a detail record beside each key. */
public final class TypedMapDemo {
    private TypedMapDemo() {}

    private static final class Country extends ViewableAdapter {
        @DisplayField private final String name;
        @Inline(opensWithOwner = true) @Label("Capitals")
        private final Map<Settlement, CapitalDetails> capitals = new LinkedHashMap<>();

        private Country(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class Settlement extends ViewableAdapter {
        @DisplayField private final String name;
        @Inline(opensWithOwner = true) @Label("Capital of")
        private final Map<Country, CapitalDetails> capitalOfCountries = new LinkedHashMap<>();

        private Settlement(String name) { this.name = name; }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private static final class CapitalDetails extends ViewableAdapter {
        @Hidden private final String id;
        @Label("Branch") private final String branch;

        private CapitalDetails(String id, String branch) {
            this.id = id;
            this.branch = branch;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return "Capital details"; }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            var frame = new JFrame("ObjectView demo — capitals as typed maps");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setContentPane(createView());
            frame.setSize(900, 600);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }

    static MultiView createView() {
        var southAfrica = new Country("South Africa");
        var hungary = new Country("Hungary");
        var pretoria = new Settlement("Pretoria");
        var bloemfontein = new Settlement("Bloemfontein");
        var capeTown = new Settlement("Cape Town");
        var budapest = new Settlement("Budapest");
        linkCapital(southAfrica, pretoria, "Executive");
        linkCapital(southAfrica, bloemfontein, "Judicial");
        linkCapital(southAfrica, capeTown, "Legislative");
        linkCapital(hungary, budapest, null);

        // Declare the key type in each map's schema. The map's value type and
        // other fields come from the Java declarations as usual.
        List<FieldRef> detailFields = TypeShape.ofClass(CapitalDetails.class).fields();
        Map<String, FieldSchema> schemas = Map.of(
                "Country", mapSchema(Country.class, "capitals", Settlement.class),
                "Settlement", mapSchema(Settlement.class, "capitalOfCountries", Country.class),
                "CapitalDetails", () -> detailFields);

        var view = new MultiView();
        view.context().setSchemas(schemas::get);
        view.sectionsPerTab(1);
        view.addSection("Countries", Country.class, List.of(southAfrica, hungary), southAfrica, Set.of(),
                TypeShape.fieldTypes(TypeShape.ofType("Country", schemas::get)));
        view.addSection("Settlements", Settlement.class, List.of(pretoria, bloemfontein, capeTown, budapest),
                pretoria, Set.of(), TypeShape.fieldTypes(TypeShape.ofType("Settlement", schemas::get)));
        view.build(1);
        return view;
    }

    private static void linkCapital(Country country, Settlement settlement, String branch) {
        var details = new CapitalDetails(country.name + "/" + settlement.name, branch);
        country.capitals.put(settlement, details);
        settlement.capitalOfCountries.put(country, details);
    }

    private static FieldSchema mapSchema(Class<? extends Viewable> owner, String fieldName,
                                         Class<? extends Viewable> keyType) {
        List<FieldRef> fields = TypeShape.ofClass(owner).fields().stream()
                .map(field -> field.name().equals(fieldName)
                        ? FieldRef.withMapKeyType(field, keyType.getSimpleName()) : field)
                .toList();
        return () -> fields;
    }
}
