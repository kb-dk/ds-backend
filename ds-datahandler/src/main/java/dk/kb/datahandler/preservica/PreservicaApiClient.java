package dk.kb.datahandler.preservica;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dk.kb.datahandler.model.v1.PreservicaSearchDto;
import dk.kb.util.webservice.exception.InternalServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Client for the Preservica Content API search, used to list information objects in {@code xip.updated} order.
 * {@code xip.updated} is the time of the last change and equals the OAI datestamp of the object.
 * <p>
 * Access tokens are valid for {@code validFor} minutes. They are refreshed shortly before they expire, since a
 * refresh token is single-use and only accepted while its access token is still valid. A failed refresh or a 401
 * falls back to a full login.
 * <p>
 * Not thread safe.
 */
public class PreservicaApiClient {
    private static final Logger log = LoggerFactory.getLogger(PreservicaApiClient.class);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration RETRY_BASE_DELAY = Duration.ofSeconds(2);
    private static final Duration REFRESH_MARGIN = Duration.ofMinutes(1);
    // The field the search is sorted and ranged on. It is the OAI datestamp, so paging follows the OAI delta clock
    private static final String PAGING_FIELD = "xip.updated";
    // Search hits are entity references; only information objects are delivered by OAI as oai:io:<id>
    private static final String INFORMATION_OBJECT_REF = "sdb:IO|";

    /**
     * A search hit.
     *
     * @param id      the information object id (UUID).
     * @param updated the {@code xip.updated} of the object, in UTC.
     */
    public record Hit(String id, OffsetDateTime updated) {
        /**
         * The OAI identifier of the information object.
         *
         * @return {@code oai:io:<id>}, as used by OAI GetRecord.
         */
        public String oaiIdentifier() {
            return "oai:io:" + id;
        }
    }

    /**
     * The result of one search.
     *
     * @param hits      the hits of this search, sorted ascending on {@code xip.updated}.
     * @param totalHits the number of objects matching the search, not only this page.
     */
    public record SearchResult(List<Hit> hits, long totalHits) {
    }

    private final PreservicaSearchDto search;
    private final ObjectNode configuredQuery;
    private final String baseUrl;
    private final HttpClient http;

    private String token;
    private String refreshToken;
    private Instant expiresAt = Instant.MIN;

    private long searchCalls = 0;
    private long authCalls = 0;

    /**
     * Create a client for the configured search. No call is made until the first search.
     *
     * @param search the search configuration of the OAI target.
     * @throws InternalServiceException if the configured query is not a JSON object, or contains {@code q} or
     *                                  {@code sort}.
     */
    public PreservicaApiClient(PreservicaSearchDto search) {
        this.search = search;
        this.configuredQuery = parseQuery(search.getQuery());
        ObjectNode sort = configuredQuery.putArray("sort").addObject();
        sort.putArray("sortFields").add(PAGING_FIELD);
        sort.put("sortOrder", "asc");
        this.baseUrl = search.getApiUrl().replaceAll("/+$", "");
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    }

    /**
     * Search for the first hits from {@code from}, sorted ascending on {@code xip.updated}.
     *
     * @param from inclusive lower bound for {@code xip.updated}, or null for no lower bound.
     * @param max  the maximum number of hits to return.
     * @return the hits and the total number of matching objects.
     * @throws InternalServiceException if the search fails, or a hit is not an information object or has no
     *                                  {@code xip.updated}.
     */
    public SearchResult search(OffsetDateTime from, int max) {
        String query = query(from);
        String uri = baseUrl + "/api/content/search?q=" + urlEncode(query) + "&start=0&max=" + max +
                     "&metadata=" + urlEncode(PAGING_FIELD);
        HttpResponse<String> response;
        try {
            response = get(uri);
        } finally {
            searchCalls++;
        }
        if (response.statusCode() != 200) {
            throw new InternalServiceException("Preservica search failed with HTTP " + response.statusCode() +
                                               " for query: " + query);
        }
        return parseSearchResponse(response.body());
    }

    /**
     * Build the search expression for a search from {@code from}.
     *
     * @param from inclusive lower bound for {@code xip.updated}, or null for no lower bound.
     * @return the configured search expression as JSON, with {@code q} set to the range and sorted on
     *         {@code xip.updated}.
     */
    public String query(OffsetDateTime from) {
        // The search accepts ISO-8601 timestamps in ranges, not epoch milliseconds. ISO_INSTANT always writes the
        // seconds, where OffsetDateTime.toString() drops them when they are zero
        String range = from == null ? "" : PAGING_FIELD + ":[" + DateTimeFormatter.ISO_INSTANT.format(from) + " TO *]";
        return configuredQuery.deepCopy()
                .put("q", range)
                .toString();
    }

