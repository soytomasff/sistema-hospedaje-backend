package com.amauta.amauta_backend.push;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "app.push.registry-enabled", havingValue = "true")
public class RegistroPush {
    private final JdbcTemplate jdbc;

    public RegistroPush(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public void vincular(String usuario, String sesion, UUID id, UUID vinculacion, String token) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 49867))", rs -> null, token);
        jdbc.update("delete from public.push_instalacion where token = ? and id <> ?", token, id);
        int rows = jdbc.update("""
            insert into public.push_instalacion (id, vinculacion, usuario_id, sesion, token)
            select ?, ?, u.id, ?, ? from public.usuario u
            where u.username = ? and u.rol in ('ADMINISTRADOR','RECEPCIONISTA')
            on conflict (id) do update set
                vinculacion = excluded.vinculacion, usuario_id = excluded.usuario_id,
                sesion = excluded.sesion, token = excluded.token, actualizado = now()
            """, id, vinculacion, huella(sesion), token, usuario);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public void desvincular(String sesion, UUID id) {
        jdbc.update("delete from public.push_instalacion where sesion = ? and id = ?", huella(sesion), id);
    }

    public void cerrarSesion(String sesion) {
        jdbc.update("delete from public.push_instalacion where sesion = ?", huella(sesion));
    }

    private static String huella(String sesion) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sesion.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
