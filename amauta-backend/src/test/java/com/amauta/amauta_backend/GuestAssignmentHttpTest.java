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
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Uses real HTTP, cookies, CSRF and database transactions. Only disposable test databases. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties="spring.datasource.url=jdbc:h2:mem:guest_assignment;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
class GuestAssignmentHttpTest {
    @LocalServerPort int port;
    @Autowired UsuarioRepository users;
    @Autowired HuespedRepository guests;
    @Autowired HabitacionRepository rooms;
    @Autowired RegistroRepository stays;
    @Autowired ReservaRepository reservations;
    @Autowired BCryptPasswordEncoder encoder;
    final JsonMapper json = JsonMapper.builder().build();
    record Session(HttpClient client, String token) { }
    HttpResponse<String> call(Session session, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if (session.token()!=null) request.header("X-XSRF-TOKEN",session.token());
        if (body!=null) request.header("Content-Type","application/json");
        return session.client().send(request.method(method,body==null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    Session login(String role) throws Exception {
        Usuario user=new Usuario();user.setUsername("assign-"+UUID.randomUUID());
        user.setPassword(encoder.encode("isolated-assignment-password"));user.setRol(role);users.save(user);
        var client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        Session anonymous=new Session(client,null);
        String token=json.readTree(call(anonymous,"GET","/api/usuarios/csrf",null).body()).get("token").asString();
        assertEquals(200,call(new Session(client,token),"POST","/api/usuarios/login",
            "{\"username\":\""+user.getUsername()+"\",\"password\":\"isolated-assignment-password\"}").statusCode());
        token=json.readTree(call(anonymous,"GET","/api/usuarios/csrf",null).body()).get("token").asString();
        return new Session(client,token);
    }
    Huesped guest() {
        Huesped guest=new Huesped();guest.setNombre("Huesped");guest.setApellido("Asignacion QA");
        guest.setDni("QA-"+UUID.randomUUID());return guests.save(guest);
    }
    Habitacion room() {
        Habitacion room=new Habitacion();room.setCodigo("ASSIGN-"+UUID.randomUUID());
        room.setNumero("QA-"+UUID.randomUUID());room.setTipo("SIMPLE");room.setCapacidad(1);
        room.setPrecio(new BigDecimal("100.00"));room.setEstado("LIBRE");return rooms.save(room);
    }
    String entry(Huesped guest,Habitacion room,String extra) {
        LocalDateTime now=LocalDateTime.now(ZoneId.of("America/Lima")).minusMinutes(1).withSecond(0).withNano(0);
        return "{\"huespedId\":"+guest.getId()+",\"habitacionId\":"+room.getId()+",\"fechaIngreso\":\""+now.toLocalDate()
            +"\",\"horaIngreso\":\""+now.toLocalTime()+"\",\"salidaPrevista\":\""+now.plusDays(3)+"\""+extra+"}";
    }
    @Test void customRateCheckInPreservesGuestIdentityAndRejectsADuplicateForBothRoles() throws Exception {
        for(String role:new String[]{"ADMINISTRADOR","RECEPCIONISTA"}) {
            Session session=login(role);Huesped guest=guest();Habitacion room=room(),second=room();long count=guests.count();
            var response=call(session,"POST","/api/recepcion/check-in",entry(guest,room,",\"precio\":80,\"observacionPrecio\":\"Convenio QA\""));
            assertEquals(200,response.statusCode(),response.body());var saved=json.readTree(response.body());
            assertEquals(guest.getId().longValue(),saved.get("huespedId").asLong());
            assertEquals(80.0,saved.get("precio").asDouble(),0.001);
            assertEquals(count,guests.count());assertEquals("OCUPADO",rooms.findById(room.getId()).orElseThrow().getEstado());
            assertEquals(409,call(session,"POST","/api/recepcion/check-in",entry(guest,second,",\"precio\":70,\"observacionPrecio\":\"QA\"" )).statusCode());
            assertEquals("LIBRE",rooms.findById(second.getId()).orElseThrow().getEstado());
        }
    }
    @Test void existingReservationIsConsumedOnceWithoutCreatingAnotherReservationOrGuest() throws Exception {
        for(String role:new String[]{"ADMINISTRADOR","RECEPCIONISTA"}) {
            Session session=login(role);Huesped guest=guest();Habitacion room=room();
            Reserva reservation=new Reserva();reservation.setHuesped(guest);reservation.setHabitacion(room);
            reservation.setEstado("CONFIRMADO");reservation.setFechaIngreso(LocalDate.now(ZoneId.of("America/Lima")));
            reservation.setFechaSalida(reservation.getFechaIngreso().plusDays(3));reservation=reservations.save(reservation);
            long guestCount=guests.count(),reservationCount=reservations.count();
            assertEquals(409,call(session,"POST","/api/recepcion/check-in",entry(guest,room,"")).statusCode());
            String extra=",\"reservaId\":"+reservation.getId();
            assertEquals(400,call(session,"POST","/api/recepcion/check-in",entry(guest,room,extra+",\"precio\":70")).statusCode());
            var response=call(session,"POST","/api/recepcion/check-in",entry(guest,room,extra));
            assertEquals(200,response.statusCode(),response.body());
            assertEquals("INGRESADO",reservations.findById(reservation.getId()).orElseThrow().getEstado());
            assertEquals(guestCount,guests.count());assertEquals(reservationCount,reservations.count());
            assertEquals(409,call(session,"POST","/api/recepcion/check-in",entry(guest,room,extra)).statusCode());
        }
    }
    @Test void unavailableRoomAndInvalidCustomPriceDoNotCreateAStay() throws Exception {
        Session session=login("RECEPCIONISTA");Huesped guest=guest();Habitacion room=room();long count=stays.count();
        room.setEstado("MANTENIMIENTO");rooms.save(room);
        assertEquals(409,call(session,"POST","/api/recepcion/check-in",entry(guest,room,"")).statusCode());
        room.setEstado("LIBRE");rooms.save(room);
        assertEquals(400,call(session,"POST","/api/recepcion/check-in",entry(guest,room,",\"precio\":80")).statusCode());
        assertEquals(count,stays.count());assertEquals("LIBRE",rooms.findById(room.getId()).orElseThrow().getEstado());
    }
    @Test void directCheckInCannotTakeARoomReservedForAnotherGuest() throws Exception {
        Session session=login("RECEPCIONISTA");Huesped reservedGuest=guest(),walkIn=guest();Habitacion room=room();
        Reserva reservation=new Reserva();reservation.setHuesped(reservedGuest);reservation.setHabitacion(room);
        reservation.setEstado("RESERVADO");reservation.setFechaIngreso(LocalDate.now(ZoneId.of("America/Lima")).plusDays(1));
        reservation.setFechaSalida(reservation.getFechaIngreso().plusDays(2));reservation=reservations.save(reservation);
        long count=stays.count();
        assertEquals(409,call(session,"POST","/api/recepcion/check-in",entry(walkIn,room,"")).statusCode());
        assertEquals(count,stays.count());assertEquals("LIBRE",rooms.findById(room.getId()).orElseThrow().getEstado());
        assertEquals("RESERVADO",reservations.findById(reservation.getId()).orElseThrow().getEstado());
    }
    @Test void simultaneousAssignmentsOfTheSameGuestCreateOnlyOneStay() throws Exception {
        Session session=login("RECEPCIONISTA");Huesped guest=guest();Habitacion first=room(),second=room();
        long before=stays.count();var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try {
            var a=pool.submit(()->{start.await();return call(session,"POST","/api/recepcion/check-in",entry(guest,first,"")).statusCode();});
            var b=pool.submit(()->{start.await();return call(session,"POST","/api/recepcion/check-in",entry(guest,second,"")).statusCode();});
            start.countDown();java.util.List<Integer> codes=new java.util.ArrayList<>(java.util.List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS)));
            java.util.Collections.sort(codes);assertEquals(java.util.List.of(200,409),codes);assertEquals(before+1,stays.count());
        } finally {pool.shutdownNow();}
    }
    @Test void simultaneousAssignmentsOfOneRoomCannotOverbookIt() throws Exception {
        Session session=login("ADMINISTRADOR");Huesped first=guest(),second=guest();Habitacion room=room();
        long before=stays.count();var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try {
            var a=pool.submit(()->{start.await();return call(session,"POST","/api/recepcion/check-in",entry(first,room,"")).statusCode();});
            var b=pool.submit(()->{start.await();return call(session,"POST","/api/recepcion/check-in",entry(second,room,"")).statusCode();});
            start.countDown();java.util.List<Integer> codes=new java.util.ArrayList<>(java.util.List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS)));
            java.util.Collections.sort(codes);assertEquals(java.util.List.of(200,409),codes);assertEquals(before+1,stays.count());
        } finally {pool.shutdownNow();}
    }
}
