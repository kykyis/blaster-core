package io.blaster.http.response;

import java.util.Optional;

import tools.jackson.databind.JsonNode;

public final class JsonLookup {
    public enum Status {
        FOUND, MISSING, PATH_TYPE_MISMATCH
    }

    private final Status status;
    private final JsonNode tree;
    private final int segmentIndex;

    JsonLookup(Status status, JsonNode tree, int segmentIndex) {
        this.status = status;
        this.tree = tree;
        this.segmentIndex = segmentIndex;
    }

    public Status status() {
        return status;
    }

    /** Returns the matching node, including JSON null, as a caller-owned value. */
    public Optional<JsonNode> node() {
        return Optional.ofNullable(tree).map(JsonNode::deepCopy);
    }

    /** Returns the zero-based segment where lookup stopped, or -1 on success. */
    public int segmentIndex() {
        return segmentIndex;
    }

    JsonNode tree() {
        return tree;
    }
}
