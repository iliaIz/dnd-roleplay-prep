package com.dndprep;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.genai.Client;
import com.google.genai.types.EmbedContentConfig;
import com.google.genai.types.HttpOptions;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GeminiStubServerTest {

    @AutoClose
    private final GeminiStubServer stub = new GeminiStubServer();

    @Test
    void sdkReadsEmbeddingAndJournalCapturesBatchRequest() {
        var options = HttpOptions.builder().baseUrl(stub.baseUrl()).apiVersion("v1beta").build();
        try (var client = Client.builder().apiKey("test-key").httpOptions(options).build()) {
            var config = EmbedContentConfig.builder().outputDimensionality(768).build();
            var result = client.models.embedContent("gemini-embedding-001", "test input", config);

            assertThat(result.embeddings().orElseThrow()).singleElement().satisfies(embedding ->
                assertThat(embedding.values().orElseThrow()).hasSize(768).contains(1.0f));
        }

        assertThat(stub.requestCount()).isOne();
        var request = stub.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1beta/models/gemini-embedding-001:batchEmbedContents");
        assertThat(request.body()).contains("test input");
        assertThat(request.model()).isEqualTo("gemini-embedding-001");
        assertThat(request.outputDimensionality()).isEqualTo(768);
    }

    @Test
    void recordsErrorsAndResetsToSuccessForSingleRequests() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var request = singleRequest();
            for (int status : new int[]{500, 429}) {
                stub.respondWithError(status);
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(status);
                assertThat(JsonMapper.shared().readTree(response.body()).at("/error/code").intValue())
                    .isEqualTo(status);
            }
            assertThat(stub.requestCount()).isEqualTo(2);
            var recorded = stub.requests().getLast();
            assertThat(recorded.model()).isEqualTo("another-model");
            assertThat(recorded.outputDimensionality()).isEqualTo(256);
            assertThat(recorded.body()).isEqualTo("{\"outputDimensionality\":256}");

            stub.reset();
            assertThat(stub.requests()).isEmpty();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(JsonMapper.shared().readTree(response.body()).at("/embedding/values").size()).isEqualTo(768);
        }
    }

    @Test
    void journalsTimedOutRequestsWithoutBlockingTheNextCall() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            stub.respondAfter(Duration.ofSeconds(30));
            var request = singleRequest();
            assertThatThrownBy(() -> client.send(request, HttpResponse.BodyHandlers.discarding()))
                .isInstanceOf(HttpTimeoutException.class);
            assertThat(stub.requestCount()).isOne();

            stub.respondWithSuccess();
            assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
            assertThat(stub.requestCount()).isEqualTo(2);
        }
    }

    private HttpRequest singleRequest() {
        return HttpRequest.newBuilder(URI.create(stub.baseUrl() + "/v1beta/models/another-model:embedContent"))
            .timeout(Duration.ofSeconds(1))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"outputDimensionality\":256}"))
            .build();
    }
}
