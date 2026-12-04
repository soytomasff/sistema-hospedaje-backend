package com.amauta.amauta_backend.repository;
import com.amauta.amauta_backend.entity.MovimientoEstadia;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

public interface MovimientoEstadiaRepository extends JpaRepository<MovimientoEstadia, Long> {
    List<MovimientoEstadia> findByRegistroIdOrderByIdAsc(Long registroId);
    List<MovimientoEstadia> findByHabitacionIdOrderByIdAsc(Long habitacionId);
    boolean existsByRegistroIdAndAvisoRevisionAndTipo(Long registroId, Long revision, String tipo);

    interface Aviso {
        Long getId();
        Long getRegistroId();
        String getHabitacion();
        String getTipo();
        String getMensaje();
        LocalDateTime getMomento();
        LocalDateTime getSalidaPrevista();
        LocalDateTime getSalidaEjecutada();
        boolean getLeida();
        boolean getVigente();
    }

    String VIGENTE = """
        (m.tipo = 'SALIDA_AUTOMATICA_REALIZADA'
        or (m.tipo = 'HABITACION_PENDIENTE_LIMPIEZA' and exists (
            select h.id from Habitacion h where h.id = m.habitacionId
              and h.estado = 'PENDIENTE DE LIMPIEZA' and h.limpiezaPendienteDesde = m.momento))
        or (
            m.tipo <> 'HABITACION_PENDIENTE_LIMPIEZA' and (r.fechaSalida is null or r.horaSalida is null)
            and coalesce(r.programacionRevision, 0) = m.avisoRevision
            and (m.tipo <> 'SALIDA_AUTOMATICA_BLOQUEADA' or r.cobroSalidaVerificadoPor is null
                 or r.estado = 'SALIDA_PENDIENTE')
        ))
        """;

    @Query("""
        select m.id as id, m.registroId as registroId,
               case when m.tipo = 'HABITACION_PENDIENTE_LIMPIEZA' then coalesce(h.numero, '')
                    else coalesce(r.numeroCuarto, '') end as habitacion,
               m.tipo as tipo, m.detalle as mensaje, m.momento as momento,
               m.salidaProgramada as salidaPrevista, m.salidaEjecutada as salidaEjecutada,
               case when l.usuarioId is null then false else true end as leida,
               case when
        """ + VIGENTE + """
               then true else false end as vigente
        from MovimientoEstadia m join m.registro r
        left join m.habitacion h
        left join LecturaAvisoSalida l on l.movimientoId = m.id and l.usuarioId = :usuario
        where m.avisoRevision is not null and m.id < :antes
        order by m.id desc
        """)
    List<Aviso> bandeja(Long usuario, Long antes, Pageable pagina);

    @Query("""
        select count(m) from MovimientoEstadia m join m.registro r
        left join LecturaAvisoSalida l on l.movimientoId = m.id and l.usuarioId = :usuario
        where m.avisoRevision is not null and l.usuarioId is null and
        """ + VIGENTE)
    long contarSinLeer(Long usuario);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MovimientoEstadia m where m.id = :id and m.avisoRevision is not null")
    Optional<MovimientoEstadia> bloquearAviso(Long id);
}
