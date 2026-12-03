package com.earhickenbick.gateway.bff.client;

public class DownstreamConflictException extends RuntimeException {

    private final String downstream;

    public DownstreamConflictException(String downstream, String message) {
        super(message);
        this.downstream = downstream;
    }

    public String getDownstream() {
        return downstream;
    }
}