    /**
     * Number of searches made by this client.
     *
     * @return the number of searches, including the ones that failed.
     */
    public long getSearchCalls() {
        return searchCalls;
    }

    /**
     * Number of authentication calls made by this client.
     *
     * @return the number of logins and token refreshes.
     */
    public long getAuthCalls() {
        return authCalls;
    }

    /**
     * Parse and check the configured search expression.
     *
     * @param query the configured search expression as JSON.
     * @return the expression as an object, without {@code sort}.
     * @throws InternalServiceException if it is not a JSON object, or contains {@code q} or {@code sort}.
     */
    private static ObjectNode parseQuery(String query) {
        JsonNode node;
        try {
            node = JSON.readTree(query);
        } catch (IOException e) {
            throw new InternalServiceException("The configured Preservica search query is not valid JSON: " + query, e);
        }
        if (!(node instanceof ObjectNode object)) {
            throw new InternalServiceException("The configured Preservica search query is not a JSON object: " + query);
        }
        // Paging sets both, so a configured value would silently be replaced and the run cover other records
        if (object.has("q") || object.has("sort")) {
            throw new InternalServiceException("The configured Preservica search query must not contain 'q' or " +
                                               "'sort', they are set by the paging on " + PAGING_FIELD + ": " + query);
        }
        return object;
    }

    /**
     * Parse a search response.
     *
     * @param body the JSON body of the search response.
     * @return the hits and the total number of matching objects.
     * @throws InternalServiceException if the response is not successful or cannot be parsed, or a hit is not an
     *                                  information object or has no {@code xip.updated}.
     */
    private static SearchResult parseSearchResponse(String body) {
        try {
            JsonNode root = JSON.readTree(body);
            if (!root.path("success").asBoolean(false)) {
                throw new InternalServiceException("Preservica search was not successful: " + root.path("message").asText());
            }
            JsonNode value = root.path("value");
            JsonNode objectIds = value.path("objectIds");
            List<Hit> hits = new ArrayList<>();
            for (int i = 0; i < objectIds.size(); i++) {
                String ref = objectIds.get(i).asText();
                // Otherwise it would be fetched as an information object and silently counted as not found
                if (!ref.startsWith(INFORMATION_OBJECT_REF)) {
                    throw new InternalServiceException("Search hit '" + ref + "' is not an information object. " +
                            "Restrict the configured search query to xip.document_type IO");
                }
                String id = ref.substring(INFORMATION_OBJECT_REF.length());
                hits.add(new Hit(id, extractUpdated(id, value.path("metadata").path(i))));
            }
            return new SearchResult(hits, value.path("totalHits").asLong());
        } catch (IOException e) {
            throw new InternalServiceException("Could not parse Preservica search response", e);
        }
    }

    /**
     * Get {@code xip.updated} from the metadata of a hit. The metadata is a list of {@code {name, value}}, and
     * {@code xip.updated} is epoch milliseconds.
     *
     * @param id          the id of the hit, for the error message.
     * @param hitMetadata the metadata list of the hit.
     * @return {@code xip.updated} in UTC.
     * @throws InternalServiceException if the hit has no numeric {@code xip.updated}.
     */
    private static OffsetDateTime extractUpdated(String id, JsonNode hitMetadata) {
        for (JsonNode field : hitMetadata) {
            if (PAGING_FIELD.equals(field.path("name").asText()) && field.path("value").isNumber()) {
                return OffsetDateTime.ofInstant(Instant.ofEpochMilli(field.path("value").asLong()), ZoneOffset.UTC);
            }
        }
        throw new InternalServiceException("Search hit '" + id + "' has no numeric " + PAGING_FIELD);
    }

