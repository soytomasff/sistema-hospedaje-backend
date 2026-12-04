package com.amauta.amauta_backend.repository;

import com.amauta.amauta_backend.entity.Huesped;
import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface HuespedRepository extends JpaRepository<Huesped, Long> {
    Optional<Huesped> findByDni(String dni);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from Huesped h where h.id = :id")
    Optional<Huesped> buscarParaActualizar(Long id);

    @Query("""
        select h from Huesped h where h.fechaAlta = :fecha
        and not exists (
            select r.id from Registro r where r.huespedId = h.id
            and (r.fechaSalida is null or r.horaSalida is null or r.fechaSalida = :fecha)
        )
        order by h.nombre, h.apellido, h.id
        """)
    List<Huesped> altasDisponibles(LocalDate fecha);
}