package dev.ahmershah.chunkkeel.engine;

public final class EngineException extends RuntimeException {
    public enum Kind { INVALID, NOT_FOUND, CONFLICT, TOO_LARGE, UNAVAILABLE }

    private final Kind kind;

    public EngineException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() { return kind; }
}
