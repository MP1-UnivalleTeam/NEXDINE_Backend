package com.restaurant.app.config;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Normaliza la URL de PostgreSQL antes de que Spring Boot cree el DataSource.
 *
 * <p>Se ejecuta al final de los {@link EnvironmentPostProcessor} para que
 * {@code application.properties} ya esté cargado. De esta forma Flyway y Hibernate
 * reciben exactamente la misma configuración normalizada y se evita que el error
 * críptico del pooler de Supabase llegue hasta la inicialización de los beans.</p>
 *
 * <p>Nunca escribe contraseñas ni la URL completa en los logs.</p>
 */
public class DatabaseEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Log log = LogFactory.getLog(DatabaseEnvironmentPostProcessor.class);

    private static final String URL_PROPERTY = "spring.datasource.url";
    private static final String USERNAME_PROPERTY = "spring.datasource.username";
    private static final String PASSWORD_PROPERTY = "spring.datasource.password";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment,
                                       SpringApplication application) {
        String rawUrl = environment.getProperty(URL_PROPERTY);
        String rawUsername = environment.getProperty(USERNAME_PROPERTY);
        String rawPassword = environment.getProperty(PASSWORD_PROPERTY);

        DataSourceUrlSupport.Settings settings;
        try {
            settings = DataSourceUrlSupport.normalize(rawUrl, rawUsername, rawPassword);
        } catch (DataSourceUrlSupport.ConfigurationException ex) {
            // Se relanza para que el arranque falle con una causa accionable en lugar de
            // un "Unable to obtain connection" genérico de Flyway/Hibernate.
            throw ex;
        }

        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put(URL_PROPERTY, settings.jdbcUrl());
        if (settings.username() != null) {
            normalized.put(USERNAME_PROPERTY, settings.username());
        }
        if (settings.password() != null) {
            normalized.put(PASSWORD_PROPERTY, settings.password());
        }
        environment.getPropertySources().addFirst(
                new MapPropertySource("nexdineDataSourceNormalized", normalized));

        if (settings.host() != null) {
            log.info("Datasource PostgreSQL: host=" + settings.host()
                    + ", puerto=" + settings.port()
                    + ", base=" + (settings.database() == null || settings.database().isBlank()
                            ? "(por defecto)" : settings.database())
                    + ", usuario=" + settings.username());

            if (settings.host().endsWith(".pooler.supabase.com")) {
                log.info("Pooler compartido de Supabase detectado. El host, el puerto y el "
                        + "usuario deben provenir de la MISMA cadena en "
                        + "Supabase -> Connect -> Session pooler.");
            }
        }

        for (String advisory : settings.advisories()) {
            log.warn(advisory);
        }
    }

    @Override
    public int getOrder() {
        // Después de ConfigDataEnvironmentPostProcessor (application.properties cargado).
        return Ordered.LOWEST_PRECEDENCE;
    }
}
