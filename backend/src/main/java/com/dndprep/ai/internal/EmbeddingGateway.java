package com.dndprep.ai.internal;

interface EmbeddingGateway {

    record EmbeddingResult(float[] vector, String model, int inputTokens) {}

    boolean isAvailable();

    String model();

    EmbeddingResult embed(String text);

    /** Synchronous query embedding with a short per-request timeout; failures propagate to the caller. */
    EmbeddingResult embedForSearch(String text);
}
