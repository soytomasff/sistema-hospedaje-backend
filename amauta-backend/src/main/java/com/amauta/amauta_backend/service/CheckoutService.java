package com.amauta.amauta_backend.service;

import com.amauta.amauta_backend.entity.*;
import com.amauta.amauta_backend.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;

@Service
public class CheckoutService {
    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
    private static final String AUTOMATICA_REALIZADA = "SALIDA_AUTOMATICA_REALIZADA";
    private static final String AUTOMATICA_BLOQUEADA = "SALIDA_AUTOMATICA_BLOQUEADA";
    private static final ZoneId LIMA = ZoneId.of("America/Lima");
    private final RegistroRepository registros;
    private final HabitacionRepository habitaciones;
    private final ReservaRepository reservas;
    private final MovimientoEstadiaRepository movimientos;
    private final ConfiguracionEstadiaService configuracion;
    private final Clock clock;
    private final TransactionTemplate transaccion;

    public CheckoutService(RegistroRepository registros, HabitacionRepository habitaciones,
            ReservaRepository reservas, MovimientoEstadiaRepository movimientos, ConfiguracionEstadiaService configuracion,
            Clock clock, PlatformTransactionManager gestorTransacciones) {
        this.registros = registros; this.habitaciones = habitaciones; this.reservas = reservas;
        this.movimientos = movimientos;
        this.configuracion = configuracion; this.clock = clock;
        this.transaccion = new TransactionTemplate(gestorTransacciones);
    }
    public LocalDateTime ahora() { return LocalDateTime.ofInstant(clock.instant(), LIMA); }
    public static boolean activo(Registro r) { return r.getFechaSalida() == null || r.getHoraSalida() == null; }

    public void prepararIngreso(Registro r) {
        if (r.getFechaSalida() != null || r.getHoraSalida() != null)
            throw error(HttpStatus.BAD_REQUEST, "La salida real se confirma desde check-out, no al crear la estadia");
        if (r.getSalidaPrevista() == null)
            r.setSalidaPrevista(r.getFechaIngreso().plusDays(1).atTime(configuracion.horaSalida()));
        validarPrevista(r, r.getSalidaPrevista());
        validarAnticipacion(r.getAvisoSalidaMinutos());
        if (r.getSalidaAutomatica() && !r.getSalidaPrevista().isAfter(ahora()))
            throw error(HttpStatus.BAD_REQUEST, "La salida automática debe programarse para una fecha y hora futura");
        r.setSalidaAutomatica(r.getSalidaAutomatica());
        r.setAvisoSalidaMinutos(r.getAvisoSalidaMinutos());
        r.setProgramacionRevision(0L);
        r.setCobroSalidaVerificadoPor(null);
        r.setEstado("EN_CURSO"); r.setAvisoSalidaEmitido(false);
    }

    private void validarAnticipacion(int minutos) {
        if (minutos < 1 || minutos > 1440)
            throw error(HttpStatus.BAD_REQUEST, "La anticipación debe estar entre 1 y 1440 minutos");
    }
    private void validarPrevista(Registro r, LocalDateTime prevista) {
        if (r.getFechaIngreso() == null || r.getHoraIngreso() == null)
            throw error(HttpStatus.BAD_REQUEST, "Completa la fecha y hora de ingreso antes de programar la salida");
        if (prevista == null || prevista.isBefore(r.getFechaIngreso().atTime(r.getHoraIngreso())))
            throw error(HttpStatus.BAD_REQUEST, "La salida prevista no puede ser anterior al ingreso");
    }
    public void movimiento(Registro r, String tipo, String usuario, String detalle) {
        movimientos.save(nuevoMovimiento(r, tipo, usuario, detalle));
    }

    private MovimientoEstadia nuevoMovimiento(Registro r, String tipo, String usuario, String detalle) {
        MovimientoEstadia m = new MovimientoEstadia();
        m.setRegistroId(r.getId()); m.setHabitacionId(r.getHabitacionId());
        m.setTipo(tipo); m.setUsuario(usuario); m.setDetalle(detalle); m.setMomento(ahora());
        return m;
    }

    @Transactional
    public Registro programar(Long id, LocalDateTime prevista, String usuario) {
        return programar(id, prevista, null, null, null, null, usuario);
    }

    @Transactional
    public Registro programar(Long id, LocalDateTime prevista, Boolean automatica, Integer anticipacion,
            Boolean cobroVerificado, Long revision, String usuario) {
        Registro r = bloquearRegistro(id);
        if (!activo(r)) throw error(HttpStatus.CONFLICT, "La estadia ya tiene una salida confirmada");
        if (revision != null && !revision.equals(r.getProgramacionRevision()))
            throw error(HttpStatus.CONFLICT, "La programación cambió. Actualiza la estadía antes de guardar");
        cambiarProgramacion(r, prevista, automatica, anticipacion, cobroVerificado, usuario);
        return r;
    }

