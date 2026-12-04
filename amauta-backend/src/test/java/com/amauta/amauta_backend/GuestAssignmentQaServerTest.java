package com.amauta.amauta_backend;

import com.amauta.amauta_backend.entity.*;
import com.amauta.amauta_backend.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;

/** Opt-in real backend for Android UI checks, hardwired to disposable PostgreSQL only. */
@EnabledIfEnvironmentVariable(named="AMAUTA_GUEST_QA_SERVER",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.DEFINED_PORT)
@TestPropertySource(properties={
    "server.port=18081",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/mini_inventory_qa",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=inventory_qa",
    "spring.datasource.password=isolated-unused-password",
    "spring.jpa.hibernate.ddl-auto=update"
})
class GuestAssignmentQaServerTest {
    @Autowired UsuarioRepository users;
    @Autowired HuespedRepository guests;
    @Autowired HabitacionRepository rooms;
    @Autowired ReservaRepository reservations;
    @Autowired BCryptPasswordEncoder encoder;
    @Test void hostDisposableAssignmentFixtures() throws Exception {
        Path stop=Path.of(System.getProperty("amauta.qa.stopFile"));
        Usuario user=users.findByUsername("guest-assignment-qa").orElseGet(Usuario::new);
        user.setUsername("guest-assignment-qa");user.setPassword(encoder.encode("isolated-guest-assignment-password"));
        user.setRol("RECEPCIONISTA");users.save(user);
        String suffix=Long.toString(System.currentTimeMillis(),36);
        for(String kind:new String[]{"D","R"}) {
            Huesped guest=new Huesped();guest.setNombre("QA E2E "+kind);guest.setApellido(suffix);
            guest.setDni("QAE2E"+kind+suffix);guest=guests.save(guest);
            Habitacion room=new Habitacion();room.setCodigo("QA-E2E-"+kind+"-"+suffix);room.setNumero("QA"+kind+suffix);
            room.setTipo("SIMPLE");room.setCapacidad(1);room.setPrecio(new BigDecimal("90"));room.setEstado("LIBRE");room=rooms.save(room);
            if(kind.equals("R")) {
                Reserva reservation=new Reserva();reservation.setHuesped(guest);reservation.setHabitacion(room);reservation.setEstado("CONFIRMADO");
                reservation.setFechaIngreso(LocalDate.now(ZoneId.of("America/Lima")));
                reservation.setFechaSalida(reservation.getFechaIngreso().plusDays(2));reservations.save(reservation);
            }
        }
        System.out.println("AMAUTA_GUEST_QA_READY: 18081 / mini_inventory_qa / suffix="+suffix);
        long deadline=System.currentTimeMillis()+1800000;
        while(!Files.exists(stop)&&System.currentTimeMillis()<deadline)Thread.sleep(500);
        if(!Files.exists(stop))throw new AssertionError("QA host timed out waiting for Android clients");
    }
}
