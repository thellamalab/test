package com.charting.backend;

import com.charting.backend.config.RProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(RProperties.class)
public class RApplication {

    public static void main(String[] args) {
        SpringApplication.run(RApplication.class, args);
    }
}
