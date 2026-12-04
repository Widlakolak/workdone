package com.workdone.backend.joboffer.manual;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public final class ManualOfferException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public ManualOfferException(HttpStatus status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }

    public static ManualOfferException invalid(String field) {
        return new ManualOfferException(HttpStatus.BAD_REQUEST, "INVALID_" + field);
    }

    public static ManualOfferException conflict(String code) {
        return new ManualOfferException(HttpStatus.CONFLICT, code);
    }

    public static ManualOfferException missing() {
        return new ManualOfferException(HttpStatus.NOT_FOUND, "NOT_FOUND");
    }
}
