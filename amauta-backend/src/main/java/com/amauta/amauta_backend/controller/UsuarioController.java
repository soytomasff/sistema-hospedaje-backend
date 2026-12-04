package com.amauta.amauta_backend.controller;
import com.amauta.amauta_backend.entity.Usuario;
import com.amauta.amauta_backend.repository.UsuarioRepository;
import jakarta.servlet.http.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
@RestController
@RequestMapping("/api/usuarios")
public class UsuarioController {
    private static final Set<String> ROLES = Set.of("ADMINISTRADOR", "RECEPCIONISTA");
    public record NuevoUsuario(String username, String password, String rol, String nombreCompleto) { }
    public record CambioRol(String rol, String nombreCompleto) { }
    public record CambioContrasena(String actual, String nueva) { }
    private final UsuarioRepository usuarios;
    private final BCryptPasswordEncoder encoder;
    private final SecurityContextRepository contexts;
    public UsuarioController(UsuarioRepository usuarios, BCryptPasswordEncoder encoder, SecurityContextRepository contexts) {
        this.usuarios = usuarios; this.encoder = encoder; this.contexts = contexts;
    }
    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) { return Map.of("token", token.getToken()); }
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Usuario datos, HttpServletRequest request, HttpServletResponse response) {
        Usuario user = usuarios.findByUsername(datos.getUsername()).orElseThrow(this::incorrecto);
        String stored = user.getPassword();
        String password = datos.getPassword();
        if (!coincide(password, stored)) throw incorrecto();
        // Un inicio simultáneo no puede revertir un cambio de contraseña.
        if (!stored.startsWith("$2") && claveBcryptValida(password)
                && usuarios.actualizarContrasena(user.getUsername(), stored, encoder.encode(password)) == 0) {
            throw incorrecto();
        }
        if (request.getSession(false) != null) request.changeSessionId();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(user.getUsername(), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + (user.getRol() == null ? "USUARIO" : user.getRol())))));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return publico(user);
    }
    @GetMapping("/me")
    public Map<String, Object> me(java.security.Principal principal) {
        return publico(usuarios.findByUsername(principal.getName()).orElseThrow(this::incorrecto));
    }
    @PutMapping("/me/contrasena")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cambiarContrasena(@RequestBody CambioContrasena datos, java.security.Principal principal) {
        if (datos == null || datos.actual() == null || datos.actual().isEmpty()
                || !claveBcryptValida(datos.nueva()) || datos.nueva().length() < 12
                || datos.nueva().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Indica tu contraseña actual y una nueva de al menos 12 caracteres y hasta 72 bytes");
        }
        Usuario usuario = usuarios.findByUsername(principal.getName()).orElseThrow(this::incorrecto);
        String guardada = usuario.getPassword();
        if (!coincide(datos.actual(), guardada))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La contraseña actual es incorrecta");
        if (datos.nueva().equals(datos.actual()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La nueva contraseña debe ser distinta de la actual");
        if (usuarios.actualizarContrasena(usuario.getUsername(), guardada, encoder.encode(datos.nueva())) == 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "La contraseña cambió. Vuelve a introducir la actual");
    }

    @GetMapping
    @PreAuthorize("@permisosEstadia.administrador()")
    public List<Map<String, Object>> listar() {
        return usuarios.findAll().stream().map(this::publico).toList();
    }
    @PostMapping
    @PreAuthorize("@permisosEstadia.administrador()")
    public Map<String, Object> crear(@RequestBody NuevoUsuario datos) {
        if (datos == null || datos.username() == null || datos.username().isBlank()
                || datos.password() == null || datos.password().length() < 12)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indica usuario y contrasena de al menos 12 caracteres");
        String username = datos.username().trim();
        if (usuarios.findByUsername(username).isPresent())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El usuario ya existe");
        Usuario nuevo = new Usuario();
        nuevo.setUsername(username);
        nuevo.setPassword(encoder.encode(datos.password()));
        nuevo.setRol(rolValido(datos.rol()));
        nuevo.setNombreCompleto(normalizarNombre(datos.nombreCompleto()));
        return publico(usuarios.save(nuevo));
    }
    @PutMapping("/{id}/rol")
    @Transactional
    @PreAuthorize("@permisosEstadia.administrador()")
    public Map<String, Object> cambiarRol(@PathVariable Long id, @RequestBody CambioRol datos,
            java.security.Principal principal) {
        Usuario usuario = usuarios.findById(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuario no encontrado"));
        String nuevoRol = rolValido(datos == null ? null : datos.rol());
        if (usuario.getUsername().equals(principal.getName())
                && !"ADMINISTRADOR".equals(nuevoRol))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No puedes retirar tu propio acceso administrativo");
        usuario.setRol(nuevoRol);
        if (datos != null && datos.nombreCompleto() != null) {
            usuario.setNombreCompleto(normalizarNombre(datos.nombreCompleto()));
        }
        return publico(usuarios.save(usuario));
    }
    private boolean coincide(String proporcionada, String guardada) {
        if (proporcionada == null || guardada == null) return false;
        return guardada.startsWith("$2")
                ? claveBcryptValida(proporcionada) && encoder.matches(proporcionada, guardada)
                : guardada.equals(proporcionada);
    }

    private boolean claveBcryptValida(String valor) {
        return valor != null && valor.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private String rolValido(String valor) {
        String rol = valor == null ? "" : valor.trim().toUpperCase(Locale.ROOT);
        if (!ROLES.contains(rol)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rol no permitido");
        return rol;
    }
    private String normalizarNombre(String valor) {
        if (valor == null || valor.isBlank()) return null;
        String nombre = valor.strip();
        if (nombre.codePointCount(0, nombre.length()) > 160)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El nombre completo admite hasta 160 caracteres");
        return nombre;
    }
    private Map<String, Object> publico(Usuario user) {
        Map<String, Object> perfil = new HashMap<>(Map.of("id", user.getId(), "username", user.getUsername(),
                "rol", user.getRol() == null ? "USUARIO" : user.getRol()));
        if (user.getNombreCompleto() != null) perfil.put("nombreCompleto", user.getNombreCompleto());
        return perfil;
    }
    private ResponseStatusException incorrecto() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuario o contraseña incorrectos");
    }
}
