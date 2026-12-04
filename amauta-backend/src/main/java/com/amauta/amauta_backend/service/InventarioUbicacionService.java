package com.amauta.amauta_backend.service;

import com.amauta.amauta_backend.entity.Producto;
import com.amauta.amauta_backend.repository.ProductoRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

/** Physical stock is independent of the pre-existing saleable stock in producto.stock. */
@Service
public class InventarioUbicacionService {
    private static final String AREAS = "((id=4 AND nombre='Recepcion') OR (id=5 AND nombre='Almacen 1') OR (id=6 AND nombre='Almacen 2'))";
    private final JdbcTemplate db;
    private final ProductoRepository productos;
    public InventarioUbicacionService(JdbcTemplate db, ProductoRepository productos) { this.db = db; this.productos = productos; }

    public record Articulo(String nombre, String descripcion, String unidad, Long ubicacionId, java.math.BigDecimal cantidad) { }
    public record Movimiento(Long articuloId, String tipo, Long origenId, Long destinoId, java.math.BigDecimal cantidad, String motivo, Long habitacionId) { }

    public List<Map<String,Object>> ubicaciones() {
        var rows = db.queryForList("SELECT id, nombre FROM ubicacion_inventario WHERE " + AREAS + " ORDER BY id");
        if (rows.size() != 3) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Falta aplicar la migracion de mini inventario");
        return rows;
    }
    public List<Map<String,Object>> articulos() {
        return db.queryForList("SELECT id, nombre, descripcion, unidad FROM producto WHERE codigo LIKE 'INV-%' AND EXISTS (SELECT 1 FROM stock_ubicacion s WHERE s.producto_id=producto.id AND s.ubicacion_id IN (4,5,6)) ORDER BY nombre,id");
    }
    public List<Map<String,Object>> existencias(Long ubicacionId, String busqueda) {
        if (ubicacionId != null) area(ubicacionId);
        return db.queryForList("""
            SELECT p.id AS articulo_id,p.nombre,p.descripcion,p.unidad,u.id AS ubicacion_id,u.nombre AS ubicacion,s.stock AS cantidad
            FROM stock_ubicacion s JOIN producto p ON p.id=s.producto_id JOIN ubicacion_inventario u ON u.id=s.ubicacion_id
            WHERE p.codigo LIKE 'INV-%' AND u.id IN (4,5,6)
            AND (CAST(? AS BIGINT) IS NULL OR u.id=?) AND POSITION(? IN LOWER(p.nombre))>0 ORDER BY p.nombre,u.nombre
            """, ubicacionId, ubicacionId, busqueda == null ? "" : busqueda.trim().toLowerCase(Locale.ROOT));
    }
    public List<Map<String,Object>> historial(Long articuloId, Long ubicacionId) {
        if (ubicacionId != null) area(ubicacionId);
        return db.queryForList("""
            SELECT m.*,o.nombre AS origen,d.nombre AS destino FROM movimiento_stock_ubicacion m
            LEFT JOIN ubicacion_inventario o ON o.id=m.origen_id LEFT JOIN ubicacion_inventario d ON d.id=m.destino_id
            WHERE (m.origen_id IN (4,5,6) OR m.destino_id IN (4,5,6)) AND (CAST(? AS BIGINT) IS NULL OR m.articulo_id=?) AND (CAST(? AS BIGINT) IS NULL OR m.origen_id=? OR m.destino_id=?)
            ORDER BY m.fecha DESC,m.id DESC LIMIT 500
            """, articuloId, articuloId, ubicacionId, ubicacionId, ubicacionId);
    }

