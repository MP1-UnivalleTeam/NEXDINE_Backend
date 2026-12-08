package com.restaurant.app.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normaliza y valida la configuración JDBC de PostgreSQL/Supabase.
 *
 * <p>Supabase entrega las cadenas de conexión con el esquema {@code postgresql://},
 * pero el driver JDBC exige {@code jdbc:postgresql://}. Además, el pooler compartido
 * (Supavisor) identifica el proyecto por el usuario ({@code postgres.<PROJECT-REF>}),
 * mientras que la conexión directa usa {@code postgres} sin sufijo. Mezclar ambos
 * formatos produce el error {@code (ENOTFOUND) tenant/user ... not found}, que no es
 * un problema de contraseña sino de emparejamiento host/usuario/puerto.</p>
 *
 * <p>Esta clase no tiene dependencias de Spring para poder probarse de forma aislada.</p>
 */
final class DataSourceUrlSupport {

    private static final String JDBC_PREFIX = "jdbc:postgresql://";
    private static final int DEFAULT_PORT = 5432;
    private static final int SESSION_POOLER_PORT = 5432;
    private static final int TRANSACTION_POOLER_PORT = 6543;

    private static final Pattern SUPABASE_DIRECT_HOST =
            Pattern.compile("^db\\.([a-z0-9]{20})\\.supabase\\.co$");
    private static final Pattern SUPABASE_POOLER_HOST =
            Pattern.compile("^aws-\\d+-[a-z0-9-]+\\.pooler\\.supabase\\.com$");
    private static final Pattern SUPABASE_POOLER_USER =
            Pattern.compile("^([A-Za-z0-9_]+)\\.([a-z0-9]{20})$");

    /** Parámetros propios de clientes Node/Prisma que el driver JDBC no interpreta. */
    private static final Set<String> NON_JDBC_PARAMETERS = Set.of(
            "pgbouncer", "connection_limit", "pool_timeout", "statement_cache_size");

    private DataSourceUrlSupport() {
    }

    static Settings normalize(String rawUrl, String rawUsername, String rawPassword) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) {
            throw new ConfigurationException(
                    "No se configuró la conexión a PostgreSQL. Define SUPABASE_DB_URL "
                            + "(o SPRING_DATASOURCE_URL) con la cadena de conexión de Supabase. "
                            + "Formato recomendado: "
                            + "postgresql://postgres.<PROJECT_REF>:<PASSWORD>"
                            + "@aws-<N>-<REGION>.pooler.supabase.com:5432/postgres?sslmode=require");
        }

        String lower = url.toLowerCase(Locale.ROOT);
        boolean isPostgres = lower.startsWith("jdbc:postgresql://")
                || lower.startsWith("postgresql://")
                || lower.startsWith("postgres://");
        if (!isPostgres) {
            // Otros motores (por ejemplo H2 en el perfil de pruebas) no se transforman.
            return new Settings(url, blankToNull(rawUsername), nullToBlank(rawPassword),
                    null, -1, null, List.of());
        }

        String uriText = lower.startsWith("jdbc:") ? url.substring("jdbc:".length()) : url;
        URI uri;
        try {
            uri = new URI(uriText);
        } catch (URISyntaxException ex) {
            // No se adjunta la excepción original: su mensaje incluye la URL completa,
            // que puede contener la contraseña.
            throw new ConfigurationException(
                    "La URL de PostgreSQL no es válida. Si la contraseña contiene caracteres "
                            + "especiales (@, :, /, #, %) debes codificarla (URLEncoder) o usar "
                            + "SUPABASE_DB_PASSWORD por separado. No se muestra la URL para no "
                            + "exponer credenciales.");
        }

        if (uri.getRawFragment() != null) {
            throw new ConfigurationException(
                    "La URL de PostgreSQL contiene un fragmento (#). Normalmente indica que la "
                            + "contraseña tiene un carácter # sin codificar. Codifícala o usa "
                            + "SUPABASE_DB_PASSWORD por separado.");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new ConfigurationException(
                    "La URL de PostgreSQL no contiene un host válido. Copia la cadena completa "
                            + "desde Supabase -> Connect en lugar de escribirla a mano.");
        }
        host = host.toLowerCase(Locale.ROOT);

        int port = uri.getPort() == -1 ? DEFAULT_PORT : uri.getPort();
        if (port < 1 || port > 65535) {
            throw new ConfigurationException(
                    "El puerto de PostgreSQL (" + port + ") está fuera del rango válido.");
        }

        String database = extractDatabase(uri);
        Map<String, String> parameters = extractParameters(uri);

        String urlUser = null;
        String urlPassword = null;
        String rawUserInfo = uri.getRawUserInfo();
        if (rawUserInfo != null && !rawUserInfo.isBlank()) {
            int separator = rawUserInfo.indexOf(':');
            if (separator >= 0) {
                urlUser = percentDecode(rawUserInfo.substring(0, separator), "usuario");
                urlPassword = percentDecode(rawUserInfo.substring(separator + 1), "contraseña");
            } else {
                urlUser = percentDecode(rawUserInfo, "usuario");
            }
        }

        List<String> advisories = new ArrayList<>();
        String explicitUser = blankToNull(rawUsername);
        String explicitPassword = blankToNull(rawPassword);

        String username;
        String password;
        if (urlUser != null) {
            // Una URL completa es autoconsistente (host, usuario y contraseña salen del
            // mismo lugar); por eso sus credenciales tienen prioridad para evitar mezclas.
            username = urlUser;
            if (urlPassword != null) {
                password = urlPassword;
            } else {
                password = explicitPassword;
            }
            if (explicitUser != null && !explicitUser.equals(urlUser)) {
                advisories.add("La URL de conexión incluye el usuario '" + urlUser
                        + "' y además hay un usuario configurado por variable ('" + explicitUser
                        + "'). Se usará el de la URL; elimina la variable duplicada en Render "
                        + "para evitar credenciales mezcladas.");
            }
            if (urlPassword != null && explicitPassword != null
                    && !urlPassword.equals(explicitPassword)) {
                advisories.add("La URL de conexión incluye contraseña y además existe una "
                        + "contraseña configurada por variable. Se usará la de la URL; elimina "
                        + "la variable duplicada en Render para evitar credenciales mezcladas.");
            }
        } else {
            username = explicitUser;
            password = explicitPassword;
        }

        Matcher directMatcher = SUPABASE_DIRECT_HOST.matcher(host);
        boolean direct = directMatcher.matches();
        boolean pooler = SUPABASE_POOLER_HOST.matcher(host).matches();
        boolean supabase = host.endsWith(".supabase.co") || host.endsWith(".supabase.com");

        if (pooler) {
            if (port != SESSION_POOLER_PORT && port != TRANSACTION_POOLER_PORT) {
                throw new ConfigurationException(
                        "El host es el pooler compartido de Supabase, pero el puerto " + port
                                + " no es válido. Usa 5432 (Session pooler) o 6543 "
                                + "(Transaction pooler).");
            }
            if (username == null) {
                throw new ConfigurationException(
                        "El host es el pooler compartido de Supabase y falta el usuario. "
                                + "Configura SUPABASE_DB_USER como postgres.<PROJECT_REF> "
                                + "(por ejemplo postgres.abcdefghijklmnopqrst), tal como "
                                + "aparece en Supabase -> Connect -> Session pooler.");
            }
            if (!username.contains(".")) {
                throw new ConfigurationException(
                        "El host es el pooler compartido de Supabase, pero el usuario '"
                                + username + "' no incluye el PROJECT_REF. Usa el formato "
                                + "postgres.<PROJECT_REF>, por ejemplo "
                                + "postgres.abcdefghijklmnopqrst. Un usuario 'postgres' sin "
                                + "sufijo provoca el error (ENOTFOUND) tenant/user not found.");
            }
            if (!SUPABASE_POOLER_USER.matcher(username).matches()) {
                throw new ConfigurationException(
                        "El usuario '" + username + "' no tiene el formato requerido por el "
                                + "pooler de Supabase: postgres.<PROJECT_REF> (rol y referencia "
                                + "de 20 caracteres separados por un punto). Copia el usuario "
                                + "desde Supabase -> Connect -> Session pooler.");
            }
            if (port == TRANSACTION_POOLER_PORT) {
                advisories.add("Se detectó el Transaction pooler de Supabase (puerto 6543). "
                        + "Para Flyway e Hibernate se recomienda el Session pooler (puerto "
                        + "5432). Se añadió prepareThreshold=0 para evitar errores de "
                        + "sentencias preparadas.");
            }
        } else if (direct) {
            String projectRef = directMatcher.group(1);
            advisories.add("El host es una conexión directa de Supabase. En Render puede "
                    + "requerir IPv6 o el add-on IPv4; para un backend permanente se "
                    + "recomienda el Session pooler (puerto 5432).");
            if (username == null) {
                username = "postgres";
                advisories.add("No se configuró usuario para una conexión directa de Supabase; "
                        + "se usará 'postgres'.");
            } else if (username.contains(".")) {
                int separator = username.indexOf('.');
                String role = username.substring(0, separator);
                String suffix = username.substring(separator + 1);
                if ("postgres".equals(role) && projectRef.equals(suffix)) {
                    username = "postgres";
                    advisories.add("El host es una conexión directa de Supabase "
                            + "(db." + projectRef + ".supabase.co) y el usuario tenía el "
                            + "formato del pooler. Se normalizó a 'postgres', que es el "
                            + "usuario correcto para la conexión directa.");
                } else {
                    throw new ConfigurationException(
                            "Configuración incompatible: el host es la conexión directa "
                                    + "db." + projectRef + ".supabase.co, pero el usuario es '"
                                    + username + "'. La conexión directa usa 'postgres' sin "
                                    + "sufijo; el formato postgres.<PROJECT_REF> pertenece al "
                                    + "pooler. Copia host y usuario de la misma cadena en "
                                    + "Supabase -> Connect.");
                }
            }
        } else if (supabase && username == null) {
            throw new ConfigurationException(
                    "El host '" + host + "' es de Supabase y falta el usuario de PostgreSQL. "
                            + "Configura SUPABASE_DB_USER con el valor que muestra "
                            + "Supabase -> Connect.");
        }

        if (username == null) {
            throw new ConfigurationException(
                    "Falta el usuario de PostgreSQL. Configura SUPABASE_DB_USER "
                            + "(o SPRING_DATASOURCE_USERNAME).");
        }

        if (password == null) {
            advisories.add("No se configuró contraseña de PostgreSQL. Si la base la requiere, "
                    + "define SUPABASE_DB_PASSWORD (o inclúyela en la URL).");
        }

        if (supabase && !containsParameter(parameters, "sslmode")) {
            parameters.put("sslmode", "require");
        }
        if (port == TRANSACTION_POOLER_PORT
                && !containsParameter(parameters, "prepareThreshold")) {
            parameters.put("prepareThreshold", "0");
        }
        if (database.isBlank() && supabase) {
            database = "postgres";
        }

        String jdbcUrl = buildJdbcUrl(host, port, database, parameters);
        return new Settings(jdbcUrl, username, password, host, port, database, advisories);
    }

    private static String extractDatabase(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isBlank() || "/".equals(path)) {
            return "";
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }

    private static Map<String, String> extractParameters(URI uri) {
        Map<String, String> parameters = new LinkedHashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isBlank()) {
            return parameters;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isBlank()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String key = separator >= 0 ? pair.substring(0, separator) : pair;
            String value = separator >= 0 ? pair.substring(separator + 1) : "";
            String decodedKey = percentDecode(key, "parámetro").toLowerCase(Locale.ROOT);
            if (NON_JDBC_PARAMETERS.contains(decodedKey)) {
                continue;
            }
            parameters.put(key, value);
        }
        return parameters;
    }

    private static boolean containsParameter(Map<String, String> parameters, String name) {
        return parameters.keySet().stream()
                .anyMatch(key -> key.equalsIgnoreCase(name));
    }

    private static String buildJdbcUrl(String host, int port, String database,
                                       Map<String, String> parameters) {
        StringBuilder url = new StringBuilder(JDBC_PREFIX)
                .append(host).append(':').append(port);
        if (!database.isBlank()) {
            url.append('/').append(database);
        }
        if (!parameters.isEmpty()) {
            url.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : parameters.entrySet()) {
                if (!first) {
                    url.append('&');
                }
                first = false;
                url.append(entry.getKey());
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    url.append('=').append(entry.getValue());
                }
            }
        }
        return url.toString();
    }

    private static String percentDecode(String value, String field) {
        try {
            // '+' es literal en el userinfo de una URI, no un espacio.
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            // Igual que arriba: no se adjunta la causa para no filtrar el valor original.
            throw new ConfigurationException(
                    "El " + field + " de la URL de conexión contiene un escape % inválido. "
                            + "Copia la cadena desde Supabase o codifica el valor.");
        }
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String nullToBlank(String value) {
        return value == null ? "" : value;
    }

    record Settings(String jdbcUrl, String username, String password, String host,
                    int port, String database, List<String> advisories) {
    }

    static final class ConfigurationException extends RuntimeException {
        ConfigurationException(String message) {
            super(message);
        }
    }
}
