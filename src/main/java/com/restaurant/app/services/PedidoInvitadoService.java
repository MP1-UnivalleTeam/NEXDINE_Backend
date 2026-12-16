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
        String metodo = solicitud.metodoPago().trim().toUpperCase().replace(' ', '_').replace('-', '_');
        boolean transferencia = CatalogoPedidos.METODO_TRANSFERENCIA.equals(metodo);
        boolean tarjeta = CatalogoPedidos.METODO_TARJETA.equals(metodo);
        pagoService.solicitarMetodoPago(null, id, solicitud.metodoPago(), transferencia ? solicitud.cuentaOrigen() : null);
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
        // Pago simulado: la transferencia (PSE) o la tarjeta hechas en la web quedan pagadas al confirmar.
        if (transferencia) {
            pagoService.pagarTransferenciaSimulada(null, id, solicitud.cuentaOrigen(), solicitud.banco());
        } else if (tarjeta) {
            pagoService.pagarTarjetaSimulada(null, id, solicitud.ultimos4());
        }
        return confirmado;
    }
}
