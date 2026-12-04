package com.amauta.amauta_backend.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import java.io.Serializable;

@Entity
@IdClass(LecturaAvisoSalida.Clave.class)
public class LecturaAvisoSalida {
    public record Clave(Long usuarioId, Long movimientoId) implements Serializable {}

    @Id private Long usuarioId;
    @Id private Long movimientoId;

    protected LecturaAvisoSalida() {}

    public LecturaAvisoSalida(Long usuarioId, Long movimientoId) {
        this.usuarioId = usuarioId;
        this.movimientoId = movimientoId;
    }
}