    /**
     * GET with the access token. Logs in again once on 401, and retries 429, 5xx and I/O errors with backoff.
     *
     * @param uri the full request URI.
     * @return the response; non-200 if it was not retried or the retries ran out.
     * @throws InternalServiceException if the request keeps failing with I/O errors, login fails, or the thread
     *                                  is interrupted.
     */
    private HttpResponse<String> get(String uri) {
        boolean loggedInAgain = false;
        for (int attempt = 1; ; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(uri))
                    .header("Preservica-Access-Token", currentToken())
                    .header("Accept", "application/json")
                    .timeout(Duration.ofMinutes(2))
                    .GET().build();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                if (status == 401 && !loggedInAgain) {
                    login();
                    loggedInAgain = true;
                    attempt--;
                    continue;
                }
                if ((status == 429 || status >= 500) && attempt < MAX_ATTEMPTS) {
                    backoff(attempt, uri, "HTTP " + status);
                    continue;
                }
                return response;
            } catch (IOException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw new InternalServiceException("Request to Preservica failed: " + uri, e);
                }
                backoff(attempt, uri, e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InternalServiceException("Interrupted during request to Preservica: " + uri, e);
            }
        }
    }

    /**
     * The access token to use, logging in or refreshing first if needed.
     *
     * @return a valid access token.
     * @throws InternalServiceException if login fails.
     */
    private String currentToken() {
        if (token == null) {
            login();
        } else if (Instant.now().isAfter(expiresAt)) {
            refresh();
        }
        return token;
    }

    /**
     * Log in with the configured user and store the new token.
     *
     * @throws InternalServiceException if the login is rejected or the request fails.
     */
    private void login() {
        String form = "username=" + urlEncode(search.getUsername()) + "&password=" + urlEncode(search.getPassword());
        authCalls++;
        if (!storeToken(post("/api/accesstoken/login", form, null))) {
            throw new InternalServiceException("Login to Preservica at " + baseUrl + " failed");
        }
        log.debug("Logged in to Preservica at {}", baseUrl);
    }

    /**
     * Refresh the access token. A refresh token is single use, so on any failure this logs in again instead.
     *
     * @throws InternalServiceException if the fallback login fails.
     */
    private void refresh() {
        authCalls++;
        try {
            if (storeToken(post("/api/accesstoken/refresh", "refreshToken=" + urlEncode(refreshToken), token))) {
                log.debug("Refreshed Preservica access token");
                return;
            }
            log.info("Refreshing the Preservica access token was rejected, logging in again");
        } catch (InternalServiceException e) {
            log.info("Refreshing the Preservica access token failed, logging in again", e);
        }
        login();
    }

    /**
     * POST a form to the access token API. Not retried.
     *
     * @param path        the path below the API base URL.
     * @param form        the url-encoded form body.
     * @param accessToken the access token to send, or null for none.
     * @return the response.
     * @throws InternalServiceException if the request fails or the thread is interrupted.
     */
    private HttpResponse<String> post(String path, String form, String accessToken) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .timeout(Duration.ofMinutes(1))
                .POST(HttpRequest.BodyPublishers.ofString(form));
        if (accessToken != null) {
            request.header("Preservica-Access-Token", accessToken);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new InternalServiceException("Request to Preservica failed: " + baseUrl + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InternalServiceException("Interrupted during request to Preservica: " + baseUrl + path, e);
        }
    }

    /**
     * Store the token, refresh token and expiry from a login or refresh response.
     *
     * @param response the login or refresh response.
     * @return true if the response held a new token, which is then stored.
     */
    private boolean storeToken(HttpResponse<String> response) {
        if (response.statusCode() != 200) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(response.body());
            String newToken = root.path("token").asText("");
            if (!root.path("success").asBoolean(false) || newToken.isEmpty()) {
                return false;
            }
            token = newToken;
            refreshToken = root.path("refresh-token").asText(null);
            expiresAt = Instant.now().plus(Duration.ofMinutes(root.path("validFor").asLong(15))).minus(REFRESH_MARGIN);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Wait before a retry: 2 s doubled per attempt.
     *
     * @param attempt the attempt that failed, from 1.
     * @param uri     the request URI, for the log.
     * @param reason  why the attempt failed, for the log.
     * @throws InternalServiceException if the thread is interrupted while waiting.
     */
    private static void backoff(int attempt, String uri, String reason) {
        Duration delay = RETRY_BASE_DELAY.multipliedBy(1L << (attempt - 1));
        log.warn("Request to Preservica failed with {} (attempt {}/{}), retrying in {}s: {}",
                 reason, attempt, MAX_ATTEMPTS, delay.toSeconds(), uri);
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InternalServiceException("Interrupted while waiting to retry: " + uri, e);
        }
    }

    /**
     * URL-encode a value as UTF-8.
     *
     * @param value the value, or null.
     * @return the encoded value; empty for null.
     */
    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