    void cambiarProgramacion(Registro r, LocalDateTime prevista, Boolean automatica, Integer anticipacion,
            Boolean cobroVerificado, String usuario) {
        var anterior = r.getSalidaPrevista();
        if (prevista == null) prevista = anterior;
        validarPrevista(r, prevista);
        boolean nuevaAutomatica = automatica == null ? r.getSalidaAutomatica() : automatica;
        int minutos = anticipacion == null ? r.getAvisoSalidaMinutos() : anticipacion;
        validarAnticipacion(minutos);
        boolean cambioFecha = !Objects.equals(anterior, prevista);
        boolean cambioModo = nuevaAutomatica != r.getSalidaAutomatica();
        if (nuevaAutomatica && (cambioModo || cambioFecha) && !prevista.isAfter(ahora()))
            throw error(HttpStatus.BAD_REQUEST, "La salida automática debe programarse para una fecha y hora futura");
        if (cambioFecha && anterior != null && prevista.toLocalDate().isAfter(anterior.toLocalDate())) {
            habitaciones.buscarParaActualizar(r.getHabitacionId())
                    .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Habitacion no encontrada"));
            if (reservas.contarCrucesAmpliacion(r.getHabitacionId(), r.getHuespedId(),
                    anterior.toLocalDate(), prevista.toLocalDate()) > 0)
                throw error(HttpStatus.CONFLICT, "La ampliación se cruza con una reserva de esta habitación");
        }
        if (cambioFecha || cambioModo || minutos != r.getAvisoSalidaMinutos()) {
            r.setProgramacionRevision(r.getProgramacionRevision() + 1);
            r.setSalidaPrevista(prevista);
            r.setSalidaAutomatica(nuevaAutomatica);
            r.setAvisoSalidaMinutos(minutos);
            r.setEstado("EN_CURSO");
            movimiento(r, "SALIDA_REPROGRAMADA", usuario, anterior + " -> " + prevista
                    + "; modalidad " + (nuevaAutomatica ? "automática" : "manual") + "; aviso " + minutos + " min");
        }
        if (cambioFecha || cambioModo || Boolean.FALSE.equals(cobroVerificado)) invalidarCobro(r, usuario);
        if (nuevaAutomatica && Boolean.TRUE.equals(cobroVerificado)
                && r.getCobroSalidaVerificadoPor() == null) {
            r.setCobroSalidaVerificadoPor(usuario);
            movimiento(r, "COBRO_SALIDA_VERIFICADO", usuario,
                    "El personal verificó el cobro hasta la salida programada: " + prevista);
        }
        if (!prevista.isAfter(ahora())) marcarPendiente(r);
    }

    void invalidarCobro(Registro r, String usuario) {
        if (r.getCobroSalidaVerificadoPor() != null) {
            r.setCobroSalidaVerificadoPor(null);
            movimiento(r, "COBRO_SALIDA_POR_REVISAR", usuario, "La verificación de cobro quedó sin efecto");
        }
    }
    @Transactional
    public Registro confirmar(Long id, LocalDateTime real, String usuario) {
        Registro r = bloquearRegistro(id);
        // A retried confirmation neither changes history nor adds another movement.
        if (!activo(r)) {
            if (real == null || real.equals(r.getFechaSalida().atTime(r.getHoraSalida()))) return r;
            throw error(HttpStatus.CONFLICT, "La salida ya fue confirmada con otra hora");
        }
        LocalDateTime salida = real == null ? ahora() : real;
        if (r.getFechaIngreso() == null || r.getHoraIngreso() == null)
            throw error(HttpStatus.BAD_REQUEST, "Completa la fecha y hora de ingreso antes de confirmar la salida");
        if (salida.isBefore(r.getFechaIngreso().atTime(r.getHoraIngreso())) || salida.isAfter(ahora()))
            throw error(HttpStatus.BAD_REQUEST, "La salida real debe estar entre el ingreso y la hora actual de Peru");
        Habitacion h = bloquearHabitacion(r);
        finalizar(r, h, salida);
        movimiento(r, "SALIDA_CONFIRMADA", usuario, "Salida real: " + salida);
        return r;
    }

    private Habitacion bloquearHabitacion(Registro r) {
        return habitaciones.buscarParaActualizar(r.getHabitacionId())
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Habitacion no encontrada"));
    }

