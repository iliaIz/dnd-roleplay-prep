package com.dndprep.ai.internal;

import com.dndprep.shared.config.AppProperties;
import com.google.genai.Client;
import com.google.genai.types.ContentEmbedding;
import com.google.genai.types.ContentEmbeddingStatistics;
import com.google.genai.types.EmbedContentConfig;
import com.google.genai.types.EmbedContentResponse;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.google.genai.types.UsageMetadata;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

@Component
class GeminiEmbeddingGateway implements EmbeddingGateway, DisposableBean {

    static final String MODEL = "gemini-embedding-001";
    static final int DIMENSIONS = 768;
    private static final int TIMEOUT_MS = 5_000;
    static final int SEARCH_TIMEOUT_MS = 1_000;

    private final @Nullable Client client;

    GeminiEmbeddingGateway(AppProperties properties) {
        var gemini = properties.gemini();
        if (gemini == null || isBlank(gemini.apiKey())) {
            this.client = null;
            return;
        }
        var httpOptions = HttpOptions.builder()
            .timeout(TIMEOUT_MS)
            // Disable SDK-internal retries so every HTTP call maps 1:1 to a ledger row and Modulith attempt.
            .retryOptions(HttpRetryOptions.builder().attempts(1).build());
        if (!isBlank(gemini.apiVersion())) {
            httpOptions.apiVersion(gemini.apiVersion().strip());
        }
        if (!isBlank(gemini.baseUrl())) {
            httpOptions.baseUrl(gemini.baseUrl().strip());
        }
        this.client = Client.builder()
            .apiKey(gemini.apiKey().strip())
            .httpOptions(httpOptions.build())
            .build();
    }

    @Override
    public boolean isAvailable() {
        return client != null;
    }

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public EmbeddingResult embed(String text) {
        return embed(text, null);
    }

    @Override
    public EmbeddingResult embedForSearch(String text) {
        // Request-level timeout keeps the document-embedding default of 5s untouched.
        return embed(text, SEARCH_TIMEOUT_MS);
    }

    private EmbeddingResult embed(String text, @Nullable Integer timeoutMs) {
        if (client == null) {
            throw new IllegalStateException("Gemini embedding gateway is unavailable");
        }
        var config = EmbedContentConfig.builder().outputDimensionality(DIMENSIONS);
        if (timeoutMs != null) {
            config.httpOptions(HttpOptions.builder().timeout(timeoutMs).build());
        }
        var response = client.models.embedContent(MODEL, text, config.build());
        var embeddings = response.embeddings().orElse(List.of());
        if (embeddings.size() != 1) {
            throw new IllegalStateException("Expected 1 embedding, got " + embeddings.size());
        }
        ContentEmbedding embedding = embeddings.getFirst();
        float[] vector = toValidatedVector(embedding.values().orElse(List.of()));
        int inputTokens = extractInputTokens(response, embedding);
        return new EmbeddingResult(vector, MODEL, inputTokens);
    }

    static float[] toValidatedVector(List<Float> values) {
        if (values.size() != DIMENSIONS) {
            throw new IllegalStateException("Expected embedding dimension " + DIMENSIONS + ", got " + values.size());
        }
        float[] vector = new float[DIMENSIONS];
        for (int i = 0; i < DIMENSIONS; i++) {
            Float value = values.get(i);
            if (value == null || !Float.isFinite(value)) {
                throw new IllegalStateException("Embedding contains non-finite value");
            }
            vector[i] = value;
        }
        return vector;
    }

    private static int extractInputTokens(EmbedContentResponse response, ContentEmbedding embedding) {
        return response.usageMetadata()
            .flatMap(UsageMetadata::promptTokenCount)
            .or(() -> embedding.statistics()
                .flatMap(ContentEmbeddingStatistics::tokenCount)
                .map(Math::round))
            .map(tokens -> Math.max(0, tokens))
            .orElse(0);
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    @Override
    public void destroy() {
        if (client != null) {
            client.close();
        }
    }
}
