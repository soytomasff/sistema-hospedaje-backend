package com.amauta.amauta_backend.push;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.security.Principal;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/check-out/push")
@ConditionalOnProperty(name = "app.push.registry-enabled", havingValue = "true")
class PushController {
    private final RegistroPush registro;

    PushController(RegistroPush registro) { this.registro = registro; }

    record Alta(@NotNull UUID vinculacion, @NotNull @Pattern(regexp = "[!-~]{20,1024}") String token) {}

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void vincular(@PathVariable UUID id, @Valid @RequestBody Alta alta,
            Principal usuario, HttpServletRequest request) {
        registro.vincular(usuario.getName(), sesion(request), id, alta.vinculacion(), alta.token());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void desvincular(@PathVariable UUID id, HttpServletRequest request) {
        registro.desvincular(sesion(request), id);
    }

    private static String sesion(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return session.getId();
    }
}
