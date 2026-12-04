package com.amauta.amauta_backend.controller;

import com.amauta.amauta_backend.service.InventarioUbicacionService;
import org.springframework.web.bind.annotation.*;
import java.security.Principal;
import java.util.*;

/** Uses the existing /api/stock-ubicacion/** session, role and CSRF policy. */
@RestController
@RequestMapping("/api/stock-ubicacion")
public class InventarioUbicacionController {
    private final InventarioUbicacionService service;
    public InventarioUbicacionController(InventarioUbicacionService service) { this.service=service; }
    @GetMapping("/ubicaciones") public List<Map<String,Object>> ubicaciones() { return service.ubicaciones(); }
    @GetMapping("/articulos") public List<Map<String,Object>> articulos() { return service.articulos(); }
    @GetMapping("/existencias") public List<Map<String,Object>> existencias(@RequestParam(required=false) Long ubicacionId,
            @RequestParam(defaultValue="") String busqueda) { return service.existencias(ubicacionId,busqueda); }
    @GetMapping("/movimientos") public List<Map<String,Object>> historial(@RequestParam(required=false) Long articuloId,
            @RequestParam(required=false) Long ubicacionId) { return service.historial(articuloId,ubicacionId); }
    @PostMapping("/articulos") public Map<String,Object> crear(@RequestBody InventarioUbicacionService.Articulo data,Principal usuario) { return service.crear(data,usuario.getName()); }
    @PutMapping("/articulos/{id}") public Map<String,Object> editar(@PathVariable long id,@RequestBody InventarioUbicacionService.Articulo data) { return service.editar(id,data); }
    @PostMapping("/movimientos") public Map<String,Object> mover(@RequestBody InventarioUbicacionService.Movimiento data,Principal usuario) { return service.mover(data,usuario.getName()); }
}
