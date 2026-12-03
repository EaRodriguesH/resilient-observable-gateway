package com.earhickenbick.gateway.common.chaos;

public class ChaosFaultException extends RuntimeException {

    private final int httpStatus;

    public ChaosFaultException(int httpStatus, String message) {
        super(message);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
