package com.workdone.backend.profile.storage;

public final class CandidateConflict extends RuntimeException {
    public enum Reason { REVISION, MISSING, VALIDATION, SCANNING }
    private final Reason reason;

    public CandidateConflict(Reason reason) {
        super(switch (reason) {
            case REVISION -> "Zmieniono wersję. Odczytaj aktualny stan.";
            case MISSING -> "Brak wskazanego rekordu.";
            case VALIDATION -> "Nieprawidłowe dane lub szkic z nierozstrzygniętymi wpisami.";
            case SCANNING -> "Skan dokumentów jest w toku.";
        });
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
