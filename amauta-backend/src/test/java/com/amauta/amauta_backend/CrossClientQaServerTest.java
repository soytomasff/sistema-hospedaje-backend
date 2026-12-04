package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.Usuario;
import com.amauta.amauta_backend.repository.UsuarioRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import java.nio.file.*;

/** Opt-in host for the actual Angular and Android clients, bound to disposable PostgreSQL only. */
@EnabledIfEnvironmentVariable(named="AMAUTA_QA_SERVER", matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties={
    "server.port=18081",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/mini_inventory_qa",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=inventory_qa",
    "spring.datasource.password=isolated-unused-password",
    "spring.jpa.hibernate.ddl-auto=update"
})
@Sql("/mini-inventory-test.sql")
class CrossClientQaServerTest {
    @Autowired UsuarioRepository users;
    @Autowired BCryptPasswordEncoder encoder;
    @Test void hostDisposableQaUntilClientsFinish() throws Exception {
        Path stop = Path.of(System.getProperty("amauta.qa.stopFile"));
        Usuario user = users.findByUsername("inventory-crossclient-qa").orElseGet(Usuario::new);
        user.setUsername("inventory-crossclient-qa");
        user.setPassword(encoder.encode("isolated-crossclient-password")); user.setRol("ADMINISTRADOR");
        users.save(user);
        System.out.println("AMAUTA_QA_READY: Spring Boot 18081 / PostgreSQL 55432 / mini_inventory_qa");
        long deadline = System.currentTimeMillis() + 1800000;
        while (!Files.exists(stop) && System.currentTimeMillis() < deadline) Thread.sleep(500);
        if (!Files.exists(stop)) throw new AssertionError("QA host timeout; clients did not finish within thirty minutes");
    }
}
