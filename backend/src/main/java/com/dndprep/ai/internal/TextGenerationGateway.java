package com.dndprep.ai.internal;

public interface TextGenerationGateway {

    record Request(String systemInstruction, String userMessage, Object responseJsonSchema) {}

    record Result(String text, String model, int inputTokens, int outputTokens) {}

    boolean isAvailable();

    String model();

    Result generate(Request request);
}
