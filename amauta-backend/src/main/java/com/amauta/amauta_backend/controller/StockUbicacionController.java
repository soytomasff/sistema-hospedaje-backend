package com.amauta.amauta_backend.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/stock-ubicacion")
public class StockUbicacionController {

    private final JdbcTemplate jdbcTemplate;
    private final com.amauta.amauta_backend.service.InventarioUbicacionService inventario;

    public StockUbicacionController(JdbcTemplate jdbcTemplate, com.amauta.amauta_backend.service.InventarioUbicacionService inventario) {
        this.jdbcTemplate = jdbcTemplate;
        this.inventario = inventario;
    }

    @GetMapping
    public List<Map<String, Object>> listarStockPorUbicacion() {

        String sql = """
            SELECT 
                p.id AS producto_id,
                p.codigo,
                p.nombre AS producto,
                COALESCE(SUM(CASE WHEN u.nombre = 'Almacen principal' THEN su.stock ELSE 0 END), 0) AS almacen_principal,
                COALESCE(SUM(CASE WHEN u.nombre = 'Administracion' THEN su.stock ELSE 0 END), 0) AS administracion,
                COALESCE(SUM(CASE WHEN u.nombre = 'Habitaciones' THEN su.stock ELSE 0 END), 0) AS habitaciones,
                
                COALESCE(SUM(CASE WHEN u.nombre IN ('Almacen principal','Administracion','Habitaciones') THEN su.stock ELSE 0 END), 0) AS total
            FROM producto p
            LEFT JOIN stock_ubicacion su ON su.producto_id = p.id
            LEFT JOIN ubicacion_inventario u ON u.id = su.ubicacion_id
            WHERE u.id NOT IN (4,5,6) AND u.nombre IN ('Almacen principal','Administracion','Habitaciones')
            GROUP BY p.id, p.codigo, p.nombre
            ORDER BY p.nombre
        """;

        return jdbcTemplate.queryForList(sql);
    }

    @PostMapping("/guardar")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, String> guardarStock(@RequestBody Map<String, Object> body) {
        throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                "El inventario anterior es de solo consulta. Usa los movimientos del mini inventario");
    }
}
