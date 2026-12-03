package com.earhickenbick.gateway.bff.client;

import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class PricingClient {

    private static final String DOWNSTREAM = "pricing";

    private final RestClient restClient;
    private final ResilientExecutor resilientExecutor;

    public PricingClient(
            @Qualifier("pricingRestClient") RestClient restClient,
            ResilientExecutor resilientExecutor
    ) {
        this.restClient = restClient;
        this.resilientExecutor = resilientExecutor;
    }

    public PriceQuoteDto fetchPrice(String sku) {
        return resilientExecutor.executeRead(DOWNSTREAM, () -> callGetPrice(sku));
    }

    private PriceQuoteDto callGetPrice(String sku) {
        try {
            PriceQuoteDto quote = restClient.get()
                    .uri("/api/v1/prices/{sku}", sku)
                    .retrieve()
                    .body(PriceQuoteDto.class);
            if (quote == null) {
                throw new DownstreamUnavailableException(DOWNSTREAM, "EMPTY_BODY",
                        "Empty response body from pricing-service");
            }
            return quote;
        } catch (RestClientResponseException ex) {
            HttpStatusCode status = ex.getStatusCode();
            if (status.value() == 404) {
                throw new DownstreamNotFoundException(DOWNSTREAM, "Price not found for SKU: " + sku);
            }
            throw new DownstreamUnavailableException(
                    DOWNSTREAM,
                    "HTTP_" + status.value(),
                    "pricing-service returned HTTP " + status.value(),
                    ex
            );
        } catch (RestClientException ex) {
            throw new DownstreamUnavailableException(
                    DOWNSTREAM,
                    "NETWORK_ERROR",
                    "Failed to reach pricing-service: " + ex.getMessage(),
                    ex
            );
        }
    }
}
