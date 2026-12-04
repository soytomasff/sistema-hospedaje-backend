package com.amauta.amauta_backend.repository;

import com.amauta.amauta_backend.entity.LecturaAvisoSalida;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LecturaAvisoSalidaRepository
        extends JpaRepository<LecturaAvisoSalida, LecturaAvisoSalida.Clave> {}
