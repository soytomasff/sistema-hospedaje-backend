package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.Usuario;
import com.amauta.amauta_backend.repository.UsuarioRepository;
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

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties="spring.datasource.url=jdbc:h2:mem:auth_session;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
class AuthSessionHttpTest {
    @LocalServerPort int port;
    @Autowired UsuarioRepository users;
    @Autowired BCryptPasswordEncoder encoder;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    final JsonMapper json=JsonMapper.builder().build();
    final String password="isolated-session-test-password";

    @Test void anonymousAndExpiredCookiesDoNotAuthenticate() throws Exception {
        var client=HttpClient.newHttpClient();
        var anonymous=call(client,"GET","/me",null,null);
        assertEquals(401,anonymous.statusCode());
        assertFalse(anonymous.headers().allValues("Set-Cookie").stream().anyMatch(c->c.startsWith("JSESSIONID=")));
        var stale=client.send(HttpRequest.newBuilder(uri("/me")).header("Cookie","JSESSIONID=expired-session").GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(401,stale.statusCode());
    }

    @Test void loginCookieSurvivesReloadRotatesAndLogoutInvalidatesItForBothRoles() throws Exception {
        for(String role:new String[]{"ADMINISTRADOR","RECEPCIONISTA"}) {
            Usuario user=new Usuario();user.setUsername("session-"+UUID.randomUUID());user.setPassword(encoder.encode(password));user.setRol(role);users.save(user);
            var jar=new CookieManager(null,CookiePolicy.ACCEPT_ALL);
            var client=HttpClient.newBuilder().cookieHandler(jar).build();
            String token=csrf(client);
            String body="{\"username\":\""+user.getUsername()+"\",\"password\":\""+password+"\"}";
            assertEquals(403,call(client,"POST","/login",body,null).statusCode());
            var login=call(client,"POST","/login",body,token);
            assertEquals(200,login.statusCode(),login.body());
            assertTrue(login.headers().allValues("Set-Cookie").stream().anyMatch(c->c.startsWith("JSESSIONID=")&&c.toLowerCase().contains("httponly")));
            assertFalse(login.body().contains("password"));
            String oldCookie=jar.getCookieStore().getCookies().stream().filter(c->c.getName().equals("JSESSIONID")).findFirst().orElseThrow().getValue();
            var reloaded=HttpClient.newBuilder().cookieHandler(jar).build();
            for(int i=0;i<3;i++) {
                var me=call(reloaded,"GET","/me",null,null);
                assertEquals(200,me.statusCode(),me.body());
                assertEquals(role,json.readTree(me.body()).get("rol").asString());
                assertEquals(user.getUsername(),json.readTree(me.body()).get("username").asString());
                assertFalse(me.body().contains("password"));
            }
            assertEquals(401,call(HttpClient.newHttpClient(),"GET","/me",null,null).statusCode());
            assertEquals(200,call(client,"POST","/login",body,csrf(client)).statusCode());
            var invalidated=HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("/me")).header("Cookie","JSESSIONID="+oldCookie).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(401,invalidated.statusCode());
            assertEquals(204,call(client,"POST","/logout","{}",csrf(client)).statusCode());
            assertEquals(401,call(reloaded,"GET","/me",null,null).statusCode());
        }
    }

    @Test void equipmentListsFortyIsolatedRoomsWithNullableTermaForBothRoles() throws Exception {
        jdbc.execute("CREATE TABLE catalogo_item_habitacion (id BIGINT PRIMARY KEY, nombre VARCHAR(80))");
        jdbc.execute("CREATE TABLE habitacion_item (habitacion_id BIGINT, item_id BIGINT, cantidad INTEGER)");
        jdbc.execute("CREATE TABLE habitacion_servicio (habitacion_id BIGINT PRIMARY KEY, terma BOOLEAN, "
                + "cable BOOLEAN, wifi BOOLEAN, ducha_caliente BOOLEAN, tipo_bano VARCHAR(30), "
                + "ventilador BOOLEAN, tv_smart BOOLEAN, aire_acondicionado BOOLEAN, observacion VARCHAR(300))");
        for (int number = 201; number <= 240; number++) {
            jdbc.update("INSERT INTO habitacion (codigo, numero, tipo) VALUES (?, ?, ?)",
                    "isolated-" + number, String.valueOf(number), "DOBLE");
        }
        jdbc.update("INSERT INTO habitacion_servicio (habitacion_id, terma) SELECT id, TRUE FROM habitacion WHERE numero = '202'");
        jdbc.update("INSERT INTO habitacion_servicio (habitacion_id, terma) SELECT id, FALSE FROM habitacion WHERE numero = '203'");
        jdbc.update("INSERT INTO catalogo_item_habitacion (id, nombre) VALUES (1, 'Toalla')");
        jdbc.update("INSERT INTO habitacion_item (habitacion_id, item_id, cantidad) SELECT id, 1, 8 FROM habitacion WHERE numero = '204'");

        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/equipamiento-habitaciones")).GET().build();
        var handler = HttpResponse.BodyHandlers.ofString();
        assertEquals(401, HttpClient.newHttpClient().send(request, handler).statusCode());
        for (String role : new String[]{"ADMINISTRADOR", "RECEPCIONISTA"}) {
            Usuario user = new Usuario();
            user.setUsername("equipment-" + UUID.randomUUID());
            user.setPassword(encoder.encode(password));
            user.setRol(role);
            user.setNombreCompleto("Perfil aislado de " + role);
            users.save(user);
            var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
            String body = json.writeValueAsString(java.util.Map.of("username", user.getUsername(), "password", password));
            assertEquals(200, call(client, "POST", "/login", body, csrf(client)).statusCode());
            assertEquals(user.getNombreCompleto(), json.readTree(call(client, "GET", "/me", null, null).body()).get("nombreCompleto").asString());
            var response = client.send(request, handler);
            assertEquals(200, response.statusCode(), response.body());
            var rooms = json.readTree(response.body());
            assertEquals(40, rooms.size());
            assertEquals("202", rooms.get(1).get("habitacion").asString());
            assertTrue(rooms.get(1).get("terma").booleanValue());
            assertEquals(0, rooms.get(1).get("tv").intValue());
            assertEquals("203", rooms.get(2).get("habitacion").asString());
            assertTrue(rooms.get(2).get("terma").isBoolean());
            assertFalse(rooms.get(2).get("terma").booleanValue());
            assertTrue(rooms.get(3).get("terma").isNull());
            assertEquals(8, rooms.get(3).get("toalla").intValue());
        }
    }

    @Test void credentialedCorsKeepsMeProtected() throws Exception {
        var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri("/me"))
            .header("Origin","http://localhost:4200").header("Access-Control-Request-Method","GET")
            .method("OPTIONS",HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());
        assertEquals("http://localhost:4200",response.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals("true",response.headers().firstValue("Access-Control-Allow-Credentials").orElse(""));
        assertEquals(401,call(HttpClient.newHttpClient(),"GET","/me",null,null).statusCode());
    }
    URI uri(String path){return URI.create("http://localhost:"+port+"/api/usuarios"+path);}
    String csrf(HttpClient client)throws Exception{return json.readTree(call(client,"GET","/csrf",null,null).body()).get("token").asString();}
    HttpResponse<String> call(HttpClient client,String method,String path,String body,String token)throws Exception {
        var builder=HttpRequest.newBuilder(uri(path));
        if(token!=null)builder.header("X-XSRF-TOKEN",token);
        if(body!=null)builder.header("Content-Type","application/json");
        return client.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
}

