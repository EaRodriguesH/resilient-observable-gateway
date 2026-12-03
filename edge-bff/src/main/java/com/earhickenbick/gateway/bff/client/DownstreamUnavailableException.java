package com.earhickenbick.gateway.bff.client;

public class DownstreamUnavailableException extends RuntimeException {

    private final String downstream;
    private final String reason;

    public DownstreamUnavailableException(String downstream, String reason, String message) {
        super(message);
        this.downstream = downstream;
        this.reason = reason;
    }

    public DownstreamUnavailableException(String downstream, String reason, String message, Throwable cause) {
        super(message, cause);
        this.downstream = downstream;
        this.reason = reason;
    }

    public String getDownstream() {
        return downstream;
    }

    public String getReason() {
        return reason;
    }
}
