package com.amauta.amauta_backend.push;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.push.enabled", havingValue = "true")
class EnvioFirebase {
    private final GoogleCredentials credentials;
    private final URI endpoint;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    EnvioFirebase(@Value("${app.push.credentials}") String file,
            @Value("${app.push.project}") String project) throws IOException {
        if (!project.matches("[a-z][a-z0-9-]{5,29}")) throw new IllegalArgumentException("Proyecto FCM inválido");
        try (var input = Files.newInputStream(Path.of(file))) {
            var account = ServiceAccountCredentials.fromStream(input);
            if (!project.equals(account.getProjectId())) throw new IllegalArgumentException("Credencial de otro proyecto FCM");
            credentials = account.createScoped("https://www.googleapis.com/auth/firebase.messaging");
        }
        endpoint = URI.create("https://fcm.googleapis.com/v1/projects/" + project + "/messages:send");
    }

    record Resultado(boolean enviado, boolean revocado, long reintentarSegundos) {}

    Resultado enviar(String token, long aviso, String tipo, String vinculacion, long ttl)
            throws IOException, InterruptedException {
        credentials.refreshIfExpired();
        var data = Map.of("aviso", Long.toString(aviso), "tipo", tipo, "vinculacion", vinculacion);
        var android = Map.of("priority", "HIGH", "ttl", ttl + "s");
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + credentials.getAccessToken().getTokenValue())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        Map.of("message", Map.of("token", token, "data", data, "android", android)))))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status == 200) return new Resultado(true, false, 0);
        if (status == 404) {
            for (var detail : json.readTree(response.body()).path("error").path("details")) {
                if ("UNREGISTERED".equals(detail.path("errorCode").asText()))
                    return new Resultado(false, true, 0);
            }
        }
        if (status == 429 || status >= 500) {
            return new Resultado(false, false, response.headers().firstValue("Retry-After")
                    .map(EnvioFirebase::segundos).orElse(60L));
        }
        return new Resultado(false, false, 0);
    }

    private static long segundos(String valor) {
        try {
            return Math.max(60, Long.parseLong(valor));
        } catch (NumberFormatException error) {
            try {
                return Math.max(60, Duration.between(ZonedDateTime.now(),
                        ZonedDateTime.parse(valor, DateTimeFormatter.RFC_1123_DATE_TIME)).toSeconds());
            } catch (java.time.format.DateTimeParseException fechaInvalida) {
                return 60;
            }
        }
    }
}
