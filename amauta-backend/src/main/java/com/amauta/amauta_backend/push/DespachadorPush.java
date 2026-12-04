package com.amauta.amauta_backend.push;

import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.push.enabled", havingValue = "true")
class DespachadorPush {
    private static final Logger LOG = LoggerFactory.getLogger(DespachadorPush.class);
    private final JdbcTemplate jdbc;
    private final EnvioFirebase firebase;

    DespachadorPush(JdbcTemplate jdbc, EnvioFirebase firebase) {
        this.jdbc = jdbc;
        this.firebase = firebase;
    }

    private record Trabajo(long aviso, UUID instalacion, UUID vinculacion) {}
    private record Destino(String token, String tipo, long ttl) {}

    @Scheduled(fixedDelayString = "${app.push.interval-ms:5000}", scheduler = "amautaPushScheduler")
    void enviarPendientes() {
        jdbc.update("delete from public.push_instalacion where actualizado <= now() - interval '35 days'");
        jdbc.update("delete from public.push_envio where vence <= now()");
        var pendientes = jdbc.query("""
            with seleccion as (
                select aviso_id, instalacion_id, vinculacion from public.push_envio
                where reintentar <= now() and vence > now()
                order by reintentar, aviso_id limit 8 for update skip locked
            )
            update public.push_envio e set reintentar = now() + interval '3 minutes'
            from seleccion s
            where e.aviso_id = s.aviso_id and e.instalacion_id = s.instalacion_id and e.vinculacion = s.vinculacion
            returning e.aviso_id, e.instalacion_id, e.vinculacion
            """, (rs, n) -> new Trabajo(rs.getLong(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)));
        for (var trabajo : pendientes) {
            if (Thread.currentThread().isInterrupted()) return;
            enviar(trabajo);
        }
    }

    private void enviar(Trabajo trabajo) {
        var destinos = jdbc.query("""
            select p.token, m.tipo, floor(extract(epoch from e.vence - now()))
            from public.push_envio e
            join public.push_instalacion p on p.id=e.instalacion_id and p.vinculacion=e.vinculacion
            join public.usuario u on u.id=p.usuario_id
            join public.movimiento_estadia m on m.id=e.aviso_id
            join public.registro r on r.id=m.registro_id
            where e.aviso_id=? and e.instalacion_id=? and e.vinculacion=? and e.vence>now()
              and u.rol in ('ADMINISTRADOR','RECEPCIONISTA')
              and not exists (select 1 from public.lectura_aviso_salida l
                where l.usuario_id=u.id and l.movimiento_id=m.id)
              and (m.tipo='SALIDA_AUTOMATICA_REALIZADA'
                or (m.tipo='HABITACION_PENDIENTE_LIMPIEZA' and exists (
                    select 1 from public.habitacion h where h.id=m.habitacion_id
                    and h.estado='PENDIENTE DE LIMPIEZA' and h.limpieza_pendiente_desde=m.momento))
                or (m.tipo <> 'HABITACION_PENDIENTE_LIMPIEZA'
                    and (m.tipo = 'SALIDA_HORA_ALCANZADA' or r.fecha_salida is null or r.hora_salida is null)
                    and coalesce(r.programacion_revision,0)=m.aviso_revision))
            """, (rs, n) -> new Destino(rs.getString(1), rs.getString(2), rs.getLong(3)),
                trabajo.aviso(), trabajo.instalacion(), trabajo.vinculacion());
        if (destinos.isEmpty()) {
            terminar(trabajo);
            return;
        }
        var destino = destinos.getFirst();
        try {
            var resultado = firebase.enviar(destino.token(), trabajo.aviso(), destino.tipo(),
                    trabajo.vinculacion().toString(), Math.max(0, destino.ttl()));
            if (resultado.revocado()) {
                jdbc.update("delete from public.push_instalacion where id=? and vinculacion=? and token=?",
                        trabajo.instalacion(), trabajo.vinculacion(), destino.token());
            } else if (resultado.reintentarSegundos() > 0) {
                reintentar(trabajo, resultado.reintentarSegundos());
                return;
            } else if (!resultado.enviado()) {
                LOG.warn("FCM rechazó un aviso sin reintento");
            }
            terminar(trabajo);
        } catch (IOException | tools.jackson.core.JacksonException error) {
            reintentar(trabajo, 60);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private void terminar(Trabajo trabajo) {
        jdbc.update("delete from public.push_envio where aviso_id=? and instalacion_id=? and vinculacion=?",
                trabajo.aviso(), trabajo.instalacion(), trabajo.vinculacion());
    }

    private void reintentar(Trabajo trabajo, long segundos) {
        jdbc.update("""
            update public.push_envio set reintentar = now() + (? * interval '1 second')
            where aviso_id=? and instalacion_id=? and vinculacion=?
            """, Math.min(segundos, 900), trabajo.aviso(), trabajo.instalacion(), trabajo.vinculacion());
    }
}
