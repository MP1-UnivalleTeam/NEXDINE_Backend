package com.restaurant.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.ZoneId;
import java.util.TimeZone;

@SpringBootApplication
@EnableScheduling
public class RestaurantApplication {
    public static void main(String[] args) {
        // Render corre en UTC: sin esto, las fechas de pedidos y reportes diarios cambian de día a las 7 p. m.
        String zona = System.getenv().getOrDefault("APP_ZONA_HORARIA", "America/Bogota");
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneId.of(zona)));
        SpringApplication.run(RestaurantApplication.class, args);
    }
}
