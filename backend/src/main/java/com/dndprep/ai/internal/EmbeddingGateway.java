package com.dndprep.ai.internal;

interface EmbeddingGateway {

    record EmbeddingResult(float[] vector, String model, int inputTokens) {}

    boolean isAvailable();

    String model();

    EmbeddingResult embed(String text);
}
