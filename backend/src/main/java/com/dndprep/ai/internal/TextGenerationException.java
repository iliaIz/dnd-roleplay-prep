package com.dndprep.ai.internal;

class TextGenerationException extends RuntimeException {

    TextGenerationException(String message) {
        super(message);
    }

    TextGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
