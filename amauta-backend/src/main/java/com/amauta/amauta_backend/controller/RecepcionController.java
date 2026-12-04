package com.amauta.amauta_backend.controller;

import com.amauta.amauta_backend.entity.Huesped;
import com.amauta.amauta_backend.entity.Registro;
import com.amauta.amauta_backend.entity.Reserva;
import com.amauta.amauta_backend.service.RecepcionService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

@RestController
@RequestMapping("/api/recepcion")
@PreAuthorize("@permisosEstadia.recepcion()")
public class RecepcionController {
    public record Entrada(Long huespedId, Long habitacionId, LocalDate fechaIngreso,
                          LocalTime horaIngreso, Long reservaId, java.time.LocalDateTime salidaPrevista,
                          java.math.BigDecimal precio, String observacionPrecio,
                          Boolean salidaAutomatica, Integer avisoSalidaMinutos) {
        public Entrada(Long huespedId, Long habitacionId, LocalDate fechaIngreso,
                       LocalTime horaIngreso, Long reservaId, java.time.LocalDateTime salidaPrevista,
                       java.math.BigDecimal precio, String observacionPrecio) {
            this(huespedId, habitacionId, fechaIngreso, horaIngreso, reservaId, salidaPrevista,
                    precio, observacionPrecio, null, null);
        }
        public Entrada(Long huespedId, Long habitacionId, LocalDate fechaIngreso,
                       LocalTime horaIngreso, Long reservaId, java.time.LocalDateTime salidaPrevista) {
            this(huespedId, habitacionId, fechaIngreso, horaIngreso, reservaId, salidaPrevista, null, null);
        }
        public Entrada(Long huespedId, Long habitacionId, LocalDate fechaIngreso,
                       LocalTime horaIngreso, Long reservaId) {
            this(huespedId, habitacionId, fechaIngreso, horaIngreso, reservaId, null);
        }
    }

    public record Pendientes(LocalDate fecha, List<Huesped> huespedes, List<Reserva> reservas) {}

    private final RecepcionService service;
    public RecepcionController(RecepcionService service) { this.service = service; }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<java.util.Map<String, String>> errorDeRecepcion(
            org.springframework.web.server.ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode())
                .body(java.util.Map.of("message", java.util.Objects.toString(error.getReason(), "No se pudo completar la operaci?n de recepci?n.")));
    }

    @GetMapping("/pendientes")
    public ResponseEntity<Pendientes> pendientes() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.pendientes());
    }

    @GetMapping("/huespedes/dni/{dni}")
    public ResponseEntity<Huesped> buscarHuespedDisponible(@PathVariable String dni) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.buscarHuespedDisponible(dni));
    }

    @PostMapping("/check-in")
    public Registro checkIn(@RequestBody Entrada entrada) { return service.registrar(entrada); }
}
