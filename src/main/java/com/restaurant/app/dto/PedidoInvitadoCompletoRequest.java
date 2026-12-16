package com.restaurant.app.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Pedido de invitado o cliente completo (datos, productos, propina, cupón y pago) en una sola petición. */
public record PedidoInvitadoCompletoRequest(
        String nombre,
        String telefono,
        String tipoServicio,
        String direccion,
        String referencia,
        UUID sucursalId,
        String correo,
        String metodoPago,
        String cuentaOrigen,
        String banco,
        String ultimos4,
        String propinaTipo,
        BigDecimal propinaValor,
        BigDecimal propinaPorcentaje,
        String cuponCodigo,
        List<Item> items) {

    public record Item(UUID productoId, int cantidad, List<UUID> opcionIds, String observaciones) {
    }
}
