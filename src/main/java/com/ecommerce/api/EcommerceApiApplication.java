package com.ecommerce.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

/**
 * Entry point for the E-Commerce RESTful API service, bootstrapping Spring context and enforcing UTC timezone.
 */
@SpringBootApplication
public class EcommerceApiApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(EcommerceApiApplication.class, args);
    }
}
