package dk.kb.datahandler.preservica;

import dk.kb.datahandler.preservica.PreservicaApiClient.Hit;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Pages through search hits in {@code xip.updated} order using key-based paging: each page is searched with
 * {@code xip.updated >= lastKey} and start 0, so offsets never grow. An object that changes during the run gets a
 * later {@code xip.updated}, so it moves ahead of the paging and is returned again in its new state.
 * <p>
 * Several objects can share a {@code xip.updated} value, so each page starts with the hits at the boundary key that
 * the previous page ended with. They are returned again, which is harmless as storing a record is an upsert, and
 * counted in {@link #getDuplicates()}. A full page with a single {@code xip.updated} value cannot be paged past and
 * fails the harvest.
 * <p>
 * Not thread safe.
 */
public class PreservicaSearchPager {
    /**
     * A search for the first {@code max} hits with {@code xip.updated >= from} (all hits if {@code from} is null),
     * sorted ascending on {@code xip.updated}, as {@link PreservicaApiClient#search} does.
     */
    @FunctionalInterface
    public interface Search {
        /**
         * Search for the first hits from {@code from}.
         *
         * @param from inclusive lower bound for {@code xip.updated}, or null for no lower bound.
         * @param max  the maximum number of hits to return.
         * @return the hits, sorted ascending on {@code xip.updated}, and the total number of matching objects.
         */
        PreservicaApiClient.SearchResult search(OffsetDateTime from, int max);
    }

    private final Search search;
    private final int pageSize;
    // Inclusive xip.updated the next search starts from: the last xip.updated of the previous page
    private OffsetDateTime fromUpdated;
    // Number of hits at fromUpdated that have already been returned
    private int returnedAtFromUpdated = 0;
    private long duplicates = 0;
    private boolean done = false;
    private long totalHits = -1;

    /**
     * Create a pager. No search is made until the first {@link #next()}.
     *
     * @param search   the search to page through.
     * @param pageSize the number of hits per search. Must be larger than the number of objects that share one
     *                 {@code xip.updated}.
     * @param from     inclusive {@code xip.updated} to start from, or null to start from the beginning.
     * @throws IllegalArgumentException if {@code pageSize} is less than 2.
     */
    public PreservicaSearchPager(Search search, int pageSize, OffsetDateTime from) {
        if (pageSize < 2) {
            throw new IllegalArgumentException("pageSize must be at least 2, was " + pageSize);
        }
        this.search = search;
        this.pageSize = pageSize;
        this.fromUpdated = from;
    }

    /**
     * Search the next page. It starts with the hits at the previous page's last {@code xip.updated}, so those are
     * returned again.
     *
     * @return the next hits in {@code xip.updated} order. Empty when all hits have been returned.
     * @throws IllegalStateException if a full page has a single {@code xip.updated}, which paging cannot step past.
     */
    public List<Hit> next() {
        if (done) {
            return List.of();
        }
        PreservicaApiClient.SearchResult result = search.search(fromUpdated, pageSize);
        if (totalHits < 0) {
            totalHits = result.totalHits();
        }
        List<Hit> hits = result.hits();
        done = hits.size() < pageSize;
        if (hits.isEmpty()) {
            return hits;
        }

        OffsetDateTime last = hits.get(hits.size() - 1).updated();
        if (!done && hits.get(0).updated().isEqual(last)) {
            throw new IllegalStateException("A full page of " + pageSize + " hits all have xip.updated " + last +
                                            ", which key-based paging cannot step past. " +
                                            "Increase preservicaSearch.pageSize");
        }
        // fromUpdated is still the start of this search, so hits at it were partly returned by the previous page
        duplicates += Math.min(returnedAtFromUpdated, countUpdatedAt(hits, fromUpdated));
        fromUpdated = last;
        returnedAtFromUpdated = countUpdatedAt(hits, last);
        return hits;
    }

    /**
     * The expected size of the run.
     *
     * @return the number of hits reported by the first search. Objects that change during the run are returned
     *         again, so it is an estimate. -1 before the first call to {@link #next()}.
     */
    public long getTotalHits() {
        return totalHits;
    }

    /**
     * Number of boundary hits returned again.
     *
     * @return the number of hits returned more than once, so returned hits minus duplicates is the number of objects.
     */
    public long getDuplicates() {
        return duplicates;
    }

    /**
     * Count the hits at a given {@code xip.updated}. Uses isEqual, as equals would also compare the offset.
     *
     * @param hits    the hits to count in.
     * @param updated the {@code xip.updated} to count, or null.
     * @return the number of hits at {@code updated}; 0 for null.
     */
    private static int countUpdatedAt(List<Hit> hits, OffsetDateTime updated) {
        if (updated == null) {
            return 0;
        }
        return (int) hits.stream().filter(hit -> hit.updated().isEqual(updated)).count();
    }
}
