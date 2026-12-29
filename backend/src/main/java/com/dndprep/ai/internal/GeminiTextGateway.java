package com.dndprep.ai.internal;

import com.dndprep.shared.config.AppProperties;
import com.google.genai.Client;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.GenerateContentResponseUsageMetadata;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.google.genai.types.Part;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class GeminiTextGateway implements TextGenerationGateway, DisposableBean {

    private static final int TIMEOUT_MS = 30_000;
    private static final String DEFAULT_MODEL = "gemini-2.5-flash";

    private final @Nullable Client client;
    private final String model;

    GeminiTextGateway(
        AppProperties properties,
        @Value("${app.ai.text-model:gemini-2.5-flash}") String model
    ) {
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model.strip();
        var gemini = properties.gemini();
        if (gemini == null || isBlank(gemini.apiKey())) {
            this.client = null;
            return;
        }
        var httpOptions = HttpOptions.builder()
            .timeout(TIMEOUT_MS)
            // Disable SDK-internal retries so each HTTP call maps 1:1 to one ledger row.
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
        return model;
    }

    @Override
    public Result generate(Request request) {
        if (client == null) {
            throw new TextGenerationException("Gemini text gateway is unavailable");
        }
        try {
            var config = GenerateContentConfig.builder()
                .systemInstruction(Content.fromParts(Part.fromText(request.systemInstruction())))
                .responseMimeType("application/json")
                .responseJsonSchema(request.responseJsonSchema())
                .build();
            GenerateContentResponse response = client.models.generateContent(model, request.userMessage(), config);
            String text = response.text();
            if (text == null || text.isBlank()) {
                throw new TextGenerationException("Gemini returned an empty response");
            }
            var usage = response.usageMetadata();
            int inputTokens = usage.flatMap(GenerateContentResponseUsageMetadata::promptTokenCount)
                .map(tokens -> Math.max(0, tokens)).orElse(0);
            int outputTokens = usage.flatMap(GenerateContentResponseUsageMetadata::candidatesTokenCount)
                .map(tokens -> Math.max(0, tokens)).orElse(0);
            return new Result(text, model, inputTokens, outputTokens);
        } catch (TextGenerationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new TextGenerationException("Gemini text generation failed", ex);
        }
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
