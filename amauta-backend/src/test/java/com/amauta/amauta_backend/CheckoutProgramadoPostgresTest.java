package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.Usuario;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Runs the checkout regression and new cases only against the dedicated QA cluster. */
@EnabledIfEnvironmentVariable(named = "AMAUTA_CHECKOUT_POSTGRES_QA", matches = "true")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55434/checkout_amauta_qa",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=checkout_qa",
    "spring.datasource.password=solo-qa-trust",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.sql.init.mode=never"
})
class CheckoutProgramadoPostgresTest extends CheckoutFlowTest {
    @Override
    List<String> rolesDePrueba() {
        return List.of("RECEPCIONISTA", "ADMINISTRADOR");
    }

    @Test
    void postgresRechazaRolesFueraDelEsquemaOperativo() {
        Usuario usuario = new Usuario();
        usuario.setUsername("rol-no-admitido");
        usuario.setPassword("test-only-password");
        usuario.setRol("LIMPIEZA");

        assertThrows(DataIntegrityViolationException.class, () -> usuarios.saveAndFlush(usuario));
    }
}
