package com.earhickenbick.gateway.bff;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class EdgeBffApplication {

    public static void main(String[] args) {
        SpringApplication.run(EdgeBffApplication.class, args);
    }
}