    private void finalizar(Registro r, Habitacion h, LocalDateTime salida) {
        boolean limpiezaPendiente = "PENDIENTE DE LIMPIEZA".equals(h.getEstado());
        r.setFechaSalida(salida.toLocalDate()); r.setHoraSalida(salida.toLocalTime()); r.setEstado("FINALIZADA");
        registros.saveAndFlush(r);
        h.setLimpiezaPendienteDesde(ahora());
        HabitacionService.actualizarEstado(h, registros.contarActivos(h.getId(), null));
        habitaciones.save(h);
        avisoLimpieza(r, h, limpiezaPendiente);
    }

    void avisoLimpieza(Registro r, Habitacion h, boolean estabaPendiente) {
        if (estabaPendiente || !"PENDIENTE DE LIMPIEZA".equals(h.getEstado())) return;
        var aviso = nuevoMovimiento(r, "HABITACION_PENDIENTE_LIMPIEZA", "SISTEMA", "Habitación pendiente de limpieza");
        aviso.setHabitacionId(h.getId());
        aviso.setMomento(h.getLimpiezaPendienteDesde());
        aviso.setAvisoRevision(r.getProgramacionRevision());
        movimientos.save(aviso);
    }
    @Transactional
    public Habitacion limpiar(Long habitacionId, String usuario) {
        Habitacion h = habitaciones.buscarParaActualizar(habitacionId).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Habitacion no encontrada"));
        if (registros.contarActivos(habitacionId, null) > 0)
            throw error(HttpStatus.CONFLICT, "Aun hay huespedes activos; no se puede liberar la habitacion");
        if (h.getLimpiezaPendienteDesde() == null) {
            if ("LIBRE".equalsIgnoreCase(h.getEstado())) return h;
            throw error(HttpStatus.CONFLICT, "La habitacion no tiene limpieza pendiente");
        }
        if ("MANTENIMIENTO".equalsIgnoreCase(h.getEstado())) throw error(HttpStatus.CONFLICT, "La habitacion esta en mantenimiento");
        h.setLimpiezaPendienteDesde(null); h.setEstado("LIBRE");
        MovimientoEstadia m = new MovimientoEstadia(); m.setHabitacionId(habitacionId);
        m.setTipo("LIMPIEZA_CONFIRMADA"); m.setMomento(ahora()); m.setUsuario(usuario);
        m.setDetalle("Habitacion limpia y disponible"); movimientos.save(m);
        return h;
    }
    public void revisarPendientes() {
        for (Long id : registros.idsSinSalidaPrevista()) procesar(id, this::recuperarPrevision);
        var actual = ahora();
        for (Long id : registros.idsParaProcesar(actual, actual.plusDays(1))) procesar(id, this::revisarEstadia);
    }

    private void procesar(Long id, java.util.function.Consumer<Registro> accion) {
        try {
            transaccion.executeWithoutResult(estado -> registros.buscarParaActualizar(id).ifPresent(accion));
        } catch (RuntimeException fallo) {
            log.error("No se pudo procesar la salida de la estadía {}", id, fallo);
        }
    }

    private void recuperarPrevision(Registro r) {
        // Las salidas antiguas con solo fecha se conservan como planes manuales.
        if (!activo(r) || r.getSalidaPrevista() != null || r.getFechaSalida() == null
                || r.getFechaIngreso() == null || r.getHoraIngreso() == null) return;
        var prevista = r.getFechaSalida().atTime(configuracion.horaSalida());
        if (prevista.isBefore(r.getFechaIngreso().atTime(r.getHoraIngreso()))) return;
        r.setSalidaPrevista(prevista);
        r.setSalidaAutomatica(false);
        r.setEstado("EN_CURSO");
        movimiento(r, "PREVISION_INICIALIZADA", "SISTEMA", "Fecha parcial conservada; prevista: " + prevista);
    }

    private void revisarEstadia(Registro r) {
        var actual = ahora();
        var prevista = r.getSalidaPrevista();
        if (!activo(r) || prevista == null) return;
        if (prevista.isAfter(actual)) {
            int anticipacion = r.getAvisoSalidaMinutos();
            if (anticipacion != 30 && anticipacion != 5)
                avisoPrevio(r, actual, anticipacion, "SALIDA_PROXIMA");
            avisoPrevio(r, actual, 30, "SALIDA_EN_30_MINUTOS");
            avisoPrevio(r, actual, 5, "SALIDA_EN_5_MINUTOS");
            return;
        }
        marcarPendiente(r);
        aviso(r, "SALIDA_HORA_ALCANZADA", "Se alcanzó la hora prevista de salida", null);
        if (r.getSalidaAutomatica()) intentarSalidaAutomatica(r, actual);
        else if (!actual.isBefore(prevista.plusMinutes(1)))
            aviso(r, "SALIDA_MANUAL_VENCIDA", "Salida manual vencida. Confirma la salida en recepción", null);
    }

