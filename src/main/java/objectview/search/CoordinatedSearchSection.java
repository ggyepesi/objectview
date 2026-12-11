package objectview.search;

import java.util.function.Consumer;

/** A composite section with a search engine that follows its active view. */
public interface CoordinatedSearchSection {
    void coordinateSearch(String sectionName, Consumer<SearchPanel> changed);
}