    /** Lock the small location catalog in deterministic order, then the product: no inverse-transfer deadlocks. */
    public void bloquearUbicaciones() {
        ubicaciones();
        db.queryForList("SELECT id FROM ubicacion_inventario WHERE id IN (4,5,6) ORDER BY id FOR UPDATE");
    }
    @Transactional
    public Map<String,Object> crear(Articulo data, String usuario) {
        bloquearUbicaciones();
        String nombre = texto(data.nombre(), "Nombre", 255);
        String unidad = texto(data.unidad(), "Unidad", 255);
        String descripcion = opcional(data.descripcion(), 255);
        int cantidad = cantidad(data.cantidad(), true);
        area(data.ubicacionId());
        if (db.queryForObject("SELECT COUNT(*) FROM producto WHERE codigo LIKE 'INV-%' AND EXISTS (SELECT 1 FROM stock_ubicacion s WHERE s.producto_id=producto.id AND s.ubicacion_id IN (4,5,6)) AND LOWER(TRIM(nombre))=?", Integer.class,
                nombre.toLowerCase(Locale.ROOT)) > 0) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "El articulo ya existe. Seleccionalo en Entrada para incorporarlo a otra ubicacion");
        Producto p = new Producto(); p.setCodigo("INV-" + UUID.randomUUID()); p.setNombre(nombre); p.setUnidad(unidad);
        p.setDescripcion(descripcion); p.setStock(0); p.setStockMinimo(0); p.setPrecio(java.math.BigDecimal.ZERO);
        p.setCategoria("INVENTARIO"); p.setEstado("ACTIVO");
        p = productos.saveAndFlush(p);
        fijar(p.getId(), data.ubicacionId(), cantidad);
        if (cantidad > 0) registrar(p, "ENTRADA", cantidad, null, data.ubicacionId(), "Registro inicial", null, usuario);
        return Map.of("id",p.getId(),"mensaje","Articulo registrado");
    }
    @Transactional
    public Map<String,Object> editar(long id, Articulo data) {
        bloquearUbicaciones();
        Producto p = articulo(id);
        String nombre = texto(data.nombre(), "Nombre", 255);
        if (data.cantidad() != null || data.ubicacionId() != null)
            throw new IllegalArgumentException("Las cantidades se modifican mediante un movimiento con motivo");
        if (db.queryForObject("SELECT COUNT(*) FROM producto WHERE codigo LIKE 'INV-%' AND id<>? AND EXISTS (SELECT 1 FROM stock_ubicacion s WHERE s.producto_id=producto.id AND s.ubicacion_id IN (4,5,6)) AND LOWER(TRIM(nombre))=?",
                Integer.class,id,nombre.toLowerCase(Locale.ROOT)) > 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Ya existe otro articulo con ese nombre");
        p.setNombre(nombre); p.setDescripcion(opcional(data.descripcion(),255)); p.setUnidad(texto(data.unidad(),"Unidad",255));
        productos.saveAndFlush(p);
        return Map.of("id",id,"mensaje","Articulo actualizado");
    }
    @Transactional
    public Map<String,Object> mover(Movimiento data, String usuario) {
        bloquearUbicaciones();
        Producto p = articulo(data.articuloId());
        String tipo = texto(data.tipo(),"Tipo",20).toUpperCase(Locale.ROOT);
        if (!Set.of("ENTRADA","SALIDA","TRASLADO","AJUSTE").contains(tipo)) throw new IllegalArgumentException("Tipo no valido");
        int cantidad = cantidad(data.cantidad(), tipo.equals("AJUSTE"));
        String motivo = (tipo.equals("SALIDA") || tipo.equals("AJUSTE")) ? texto(data.motivo(),"Motivo",500) : opcional(data.motivo(),500);
        if (data.habitacionId() != null && (!tipo.equals("SALIDA") || db.queryForObject("SELECT COUNT(*) FROM habitacion WHERE id=?",Integer.class,data.habitacionId()) != 1))
            throw new IllegalArgumentException("Habitacion de destino no valida");
        Long origen = data.origenId(), destino = data.destinoId();
        switch (tipo) {
            case "ENTRADA" -> {
                exigir(origen == null,"Una entrada solo tiene destino"); area(destino);
                fijar(p.getId(),destino,sumar(stock(p.getId(),destino),cantidad));
            }
            case "SALIDA" -> {
                exigir(destino == null,"Una salida solo tiene origen"); area(origen);
                int actual = stock(p.getId(),origen); exigir(cantidad <= actual,"Stock insuficiente");
                fijar(p.getId(),origen,actual-cantidad);
            }
            case "TRASLADO" -> {
                area(origen); area(destino); exigir(!origen.equals(destino),"Selecciona ubicaciones diferentes");
                int actual = stock(p.getId(),origen); exigir(cantidad <= actual,"Stock insuficiente");
                int nuevoDestino = sumar(stock(p.getId(),destino),cantidad);
                fijar(p.getId(),origen,actual-cantidad); fijar(p.getId(),destino,nuevoDestino);
            }
            case "AJUSTE" -> {
                exigir(destino == null,"Un ajuste usa la ubicacion de origen"); area(origen);
                int actual = stock(p.getId(),origen); exigir(actual != cantidad,"El ajuste no cambia la cantidad");
                fijar(p.getId(),origen,cantidad); cantidad -= actual; // Signed delta, never an untracked absolute overwrite.
            }
        }
        registrar(p,tipo,cantidad,origen,destino,motivo,data.habitacionId(),usuario);
        return Map.of("mensaje","Movimiento registrado");
    }
    private void registrar(Producto p,String tipo,int cantidad,Long origen,Long destino,String motivo,Long habitacion,String usuario) {
        Long actor = db.queryForObject("SELECT id FROM usuario WHERE username=?",Long.class,usuario);
        db.update("""
            INSERT INTO movimiento_stock_ubicacion(articulo_id,articulo_nombre,tipo,cantidad,origen_id,destino_id,fecha,usuario_id,usuario,motivo,habitacion_id)
            VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP,?,?,?,?)
            """,p.getId(),p.getNombre(),tipo,cantidad,origen,destino,actor,usuario,motivo,habitacion);
    }
    private Producto articulo(Long id) {
        if (id == null) throw new IllegalArgumentException("Selecciona un articulo");
        Producto p = productos.buscarParaActualizar(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Articulo no encontrado"));
        exigir(p.getCodigo() != null && p.getCodigo().startsWith("INV-")
            && db.queryForObject("SELECT COUNT(*) FROM stock_ubicacion WHERE producto_id=? AND ubicacion_id IN (4,5,6)",Integer.class,id)>0,
            "Selecciona un articulo del mini inventario"); return p;
    }
    private void area(Long id) {
        exigir(id != null && db.queryForObject("SELECT COUNT(*) FROM ubicacion_inventario WHERE id=? AND " + AREAS,Integer.class,id)==1,
                "Selecciona Recepcion, Almacen 1 o Almacen 2");
    }
    private int stock(long id,Long area) {
        var rows = db.queryForList("SELECT stock FROM stock_ubicacion WHERE producto_id=? AND ubicacion_id=?",Integer.class,id,area);
        return rows.isEmpty() ? 0 : rows.getFirst();
    }
    private void fijar(long id,Long area,int cantidad) {
        if (db.update("UPDATE stock_ubicacion SET stock=? WHERE producto_id=? AND ubicacion_id=?",cantidad,id,area)==0)
            db.update("INSERT INTO stock_ubicacion(producto_id,ubicacion_id,stock) VALUES (?,?,?)",id,area,cantidad);
    }
    private static int sumar(int a,int b) { try { return Math.addExact(a,b); } catch (ArithmeticException ex) { throw new IllegalArgumentException("La cantidad supera el limite permitido"); } }
    private static int cantidad(java.math.BigDecimal value,boolean cero) {
        exigir(value != null,"Cantidad obligatoria"); int result;
        try { result=value.intValueExact(); } catch (ArithmeticException ex) { throw new IllegalArgumentException("La cantidad debe ser entera y estar dentro del limite permitido"); }
        exigir(cero ? result>=0 : result>0,"Cantidad no valida"); return result;
    }
    private static String texto(String value,String campo,int max) { String result=opcional(value,max); exigir(!result.isEmpty(),campo+" es obligatorio"); return result; }
    private static String opcional(String value,int max) { String result=value==null?"":value.trim(); exigir(result.length()<=max,"Texto demasiado largo (maximo "+max+")"); return result; }
    private static void exigir(boolean condition,String message) { if(!condition) throw new IllegalArgumentException(message); }
}
