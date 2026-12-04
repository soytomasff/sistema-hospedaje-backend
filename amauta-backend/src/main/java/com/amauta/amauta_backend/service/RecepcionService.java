package com.amauta.amauta_backend.service;

import com.amauta.amauta_backend.controller.RecepcionController.Entrada;
import com.amauta.amauta_backend.controller.RecepcionController.Pendientes;
import com.amauta.amauta_backend.repository.HuespedRepository;
import com.amauta.amauta_backend.repository.ReservaRepository;
import com.amauta.amauta_backend.entity.Huesped;
import com.amauta.amauta_backend.entity.Registro;
import com.amauta.amauta_backend.entity.Reserva;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class RecepcionService {
    private final EntityManager entidades;
    private final RegistroService registros;
    private final CheckoutService checkout;
    private final ConfiguracionEstadiaService configuracion;
    private final ReservaRepository reservas;
    private final HuespedRepository huespedes;

    public RecepcionService(EntityManager entidades, RegistroService registros,
                            CheckoutService checkout, ConfiguracionEstadiaService configuracion,
                            ReservaRepository reservas, HuespedRepository huespedes) {
        this.entidades = entidades;
        this.registros = registros;
        this.checkout = checkout;
        this.configuracion = configuracion;
        this.reservas = reservas;
        this.huespedes = huespedes;
    }

    @Transactional(readOnly = true)
    public Pendientes pendientes() {
        var fecha = checkout.ahora().toLocalDate();
        return new Pendientes(fecha, huespedes.altasDisponibles(fecha), reservas.ingresosDisponibles(fecha));
    }

    @Transactional(readOnly = true)
    public Huesped buscarHuespedDisponible(String dni) {
        Huesped huesped = huespedes.findByDni(dni).orElseThrow(() ->
                error(HttpStatus.NOT_FOUND, "Huesped no encontrado"));
        registros.validarHuespedDisponible(huesped.getId());
        registros.validarSinSalidaEnFecha(huesped.getId(), checkout.ahora().toLocalDate());
        return huesped;
    }

    @Transactional
    public Registro registrar(Entrada entrada) {
        if (entrada == null || entrada.huespedId() == null || entrada.habitacionId() == null
                || entrada.fechaIngreso() == null || entrada.horaIngreso() == null)
            throw error(HttpStatus.BAD_REQUEST, "Selecciona huesped, habitacion, fecha y hora de ingreso");
        LocalDateTime ingreso = entrada.fechaIngreso().atTime(entrada.horaIngreso());
        LocalDateTime ahora = checkout.ahora();
        if (ingreso.isAfter(ahora))
            throw error(HttpStatus.BAD_REQUEST, "El ingreso no puede ser futuro");

        Huesped huesped = registros.bloquearHuespedDisponible(entrada.huespedId());
        registros.validarSinSalidaEnFecha(huesped.getId(), ahora.toLocalDate());
        Reserva reserva = null;
        if (entrada.reservaId() != null) {
            reserva = entidades.find(Reserva.class, entrada.reservaId(), LockModeType.PESSIMISTIC_WRITE);
            if (reserva == null) throw error(HttpStatus.NOT_FOUND, "Reserva no encontrada");
            String estado = reserva.getEstado() == null ? ""
                    : reserva.getEstado().trim().toUpperCase(Locale.ROOT);
            if (!Set.of("RESERVADO", "CONFIRMADO").contains(estado))
                throw error(HttpStatus.CONFLICT, "La reserva no admite check-in");
            if (reserva.getHuesped() == null || reserva.getHabitacion() == null
                    || !Objects.equals(reserva.getHuesped().getId(), entrada.huespedId())
                    || !Objects.equals(reserva.getHabitacion().getId(), entrada.habitacionId()))
                throw error(HttpStatus.CONFLICT, "El huesped o la habitacion no coincide con la reserva");
            if (reserva.getFechaIngreso() == null || reserva.getFechaSalida() == null
                    || entrada.fechaIngreso().isBefore(reserva.getFechaIngreso())
                    || !entrada.fechaIngreso().isBefore(reserva.getFechaSalida()))
                throw error(HttpStatus.CONFLICT, "La fecha no corresponde a la reserva");
        } else {
            Long pendientes = entidades.createQuery("""
                    select count(r) from Reserva r where r.huesped.id = :huesped
                    and upper(trim(coalesce(r.estado, ''))) in ('RESERVADO', 'CONFIRMADO')
                    and r.fechaIngreso <= :fecha and r.fechaSalida > :fecha
                    """, Long.class).setParameter("huesped", entrada.huespedId())
                    .setParameter("fecha", entrada.fechaIngreso()).getSingleResult();
            if (pendientes > 0)
                throw error(HttpStatus.CONFLICT, "Selecciona la reserva vigente de este huesped");
        }

        // Use the same room lock and overlap rule as reservation creation. This
        // prevents a direct check-in from taking a room reserved by someone else.
        var habitacion = entidades.find(com.amauta.amauta_backend.entity.Habitacion.class,
                entrada.habitacionId(), LockModeType.PESSIMISTIC_WRITE);
        if (habitacion == null) throw error(HttpStatus.NOT_FOUND, "Habitacion no encontrada");
        var salida = entrada.salidaPrevista() != null ? entrada.salidaPrevista().toLocalDate()
                : reserva != null ? reserva.getFechaSalida() : entrada.fechaIngreso().plusDays(1);
        if (!salida.isAfter(entrada.fechaIngreso())) salida = entrada.fechaIngreso().plusDays(1);
        if (reservas.contarCruces(entrada.habitacionId(), entrada.fechaIngreso(), salida,
                reserva == null ? -1L : reserva.getId()) > 0)
            throw error(HttpStatus.CONFLICT, "La habitacion tiene otra reserva en las fechas de la estancia");

        Registro registro = new Registro();
        registro.setHuespedId(entrada.huespedId());
        registro.setHabitacionId(entrada.habitacionId());
        registro.setFechaIngreso(entrada.fechaIngreso());
        registro.setHoraIngreso(entrada.horaIngreso());
        registro.setSalidaAutomatica(entrada.salidaAutomatica());
        registro.setAvisoSalidaMinutos(entrada.avisoSalidaMinutos());
        if (entrada.salidaPrevista() != null)
            registro.setSalidaPrevista(entrada.salidaPrevista());
        else if (reserva != null)
            registro.setSalidaPrevista(reserva.getFechaSalida().atTime(configuracion.horaSalida()));
        // Price changes use the same guest lock, reservation validation and duplicate
        // protection as every other check-in, rather than a separate Registro POST.
        if (reserva != null && entrada.precio() != null)
            throw error(HttpStatus.BAD_REQUEST, "Los ingresos desde reserva utilizan la tarifa base de la habitacion");
        registro.setPrecio(entrada.precio());
        registro.setObservacionPrecio(entrada.observacionPrecio());
        Registro guardado = registros.guardarConHuespedBloqueado(registro, huesped);
        if (reserva != null) reserva.setEstado("INGRESADO");
        entidades.flush();
        return guardado;
    }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
