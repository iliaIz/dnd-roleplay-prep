package com.dndprep.ai.internal;

class InvalidSearchQueryException extends RuntimeException {

    private final String field;

    InvalidSearchQueryException(String field, String message) {
        super(message);
        this.field = field;
    }

    String field() {
        return field;
    }
}
