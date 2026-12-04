package com.amauta.amauta_backend.repository;

import com.amauta.amauta_backend.entity.Reserva;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import java.time.LocalDate;

@Repository
public interface ReservaRepository extends JpaRepository<Reserva, Long> {
    @Query("""
        select r from Reserva r join fetch r.huesped join fetch r.habitacion
        where r.fechaIngreso = :fecha and r.fechaSalida > :fecha
        and upper(trim(coalesce(r.estado, ''))) in ('RESERVADO', 'CONFIRMADO')
        and not exists (
            select e.id from Registro e where e.huespedId = r.huesped.id
            and (e.fechaSalida is null or e.horaSalida is null or e.fechaSalida = :fecha)
        )
        order by r.id
        """)
    List<Reserva> ingresosDisponibles(LocalDate fecha);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Reserva r where r.id = :id")
    Optional<Reserva> buscarParaActualizar(@Param("id") Long id);

    @Query("""
        select count(r) from Reserva r
        where r.habitacion.id = :habitacionId
          and r.id <> :excluirId
          and upper(coalesce(r.estado, '')) <> 'CANCELADO'
          and r.fechaIngreso < :salida
          and r.fechaSalida > :ingreso
        """)
    long contarCruces(@Param("habitacionId") Long habitacionId,
                      @Param("ingreso") LocalDate ingreso,
                      @Param("salida") LocalDate salida,
                      @Param("excluirId") Long excluirId);

    @Query("""
        select count(r) from Reserva r where r.habitacion.id = :habitacion
        and r.huesped.id <> :huesped and upper(coalesce(r.estado, '')) in ('RESERVADO', 'CONFIRMADO')
        and r.fechaIngreso < :hasta and r.fechaSalida > :desde
        """)
    long contarCrucesAmpliacion(Long habitacion, Long huesped, LocalDate desde, LocalDate hasta);
}
