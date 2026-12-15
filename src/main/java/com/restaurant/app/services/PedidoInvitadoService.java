package com.restaurant.app.services;

import com.restaurant.app.dto.PedidoInvitadoCompletoRequest;
import com.restaurant.app.model.Pedido;
import com.restaurant.app.repository.ProductoRepository;
import com.restaurant.app.util.CatalogoPedidos;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Crea, confirma y deja listo el método de pago de un pedido en UNA transacción:
 * si un producto no está disponible o el pago es inválido no queda ningún pedido a medias.
 */
@Service
public class PedidoInvitadoService {

    private final PedidoService pedidoService;
    private final PagoService pagoService;
    private final ProductoRepository productoRepository;

    public PedidoInvitadoService(PedidoService pedidoService, PagoService pagoService,
                                 ProductoRepository productoRepository) {
        this.pedidoService = pedidoService;
        this.pagoService = pagoService;
        this.productoRepository = productoRepository;
    }

    @Transactional
    public Pedido crearCompleto(PedidoInvitadoCompletoRequest solicitud, UUID clienteId, String correoAviso) {
        if (solicitud.items() == null || solicitud.items().isEmpty()) {
            throw new IllegalArgumentException("El pedido no tiene productos.");
        }
        if (solicitud.metodoPago() == null || solicitud.metodoPago().isBlank()) {
            throw new IllegalArgumentException("Selecciona un método de pago para continuar.");
        }
        Pedido pedido = pedidoService.crearPedidoInvitado(solicitud.nombre().trim(), solicitud.telefono().trim(),
                solicitud.tipoServicio(), solicitud.direccion(), solicitud.referencia(), solicitud.sucursalId(),
                null, clienteId, correoAviso);
        UUID id = pedido.getId();
        pagoService.solicitarMetodoPago(null, id, solicitud.metodoPago(), solicitud.cuentaOrigen());
        for (PedidoInvitadoCompletoRequest.Item item : solicitud.items()) {
            try {
                pedidoService.agregarItem(id, item.productoId(), item.cantidad(), item.opcionIds(), item.observaciones());
            } catch (IllegalArgumentException e) {
                String nombre = productoRepository.findById(item.productoId())
                        .map(p -> p.getNombre()).orElse("Un producto");
                throw new IllegalArgumentException(nombre + ": " + e.getMessage());
            }
        }
        Pedido confirmado = pedidoService.confirmarPedido(id, solicitud.propinaTipo(), solicitud.propinaValor(),
                solicitud.propinaPorcentaje(), solicitud.cuponCodigo());
        if (CatalogoPedidos.METODO_TRANSFERENCIA.equals(
                solicitud.metodoPago().trim().toUpperCase().replace(' ', '_').replace('-', '_'))) {
            // Pago simulado: la transferencia hecha en la web queda pagada al confirmar.
            pagoService.pagarTransferenciaSimulada(null, id, solicitud.cuentaOrigen());
        }
        return confirmado;
    }
}
