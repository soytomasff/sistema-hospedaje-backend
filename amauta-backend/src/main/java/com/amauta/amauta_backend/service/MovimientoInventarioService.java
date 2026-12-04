package com.amauta.amauta_backend.service;

import com.amauta.amauta_backend.entity.MovimientoInventario;
import com.amauta.amauta_backend.entity.Producto;
import com.amauta.amauta_backend.repository.MovimientoInventarioRepository;
import com.amauta.amauta_backend.repository.ProductoRepository;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class MovimientoInventarioService {

    private final MovimientoInventarioRepository movimientoRepository;
    private final ProductoRepository productoRepository;

    public MovimientoInventarioService(
            MovimientoInventarioRepository movimientoRepository,
            ProductoRepository productoRepository
    ) {
        this.movimientoRepository = movimientoRepository;
        this.productoRepository = productoRepository;
    }

    public List<MovimientoInventario> listar() {
        return movimientoRepository.findAll();
    }

    @Transactional
    public MovimientoInventario guardar(MovimientoInventario movimiento) {

        // A POST appends an immutable movement; accepting an ID could overwrite history
        // while applying the stock change for a second time.
        if (movimiento.getId() != null) {
            throw new IllegalArgumentException("Un movimiento nuevo no debe incluir ID");
        }

        if (movimiento.getProducto() == null || movimiento.getProducto().getId() == null) {
            throw new IllegalArgumentException("Debe seleccionar un producto");
        }

        if (movimiento.getTipoMovimiento() == null || movimiento.getTipoMovimiento().trim().isEmpty()) {
            throw new IllegalArgumentException("Debe seleccionar un tipo de movimiento");
        }

        if (movimiento.getCantidad() == null || movimiento.getCantidad() <= 0) {
            throw new IllegalArgumentException("La cantidad debe ser mayor a 0");
        }

        Producto producto = productoRepository.buscarParaActualizar(movimiento.getProducto().getId())
                .orElseThrow(() -> new IllegalArgumentException("Producto no encontrado"));

        String tipo = movimiento.getTipoMovimiento().trim().toUpperCase(java.util.Locale.ROOT);
        if (producto.getStock() == null) producto.setStock(0);
        if (producto.getStock() < 0) {
            throw new IllegalArgumentException("El producto tiene stock negativo; requiere revisión antes de registrar movimientos");
        }

        switch (tipo) {
            case "ENTRADA":
                if (movimiento.getCantidad() > Integer.MAX_VALUE - producto.getStock()) {
                    throw new IllegalArgumentException("La entrada supera el stock máximo permitido");
                }
                producto.setStock(producto.getStock() + movimiento.getCantidad());
                break;

            case "SALIDA":
            case "DANADO":
            case "EXTRAVIADO":
                if (producto.getStock() < movimiento.getCantidad()) {
                    throw new IllegalArgumentException("Stock insuficiente");
                }

                producto.setStock(producto.getStock() - movimiento.getCantidad());
                break;

            default:
                throw new IllegalArgumentException("Tipo de movimiento no valido");
        }

        productoRepository.save(producto);

        movimiento.setProducto(producto);
        movimiento.setTipoMovimiento(tipo);
        movimiento.setFecha(LocalDateTime.now());

        return movimientoRepository.save(movimiento);
    }
}
