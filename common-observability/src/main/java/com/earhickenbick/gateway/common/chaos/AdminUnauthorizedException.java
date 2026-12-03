package com.earhickenbick.gateway.common.chaos;

public class AdminUnauthorizedException extends RuntimeException {

    private final int httpStatus;

    public AdminUnauthorizedException(int httpStatus, String message) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
