package com.amauta.amauta_backend.service;

import com.amauta.amauta_backend.entity.LecturaAvisoSalida;
import com.amauta.amauta_backend.repository.LecturaAvisoSalidaRepository;
import com.amauta.amauta_backend.repository.MovimientoEstadiaRepository;
import com.amauta.amauta_backend.repository.UsuarioRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

@Service
public class BandejaSalidasService {
    private static final int TAMANO = 50;
    private final MovimientoEstadiaRepository movimientos;
    private final LecturaAvisoSalidaRepository lecturas;
    private final UsuarioRepository usuarios;

    public BandejaSalidasService(MovimientoEstadiaRepository movimientos,
            LecturaAvisoSalidaRepository lecturas, UsuarioRepository usuarios) {
        this.movimientos = movimientos;
        this.lecturas = lecturas;
        this.usuarios = usuarios;
    }

    public record Bandeja(Long usuarioId, long pendientes, List<MovimientoEstadiaRepository.Aviso> avisos, Long siguiente) {}

    @Transactional(readOnly = true)
    public Bandeja listar(String nombre, Long antes) {
        Long usuario = idUsuario(nombre);
        var avisos = movimientos.bandeja(usuario, antes == null ? Long.MAX_VALUE : antes, PageRequest.of(0, TAMANO + 1));
        boolean mas = avisos.size() > TAMANO;
        var pagina = mas ? avisos.subList(0, TAMANO) : avisos;
        return new Bandeja(usuario, movimientos.contarSinLeer(usuario), pagina, mas ? pagina.getLast().getId() : null);
    }

    @Transactional
    public void leer(String nombre, Long id) {
        Long usuario = idUsuario(nombre);
        movimientos.bloquearAviso(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Aviso no encontrado"));
        var clave = new LecturaAvisoSalida.Clave(usuario, id);
        if (!lecturas.existsById(clave)) lecturas.save(new LecturaAvisoSalida(usuario, id));
    }

    private Long idUsuario(String nombre) {
        return usuarios.findByUsername(nombre).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sesión no disponible")).getId();
    }
}
