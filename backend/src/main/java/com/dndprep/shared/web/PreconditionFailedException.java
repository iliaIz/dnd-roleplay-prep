package com.dndprep.shared.web;

public final class PreconditionFailedException extends RuntimeException {

    private final int currentVersion;

    public PreconditionFailedException(int currentVersion) {
        super("Resource version mismatch");
        this.currentVersion = currentVersion;
    }

    public int currentVersion() {
        return currentVersion;
    }
}
