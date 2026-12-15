package com.restaurant.app.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataSourceUrlSupportTest {

    private static final String PROJECT_REF = "igbsyqdloltdameeqfli";
    private static final String POOLER_HOST = "aws-1-us-east-2.pooler.supabase.com";
    private static final String DIRECT_HOST = "db." + PROJECT_REF + ".supabase.co";
    private static final String POOLER_USER = "postgres." + PROJECT_REF;

    @Test
    void normalizaUriDeSupabaseYExtraeCredenciales() {
        String url = "postgresql://" + POOLER_USER + ":s3cr3t%40x@"
                + POOLER_HOST + ":5432/postgres?sslmode=require";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, null, null);

        assertEquals("jdbc:postgresql://" + POOLER_HOST + ":5432/postgres?sslmode=require",
                settings.jdbcUrl());
        assertEquals(POOLER_USER, settings.username());
        assertEquals("s3cr3t@x", settings.password());
        assertEquals(POOLER_HOST, settings.host());
        assertEquals(5432, settings.port());
        assertEquals("postgres", settings.database());
    }

    @Test
    void rechazaPoolerSinProjectRefConMensajeAccionable() {
        String url = "postgresql://postgres:pw@" + POOLER_HOST + ":5432/postgres";

        DataSourceUrlSupport.ConfigurationException ex = assertThrows(
                DataSourceUrlSupport.ConfigurationException.class,
                () -> DataSourceUrlSupport.normalize(url, null, null));

        assertTrue(ex.getMessage().contains("postgres.<PROJECT_REF>"));
        assertTrue(ex.getMessage().contains("tenant/user not found"));
        assertFalse(ex.getMessage().contains("pw"));
    }

    @Test
    void normalizaUsuarioDePoolerEnHostDirecto() {
        String url = "jdbc:postgresql://" + DIRECT_HOST + ":5432/postgres";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, POOLER_USER, "pw");

        assertEquals("postgres", settings.username());
        assertTrue(settings.jdbcUrl().contains("sslmode=require"));
        assertTrue(settings.advisories().stream()
                .anyMatch(a -> a.contains("conexión directa")));
    }

    @Test
    void rechazaMezclaDeProjectRefs() {
        String url = "jdbc:postgresql://" + DIRECT_HOST + ":5432/postgres";
        String otroRef = "postgres.aaaaaaaaaaaaaaaaaaaa";

        DataSourceUrlSupport.ConfigurationException ex = assertThrows(
                DataSourceUrlSupport.ConfigurationException.class,
                () -> DataSourceUrlSupport.normalize(url, otroRef, "pw"));

        assertTrue(ex.getMessage().contains("Configuración incompatible"));
        assertFalse(ex.getMessage().contains("pw"));
    }

    @Test
    void agregaSslmodeYEliminaParametrosDeNode() {
        String url = "postgresql://" + POOLER_USER + ":pw@" + POOLER_HOST
                + ":5432/postgres?application_name=nexdine&pgbouncer=true&connection_limit=1";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, null, null);

        assertTrue(settings.jdbcUrl().contains("application_name=nexdine"));
        assertTrue(settings.jdbcUrl().contains("sslmode=require"));
        assertFalse(settings.jdbcUrl().contains("pgbouncer"));
        assertFalse(settings.jdbcUrl().contains("connection_limit"));
    }

    @Test
    void transactionPoolerAgregaPrepareThresholdCero() {
        String url = "postgresql://" + POOLER_USER + ":pw@" + POOLER_HOST
                + ":6543/postgres";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, null, null);

        assertTrue(settings.jdbcUrl().contains("prepareThreshold=0"));
        assertTrue(settings.advisories().stream()
                .anyMatch(a -> a.contains("Session pooler")));
    }

    @Test
    void conservaVariablesSeparadasSiLaUrlNoTraeCredenciales() {
        String url = "jdbc:postgresql://" + POOLER_HOST + ":5432/postgres";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, POOLER_USER, "secreto");

        assertEquals(POOLER_USER, settings.username());
        assertEquals("secreto", settings.password());
    }

    @Test
    void laUrlCompletaTienePrioridadSobreVariablesDuplicadas() {
        String url = "postgresql://" + POOLER_USER + ":pw-url@"
                + POOLER_HOST + ":5432/postgres";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(url, "postgres.aaaaaaaaaaaaaaaaaaaa", "pw-var");

        assertEquals(POOLER_USER, settings.username());
        assertEquals("pw-url", settings.password());
        assertTrue(settings.advisories().stream()
                .anyMatch(a -> a.contains("Se usará el de la URL")));
    }

    @Test
    void noModificaUnaUrlQueNoEsPostgres() {
        String h2 = "jdbc:h2:mem:nexdine;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";

        DataSourceUrlSupport.Settings settings =
                DataSourceUrlSupport.normalize(h2, "sa", "");

        assertEquals(h2, settings.jdbcUrl());
        assertEquals("sa", settings.username());
        assertNull(settings.host());
    }

    @Test
    void urlVaciaFallaConMensajeClaro() {
        DataSourceUrlSupport.ConfigurationException ex = assertThrows(
                DataSourceUrlSupport.ConfigurationException.class,
                () -> DataSourceUrlSupport.normalize("  ", null, null));

        assertTrue(ex.getMessage().contains("SUPABASE_DB_URL"));
    }

    @Test
    void caracterInvalidoEnUrlNoExponeContrasena() {
        String url = "postgresql://" + POOLER_USER + ":pw%ZZ@" + POOLER_HOST
                + ":5432/postgres";

        DataSourceUrlSupport.ConfigurationException ex = assertThrows(
                DataSourceUrlSupport.ConfigurationException.class,
                () -> DataSourceUrlSupport.normalize(url, null, null));

        assertFalse(ex.getMessage().contains("pw%ZZ"));
    }
}
