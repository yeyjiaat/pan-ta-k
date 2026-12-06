package com.pantak;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class PanTaKApplication {
    public static void main(String[] args) {
        SpringApplication.run(PanTaKApplication.class, args);
    }
}
