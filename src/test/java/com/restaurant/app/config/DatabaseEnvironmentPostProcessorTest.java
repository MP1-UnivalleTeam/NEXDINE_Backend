package com.restaurant.app.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DatabaseEnvironmentPostProcessorTest {

    @Test
    void aplicaLaUrlNormalizadaAntesDeCrearElDataSource() {
        Map<String, Object> original = new HashMap<>();
        original.put("spring.datasource.url",
                "postgresql://postgres.igbsyqdloltdameeqfli:pw@"
                        + "aws-1-us-east-2.pooler.supabase.com:5432/postgres");
        original.put("spring.datasource.username", "");
        original.put("spring.datasource.password", "");

        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(
                new MapPropertySource("prueba", original));

        new DatabaseEnvironmentPostProcessor()
                .postProcessEnvironment(environment, new SpringApplication());

        assertEquals("jdbc:postgresql://aws-1-us-east-2.pooler.supabase.com:5432/postgres"
                        + "?sslmode=require",
                environment.getProperty("spring.datasource.url"));
        assertEquals("postgres.igbsyqdloltdameeqfli",
                environment.getProperty("spring.datasource.username"));
        assertEquals("pw", environment.getProperty("spring.datasource.password"));
    }

    @Test
    void conservaLaConfiguracionH2DeLasPruebas() {
        String h2 = "jdbc:h2:mem:nexdine;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        Map<String, Object> original = new HashMap<>();
        original.put("spring.datasource.url", h2);
        original.put("spring.datasource.username", "sa");
        original.put("spring.datasource.password", "");

        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(
                new MapPropertySource("prueba", original));

        new DatabaseEnvironmentPostProcessor()
                .postProcessEnvironment(environment, new SpringApplication());

        assertEquals(h2, environment.getProperty("spring.datasource.url"));
        assertEquals("sa", environment.getProperty("spring.datasource.username"));
        assertFalse(environment.getProperty("spring.datasource.url").contains("postgresql"));
    }
}
