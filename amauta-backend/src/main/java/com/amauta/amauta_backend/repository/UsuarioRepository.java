package com.amauta.amauta_backend.repository;

import com.amauta.amauta_backend.entity.Usuario;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface UsuarioRepository extends JpaRepository<Usuario, Long> {
    Optional<Usuario> findByUsername(String username);

    @Modifying
    @Transactional
    @Query("update Usuario u set u.password = :nueva where u.username = :usuario and u.password = :guardada")
    int actualizarContrasena(String usuario, String guardada, String nueva);


    Optional<Usuario> findByUsernameAndPassword(
            String username,
            String password
    );
}
