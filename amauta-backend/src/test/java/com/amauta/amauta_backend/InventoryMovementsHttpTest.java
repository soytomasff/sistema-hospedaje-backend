package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.*;
import com.amauta.amauta_backend.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;
import java.net.*;
import java.net.http.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP/session/JSON tests against disposable H2, never the operating database. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties="spring.datasource.url=jdbc:h2:mem:movement_http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
class InventoryMovementsHttpTest {
    @LocalServerPort int port;
    @Autowired UsuarioRepository users;
    @Autowired ProductoRepository products;
    @Autowired BCryptPasswordEncoder encoder;
    final JsonMapper json = JsonMapper.builder().build();
    record Session(HttpClient client, String token) { }

    HttpResponse<String> call(HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) builder.header("X-XSRF-TOKEN", token);
        if (body != null) builder.header("Content-Type", "application/json");
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    Session login(String role) throws Exception {
        Usuario user = new Usuario(); user.setUsername("movement-" + UUID.randomUUID());
        user.setPassword(encoder.encode("isolated-test-password")); user.setRol(role); users.save(user);
        var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        String token = json.readTree(call(client, "GET", "/api/usuarios/csrf", null, null).body()).get("token").asString();
        assertEquals(200, call(client, "POST", "/api/usuarios/login",
                "{\"username\":\"" + user.getUsername() + "\",\"password\":\"isolated-test-password\"}", token).statusCode());
        token = json.readTree(call(client, "GET", "/api/usuarios/csrf", null, null).body()).get("token").asString();
        return new Session(client, token);
    }
    Producto product(int stock) {
        Producto product = new Producto(); product.setCodigo("HTTP-" + UUID.randomUUID());
        product.setNombre("Producto de prueba aislada"); product.setStock(stock);
        return products.save(product);
    }
    String body(Producto product, String type, int quantity) {
        return "{\"producto\":{\"id\":" + product.getId() + "},\"tipoMovimiento\":\"" + type
                + "\",\"cantidad\":" + quantity + ",\"observacion\":\"Prueba aislada\"}";
    }
    @Test void bothRolesReadRealSerializedProductsAndAppendMovements() throws Exception {
        for (String role : new String[]{"ADMINISTRADOR", "RECEPCIONISTA"}) {
            Session session = login(role); Producto product = product(10);
            for (String type : new String[]{"ENTRADA", "SALIDA", "DANADO", "EXTRAVIADO"}) {
                var response = call(session.client(), "POST", "/api/movimientos", body(product, type, 1), session.token());
                assertEquals(200, response.statusCode(), response.body());
                var movement = json.readTree(response.body());
                assertEquals(type, movement.get("tipoMovimiento").asString());
                assertEquals(product.getId().longValue(), movement.get("producto").get("id").asLong());
                assertNotNull(movement.get("fecha"));
            }
            var response = call(session.client(), "GET", "/api/movimientos", null, null);
            assertEquals(200, response.statusCode(), response.body());
            assertTrue(json.readTree(response.body()).isArray());
            assertTrue(response.body().contains(product.getCodigo()));
            assertEquals(8, products.findById(product.getId()).orElseThrow().getStock());
        }
    }
    @Test void invalidMovementsCannotChangeStockOrOverwriteHistory() throws Exception {
        Session session = login("RECEPCIONISTA"); Producto product = product(3);
        for (String invalid : new String[]{body(product, "SALIDA", 4), body(product, "INVALIDO", 1),
                body(product, "ENTRADA", 0), "{\"id\":1," + body(product, "ENTRADA", 1).substring(1)}) {
            var response = call(session.client(), "POST", "/api/movimientos", invalid, session.token());
            assertEquals(400, response.statusCode(), response.body());
            assertNotNull(json.readTree(response.body()).get("message"));
            assertEquals(3, products.findById(product.getId()).orElseThrow().getStock());
        }
        Producto full = product(Integer.MAX_VALUE);
        assertEquals(400, call(session.client(), "POST", "/api/movimientos", body(full, "ENTRADA", 1), session.token()).statusCode());
        assertEquals(Integer.MAX_VALUE, products.findById(full.getId()).orElseThrow().getStock());
    }
    @Test void missingSessionAndMissingCsrfRemainProtected() throws Exception {
        assertEquals(401, call(HttpClient.newHttpClient(), "GET", "/api/movimientos", null, null).statusCode());
        Session session = login("RECEPCIONISTA"); Producto product = product(3);
        assertEquals(403, call(session.client(), "POST", "/api/movimientos", body(product, "ENTRADA", 1), null).statusCode());
        assertEquals(3, products.findById(product.getId()).orElseThrow().getStock());
    }
}
