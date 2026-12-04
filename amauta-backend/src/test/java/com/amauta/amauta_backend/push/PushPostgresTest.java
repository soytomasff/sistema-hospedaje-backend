package com.amauta.amauta_backend.push;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "AMAUTA_PUSH_POSTGRES_QA", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55437/amauta_fcm_qa",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=amauta_qa",
    "spring.datasource.password=qa-emisor-aislado",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.sql.init.mode=never",
    "app.checkout.scheduler-enabled=false",
    "app.push.registry-enabled=true",
    "app.push.enabled=false"
})
class PushPostgresTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BCryptPasswordEncoder encoder;
    @Autowired JsonMapper json;
    @LocalServerPort int port;

    @Test
    void registroActualizacionCierreDeSesionYColaPersistente() throws Exception {
        assertEquals("amauta_fcm_qa", jdbc.queryForObject("select current_database()", String.class));
        long recepcion = usuario("recepcion-fcm-qa", "RECEPCIONISTA");
        usuario("admin-fcm-qa", "ADMINISTRADOR");
        var dispositivo = UUID.randomUUID();
        var vinculacion = UUID.randomUUID();
        String endpoint = "/api/check-out/push/" + dispositivo;
        var cliente = cliente();
        assertEquals(403, llamada(cliente, "PUT", endpoint, "{}", null).statusCode());
        String csrf = iniciar(cliente, "recepcion-fcm-qa");
        String token = "fcm-qa-instalacion-123456789";
        String alta = json.writeValueAsString(java.util.Map.of("vinculacion", vinculacion, "token", token));
        assertEquals(204, llamada(cliente, "PUT", endpoint, alta, csrf).statusCode());
        assertEquals(204, llamada(cliente, "PUT", endpoint, alta, csrf).statusCode());
        assertEquals(1L, jdbc.queryForObject("select count(*) from public.push_instalacion where usuario_id=?", Long.class, recepcion));
        assertEquals(204, llamada(cliente, "PUT", endpoint, alta.replace(token, token + "rotado"), csrf).statusCode());
        assertEquals(token + "rotado", jdbc.queryForObject("select token from public.push_instalacion where id=?", String.class, dispositivo));

        var momento = LocalDateTime.of(2026, 1, 1, 15, 0);
        long cuarto = jdbc.queryForObject("""
            insert into public.habitacion(numero,estado,limpieza_pendiente_desde)
            values ('QA-FCM','PENDIENTE DE LIMPIEZA',?) returning id
            """, Long.class, momento);
        long estadia = jdbc.queryForObject("insert into public.registro(habitacion_id) values (?) returning id", Long.class, cuarto);
        var tipos = java.util.List.of("SALIDA_PROXIMA", "SALIDA_HORA_ALCANZADA", "SALIDA_AUTOMATICA_REALIZADA",
                "SALIDA_AUTOMATICA_BLOQUEADA", "HABITACION_PENDIENTE_LIMPIEZA");
        for (String tipo : tipos) {
            aviso(estadia, cuarto, tipo, momento);
        }
        jdbc.update("insert into public.movimiento_estadia(tipo,momento,aviso_revision) values ('OTRO',localtimestamp,0)");
        assertEquals(5L, jdbc.queryForObject("select count(*) from public.push_envio where instalacion_id=?", Long.class, dispositivo));

        var emisor = mock(EnvioFirebase.class);
        when(emisor.enviar(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn(new EnvioFirebase.Resultado(true, false, 0));
        var despachador = new DespachadorPush(jdbc, emisor);
        despachador.enviarPendientes();
        despachador.enviarPendientes();
        for (String tipo : tipos) {
            verify(emisor).enviar(eq(token + "rotado"), anyLong(), eq(tipo), eq(vinculacion.toString()), longThat(ttl -> ttl > 0));
        }
        assertEquals(0L, jdbc.queryForObject("select count(*) from public.push_envio", Long.class));
        String reintento = "SALIDA_EN_30_MINUTOS";
        when(emisor.enviar(anyString(), anyLong(), eq(reintento), anyString(), anyLong()))
                .thenReturn(new EnvioFirebase.Resultado(false, false, 60));
        aviso(estadia, cuarto, reintento, momento);
        despachador.enviarPendientes();
        despachador.enviarPendientes();
        verify(emisor, times(1)).enviar(anyString(), anyLong(), eq(reintento), anyString(), anyLong());

        var otro = cliente();
        String csrfAdmin = iniciar(otro, "admin-fcm-qa");
        assertEquals(204, llamada(otro, "DELETE", endpoint, null, csrfAdmin).statusCode());
        assertEquals(1L, jdbc.queryForObject("select count(*) from public.push_instalacion where id=?", Long.class, dispositivo));
        assertEquals(204, llamada(cliente, "POST", "/api/usuarios/logout", "{}", csrf).statusCode());
        assertEquals(0L, jdbc.queryForObject("select count(*) from public.push_instalacion where id=?", Long.class, dispositivo));
        assertEquals(0L, jdbc.queryForObject("select count(*) from public.push_envio where instalacion_id=?", Long.class, dispositivo));
    }

    private void aviso(long estadia, long cuarto, String tipo, LocalDateTime momento) {
        jdbc.update("""
            insert into public.movimiento_estadia(registro_id,habitacion_id,tipo,momento,aviso_revision,salida_programada)
            values (?,?,?,?,0,timezone('America/Lima',now()) + interval '2 minutes')
            """, estadia, cuarto, tipo, momento);
    }

    private long usuario(String nombre, String rol) {
        return jdbc.queryForObject("insert into public.usuario(username,password,rol) values (?,?,?) returning id",
                Long.class, nombre, encoder.encode("amauta-fcm-qa"), rol);
    }

    private HttpClient cliente() {
        var cookies = new CookieManager(null, java.net.CookiePolicy.ACCEPT_ALL);
        return HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    private String iniciar(HttpClient cliente, String usuario) throws Exception {
        String csrf = json.readTree(llamada(cliente, "GET", "/api/usuarios/csrf", null, null).body()).get("token").asText();
        var response = llamada(cliente, "POST", "/api/usuarios/login",
                json.writeValueAsString(java.util.Map.of("username", usuario, "password", "amauta-fcm-qa")), csrf);
        assertEquals(200, response.statusCode());
        return csrf;
    }

    private HttpResponse<String> llamada(HttpClient cliente, String metodo, String ruta, String cuerpo, String csrf)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + ruta))
                .header("Content-Type", "application/json");
        if (csrf != null) request.header("X-XSRF-TOKEN", csrf);
        return cliente.send(request.method(metodo, cuerpo == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(cuerpo)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
