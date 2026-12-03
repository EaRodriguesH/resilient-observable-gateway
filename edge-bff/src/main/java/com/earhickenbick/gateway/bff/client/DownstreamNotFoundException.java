package com.earhickenbick.gateway.bff.client;

public class DownstreamNotFoundException extends RuntimeException {

    private final String downstream;

    public DownstreamNotFoundException(String downstream, String message) {
        super(message);
        this.downstream = downstream;
    }

    public String getDownstream() {
        return downstream;
    }
}