    private void avisoPrevio(Registro r, LocalDateTime actual, int minutos, String tipo) {
        var prevista = r.getSalidaPrevista();
        int siguiente = java.util.stream.IntStream.of(r.getAvisoSalidaMinutos(), 30, 5)
                .filter(otro -> otro < minutos).max().orElse(0);
        if (!actual.isBefore(prevista.minusMinutes(minutos)) && actual.isBefore(prevista.minusMinutes(siguiente)))
            aviso(r, tipo, "Salida próxima · aviso de " + minutos + " min", null);
    }

    private void intentarSalidaAutomatica(Registro r, LocalDateTime actual) {
        var tarifa = r.getPrecio();
        String bloqueo = null;
        if (r.getSalidaPrevista().toLocalDate().isBefore(actual.toLocalDate())) {
            bloqueo = "La ejecución pasó a otro día. Revisa el cobro y confirma manualmente o reprograma";
        } else if (r.getCobroSalidaVerificadoPor() == null || tarifa == null || tarifa.signum() <= 0) {
            bloqueo = "Falta verificar el cobro o la tarifa de la estadía";
        } else if (r.getFechaIngreso() == null || r.getHoraIngreso() == null
                || actual.isBefore(r.getFechaIngreso().atTime(r.getHoraIngreso()))) {
            bloqueo = "Revisa la fecha y hora de ingreso";
        }
        Habitacion h = bloqueo == null && r.getHabitacionId() != null
                ? habitaciones.buscarParaActualizar(r.getHabitacionId()).orElse(null) : null;
        LocalDateTime ejecucion = ahora();
        if (bloqueo == null && ejecucion.toLocalDate().isAfter(r.getSalidaPrevista().toLocalDate()))
            bloqueo = "La ejecución pasó a otro día. Revisa el cobro y confirma manualmente o reprograma";
        if (bloqueo == null && h == null) bloqueo = "No se encontró la habitación de la estadía";
        if (bloqueo != null) {
            aviso(r, AUTOMATICA_BLOQUEADA, "Salida automática bloqueada. " + bloqueo, null);
            return;
        }
        finalizar(r, h, ejecucion);
        aviso(r, AUTOMATICA_REALIZADA, "Salida automática realizada por el sistema", ejecucion);
    }

    private void aviso(Registro r, String tipo, String detalle, LocalDateTime salidaReal) {
        if (movimientos.existsByRegistroIdAndAvisoRevisionAndTipo(r.getId(), r.getProgramacionRevision(), tipo)) return;
        var aviso = nuevoMovimiento(r, tipo, "SISTEMA", detalle);
        aviso.setAvisoRevision(r.getProgramacionRevision());
        aviso.setSalidaProgramada(r.getSalidaPrevista());
        aviso.setSalidaEjecutada(salidaReal);
        movimientos.save(aviso);
    }
    private void marcarPendiente(Registro r) {
        if (activo(r) && r.getSalidaPrevista() != null && !r.getSalidaPrevista().isAfter(ahora())) {
            r.setEstado("SALIDA_PENDIENTE");
            if (!Boolean.TRUE.equals(r.getAvisoSalidaEmitido())) {
                r.setAvisoSalidaEmitido(true);
                movimiento(r, "SALIDA_PENDIENTE", "SISTEMA", "Salida prevista: " + r.getSalidaPrevista());
            }
        }
    }
    @Transactional(readOnly = true)
    public List<Map<String, Object>> notificaciones() {
        LocalDateTime actual = ahora();
        return registros.salidasParaAviso(actual.plusHours(1)).stream().map(r -> {
            Map<String, Object> aviso = new LinkedHashMap<>();
            aviso.put("id", r.getId()); aviso.put("registroId", r.getId()); aviso.put("habitacionId", r.getHabitacionId());
            aviso.put("habitacion", r.getNumeroCuarto() == null ? "#" + r.getHabitacionId() : r.getNumeroCuarto());
            aviso.put("huesped", r.getNombreHuesped() == null ? "Huesped #" + r.getHuespedId() : r.getNombreHuesped());
            boolean vencida = !r.getSalidaPrevista().isAfter(actual);
            aviso.put("salidaPrevista", r.getSalidaPrevista());
            aviso.put("tipo", vencida ? "VENCIDA" : "PROXIMA");
            aviso.put("mensaje", vencida ? "Salida pendiente" : "Salida proxima");
            return aviso;
        }).toList();
    }
    private Registro bloquearRegistro(Long id) {
        return registros.buscarParaActualizar(id).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Estadia no encontrada"));
    }
    private ResponseStatusException error(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
