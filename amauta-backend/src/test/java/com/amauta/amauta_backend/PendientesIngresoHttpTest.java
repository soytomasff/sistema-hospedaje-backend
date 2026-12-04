package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.Habitacion;
import com.amauta.amauta_backend.entity.Huesped;
import com.amauta.amauta_backend.entity.Reserva;
import com.amauta.amauta_backend.entity.Usuario;
import com.amauta.amauta_backend.repository.HabitacionRepository;
import com.amauta.amauta_backend.repository.HuespedRepository;
import com.amauta.amauta_backend.repository.ReservaRepository;
import com.amauta.amauta_backend.repository.UsuarioRepository;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:pendientes_ingreso;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
class PendientesIngresoHttpTest {
    @LocalServerPort int port;
    @Autowired UsuarioRepository usuarios;
    @Autowired HuespedRepository huespedes;
    @Autowired HabitacionRepository habitaciones;
    @Autowired ReservaRepository reservas;
    @Autowired Reloj reloj;
    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private String token;

    @Test void altasDeLimaDniReservasYEntradasConcurrentes() throws Exception {
        Usuario user = new Usuario();
        user.setUsername("pendientes-qa");
        user.setPassword("clave-qa");
        user.setRol("RECEPCIONISTA");
        usuarios.save(user);
        token = get("/api/usuarios/csrf").get("token").asString();
        assertEquals(200, send("POST", "/api/usuarios/login",
                "{\"username\":\"pendientes-qa\",\"password\":\"clave-qa\"}").statusCode());

        var anterior = alta("90000001");
        var historico = new Huesped();
        historico.setNombre("Visita"); historico.setApellido("Anterior"); historico.setDni("90000002");
        huespedes.save(historico);
        var roomA = habitacion("901");
        var roomB = habitacion("902");
        var reserva = reserva(historico, habitacion("903"), "CONFIRMADO");
        reserva(anterior, habitacion("904"), "CANCELADO");
        assertEquals("2026-11-30", get("/api/recepcion/pendientes").get("fecha").asString());

        reloj.instante = Instant.parse("2026-12-01T05:00:00Z");
        var nueva = alta("90000003");
        var pendientes = get("/api/recepcion/pendientes");
        assertEquals("2026-12-01", pendientes.get("fecha").asString());
        assertEquals(1, pendientes.get("huespedes").size());
        assertEquals(nueva.getId(), pendientes.get("huespedes").get(0).get("id").asLong());
        assertEquals(1, pendientes.get("reservas").size());
        assertEquals(reserva.getId(), pendientes.get("reservas").get(0).get("id").asLong());
        assertEquals(anterior.getId(), get("/api/recepcion/huespedes/dni/90000001").get("id").asLong());

        var primera = client.sendAsync(request("POST", "/api/registros", entrada(nueva, roomA, null)),
                HttpResponse.BodyHandlers.ofString());
        var segunda = client.sendAsync(request("POST", "/api/recepcion/check-in", entrada(nueva, roomB, null)),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(List.of(200, 409), java.util.stream.Stream.of(
                primera.get().statusCode(), segunda.get().statusCode()).sorted().toList());
        assertEquals(409, send("GET", "/api/recepcion/huespedes/dni/90000003", null).statusCode());
        assertTrue(get("/api/recepcion/pendientes").get("huespedes").isEmpty());

        var estadia = java.util.stream.Stream.of(primera.join(), segunda.join())
                .filter(result -> result.statusCode() == 200).findFirst().orElseThrow();
        long ingresadaId = json.readTree(estadia.body()).get("id").asLong();
        assertEquals(200, send("POST", "/api/check-out/estadias/" + ingresadaId + "/confirmar",
                "{\"salidaReal\":null}").statusCode());
        assertTrue(get("/api/recepcion/pendientes").get("huespedes").isEmpty());
        assertEquals(409, send("GET", "/api/recepcion/huespedes/dni/90000003", null).statusCode());

        String desdeReserva = entrada(historico, reserva.getHabitacion(), reserva.getId());
        assertEquals(200, send("POST", "/api/recepcion/check-in", desdeReserva).statusCode());
        assertEquals(409, send("POST", "/api/recepcion/check-in", desdeReserva).statusCode());
        assertEquals("INGRESADO", reservas.findById(reserva.getId()).orElseThrow().getEstado());
        assertTrue(get("/api/recepcion/pendientes").get("reservas").isEmpty());
        assertEquals(3, get("/api/huespedes").size());
    }

    private Huesped alta(String dni) throws Exception {
        var response = send("POST", "/api/huespedes",
                "{\"nombre\":\"Alta\",\"apellido\":\"QA\",\"dni\":\"" + dni
                + "\",\"fechaAlta\":\"2020-01-01\"}");
        assertEquals(200, response.statusCode(), response.body());
        return huespedes.findByDni(dni).orElseThrow();
    }

    private Habitacion habitacion(String numero) {
        var room = new Habitacion();
        room.setCodigo("PEND-" + numero); room.setNumero(numero);
        room.setTipo("SIMPLE"); room.setCapacidad(1); room.setEstado("LIBRE");
        room.setPrecio(new BigDecimal("90"));
        return habitaciones.save(room);
    }

    private Reserva reserva(Huesped guest, Habitacion room, String estado) {
        var reserva = new Reserva();
        reserva.setHuesped(guest); reserva.setHabitacion(room); reserva.setEstado(estado);
        reserva.setFechaReserva(LocalDate.of(2026, 11, 29).atStartOfDay());
        reserva.setFechaIngreso(LocalDate.of(2026, 12, 1));
        reserva.setFechaSalida(LocalDate.of(2026, 12, 2));
        return reservas.save(reserva);
    }

    private String entrada(Huesped guest, Habitacion room, Long reservaId) {
        return "{\"huespedId\":" + guest.getId() + ",\"habitacionId\":" + room.getId()
                + ",\"fechaIngreso\":\"2026-12-01\",\"horaIngreso\":\"00:00\""
                + (reservaId == null ? "" : ",\"reservaId\":" + reservaId) + "}";
    }

    private JsonNode get(String path) throws Exception {
        var response = send("GET", path, null);
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        return client.send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String method, String path, String body) {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) builder.header("X-XSRF-TOKEN", token);
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    @TestConfiguration
    static class Configuracion {
        @Bean @Primary Reloj relojPendientes() { return new Reloj(); }
    }

    static class Reloj extends Clock {
        volatile Instant instante = Instant.parse("2026-12-01T04:59:59Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instante, zone); }
        @Override public Instant instant() { return instante; }
    }
}
