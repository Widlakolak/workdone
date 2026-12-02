package com.workdone.backend.configuration;

public final class ConfigurationException extends RuntimeException {
    public enum Reason { NOT_FOUND, CONFLICT, INVALID }

    private final Reason reason;

    public ConfigurationException(Reason reason) {
        this(reason, switch (reason) {
            case NOT_FOUND -> "Nie znaleziono rewizji.";
            case CONFLICT -> "Konfiguracja została zmieniona. Odczytaj aktualną wersję.";
            case INVALID -> "Nieprawidłowa wartość konfiguracji.";
        });
    }

    ConfigurationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
