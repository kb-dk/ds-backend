package dk.kb.reporting.availability;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * Streams the {@code id}s from a Solr {@code /export} JSON response without holding the response in memory.
 * {@code numFound} comes before {@code docs} in the response, so it is known before the first id is read.
 */
class ExportIdReader implements Iterator<String>, AutoCloseable {
    private final JsonParser parser;
    private final long numFound;
    private String next;

    ExportIdReader(InputStream exportJson) throws IOException {
        parser = new JsonFactory().createParser(exportJson);
        Long found = null;
        JsonToken token;
        while ((token = parser.nextToken()) != null) {
            if (token == JsonToken.FIELD_NAME && "numFound".equals(parser.currentName())) {
                parser.nextToken();
                found = parser.getLongValue();
            } else if (token == JsonToken.FIELD_NAME && "docs".equals(parser.currentName())) {
                if (parser.nextToken() != JsonToken.START_ARRAY) {
                    throw new IOException("Expected an array of docs in the Solr export response");
                }
                break;
            }
        }
        if (token == null || found == null) {
            throw new IOException("No numFound and docs in the Solr export response");
        }
        numFound = found;
        next = readId();
    }

    long numFound() {
        return numFound;
    }

    @Override
    public boolean hasNext() {
        return next != null;
    }

    @Override
    public String next() {
        if (next == null) {
            throw new NoSuchElementException();
        }
        String current = next;
        try {
            next = readId();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return current;
    }

    /**
     * @return the id of the next doc, or null after the last one.
     * @throws IOException if a doc has no id, e.g. the {@code EXCEPTION} doc /export writes when it fails mid-stream
     *                     (the HTTP status is already 200 by then).
     */
    private String readId() throws IOException {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_ARRAY) {
            return null;
        }
        if (token != JsonToken.START_OBJECT) {
            throw new IOException("Solr export response ended inside the docs array");
        }
        String id = null;
        String exception = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            parser.nextToken();
            if ("id".equals(field)) {
                id = parser.getText();
            } else if ("EXCEPTION".equals(field)) {
                exception = parser.getText();
            } else {
                parser.skipChildren();
            }
        }
        if (exception != null) {
            throw new IOException("Solr export failed: " + exception);
        }
        if (id == null) {
            throw new IOException("Solr export doc without id");
        }
        return id;
    }

    @Override
    public void close() throws IOException {
        parser.close();
    }
}
