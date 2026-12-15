package com.restaurant.app.services;

import com.restaurant.app.model.Pedido;
import com.restaurant.app.model.Sucursal;
import com.restaurant.app.model.Usuario;
import com.restaurant.app.repository.PedidoRepository;
import com.restaurant.app.repository.SucursalRepository;
import com.restaurant.app.util.CatalogoPedidos;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class PagoService {

    private static final Set<String> ROLES_PERSONAL = Set.of(
            "MESERO", "COCINERO", "ADMINISTRADOR", "SUPERADMIN");
    private static final Set<String> ROLES_CONFIRMACION = Set.of(
            "MESERO", "ADMINISTRADOR", "SUPERADMIN");

    /**
     * Simulación académica: sin pasarela real, la transferencia hecha por el cliente en la web
     * se da por pagada. Con pagos reales hay que ponerlo en false (PAGO_SIMULADO=false).
     */
    @Value("${pago.simulado:true}")
    private boolean pagoSimulado = true;

    private final PedidoRepository pedidoRepository;
    private final PedidoService pedidoService;
    private final MesaService mesaService;
    private final UsuarioContextService usuarioContextService;
    private final NotificacionService notificacionService;
    private final SucursalRepository sucursalRepository;

    public PagoService(PedidoRepository pedidoRepository,
                       PedidoService pedidoService,
                       MesaService mesaService,
                       UsuarioContextService usuarioContextService,
                       NotificacionService notificacionService,
                       SucursalRepository sucursalRepository) {
        this.pedidoRepository = pedidoRepository;
        this.pedidoService = pedidoService;
        this.mesaService = mesaService;
        this.usuarioContextService = usuarioContextService;
        this.notificacionService = notificacionService;
        this.sucursalRepository = sucursalRepository;
    }

    public Pedido solicitarMetodoPago(Usuario usuario, UUID pedidoId, String metodo) {
        return solicitarMetodoPago(usuario, pedidoId, metodo, null);
    }

    /**
     * RF032: en una transferencia hecha desde la web el cliente indica su celular Nequi,
     * y a esa cuenta irá un eventual reembolso. En el punto de venta no se pide.
     */
    @Transactional
    public Pedido solicitarMetodoPago(Usuario usuario, UUID pedidoId, String metodo, String cuentaOrigen) {
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        String normalizado = metodo == null ? ""
                : metodo.trim().toUpperCase(Locale.ROOT)
                .replace(' ', '_').replace('-', '_');
        if (!CatalogoPedidos.METODOS_PAGO.contains(normalizado)) {
            throw new IllegalArgumentException("El método de pago no es válido.");
        }
        if (CatalogoPedidos.PAGO_PAGADO.equals(pedido.getPagoEstado())) {
            throw new IllegalArgumentException("El pedido ya tiene un pago confirmado.");
        }
        if (CatalogoPedidos.ESTADO_CANCELADO.equals(pedido.getEstado())) {
            throw new IllegalArgumentException(
                    "No se puede seleccionar un método de pago para un pedido cancelado.");
        }
        if (CatalogoPedidos.METODO_CONTRA_ENTREGA.equals(normalizado)
                && !CatalogoPedidos.TIPO_DOMICILIO.equals(pedido.getTipoServicio())) {
            throw new IllegalArgumentException(
                    "El pago contra entrega solo está disponible para pedidos a domicilio.");
        }
        String cuenta = null;
        if (CatalogoPedidos.METODO_TRANSFERENCIA.equals(normalizado) && cuentaOrigen != null && !cuentaOrigen.isBlank()) {
            cuenta = cuentaOrigen.replaceAll("\\s", "");
            // PSE: número de cuenta bancaria o celular (Nequi/Daviplata) desde el que transfiere.
            if (!cuenta.matches("\\d{6,20}")) {
                throw new IllegalArgumentException("El número de cuenta debe tener entre 6 y 20 dígitos.");
            }
        }
        if (normalizado.equals(pedido.getPagoMetodo())) {
            if (cuenta != null) {
                pedido.setPagoCuentaOrigen(cuenta);
                return pedidoRepository.save(pedido);
            }
            return pedido;
        }

        pedido.setPagoCuentaOrigen(cuenta);
        pedido.setPagoMetodo(normalizado);
        pedido.setPagoEstado(CatalogoPedidos.PAGO_PENDIENTE);
        pedido.setPagoImporteRecibido(null);
        pedido.setPagoCambio(null);
        return pedidoRepository.save(pedido);
    }

    @Transactional
    public Pedido registrarMontoEfectivo(Usuario usuario, UUID pedidoId,
                                         BigDecimal montoRecibido) {
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        if (montoRecibido == null || montoRecibido.signum() <= 0) {
            throw new IllegalArgumentException("El monto recibido debe ser un valor positivo.");
        }
        if (CatalogoPedidos.PAGO_PAGADO.equals(pedido.getPagoEstado())) {
            throw new IllegalArgumentException("El pedido ya tiene un pago confirmado.");
        }
        if (CatalogoPedidos.ESTADO_CANCELADO.equals(pedido.getEstado())) {
            throw new IllegalArgumentException(
                    "No se puede registrar un monto para un pedido cancelado.");
        }

        BigDecimal total = pedidoService.obtenerTotalCalculado(pedidoId);
        if (montoRecibido.compareTo(total) < 0) {
            throw new IllegalArgumentException(
                    "El monto recibido es insuficiente. El total del pedido es "
                            + total.toPlainString() + ".");
        }

        String metodo = pedido.getPagoMetodo() == null
                ? CatalogoPedidos.METODO_EFECTIVO : pedido.getPagoMetodo();
        if (!CatalogoPedidos.METODO_EFECTIVO.equals(metodo)
                && !CatalogoPedidos.METODO_CONTRA_ENTREGA.equals(metodo)) {
            throw new IllegalArgumentException(
                    "El método de pago seleccionado no permite registrar monto en efectivo.");
        }

        BigDecimal recibido = montoRecibido.setScale(2, RoundingMode.HALF_UP);
        pedido.setPagoMetodo(metodo);
        pedido.setPagoImporteRecibido(recibido);
        pedido.setPagoCambio(recibido.subtract(total).setScale(2, RoundingMode.HALF_UP));
        pedido.setPagoEstado(CatalogoPedidos.PAGO_PENDIENTE);
        return pedidoRepository.save(pedido);
    }

    @Transactional
    public Pedido registrarPagoEnLinea(Usuario usuario, UUID pedidoId,
                                       BigDecimal montoPagado,
                                       String referencia,
                                       boolean anticipo) {
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        if (montoPagado == null || montoPagado.signum() <= 0) {
            throw new IllegalArgumentException("El monto pagado debe ser mayor que cero.");
        }
        if (referencia == null || referencia.isBlank()) {
            throw new IllegalArgumentException("La referencia del pago en línea es obligatoria.");
        }
        if (CatalogoPedidos.PAGO_PAGADO.equals(pedido.getPagoEstado())) {
            throw new IllegalArgumentException("El pedido ya tiene un pago confirmado.");
        }
        if (CatalogoPedidos.ESTADO_CANCELADO.equals(pedido.getEstado())) {
            throw new IllegalArgumentException(
                    "No se puede registrar un pago para un pedido cancelado.");
        }

        String referenciaNormalizada = referencia.trim();
        if (referenciaNormalizada.length() > 100) {
            throw new IllegalArgumentException("La referencia admite hasta 100 caracteres.");
        }

        BigDecimal total = pedidoService.obtenerTotalCalculado(pedidoId);
        BigDecimal pagado = montoPagado.setScale(2, RoundingMode.HALF_UP);
        pedido.setPagoMetodo(CatalogoPedidos.METODO_ONLINE);
        pedido.setPagoImporteRecibido(pagado);
        pedido.setPagoCambio(BigDecimal.ZERO);
        pedido.setPagoReferencia(referenciaNormalizada);
        pedido.setPagoAnticipo(anticipo);
        pedido.setPagoFechaActualizacion(LocalDateTime.now());
        pedido.setPagoEstado(anticipo && pagado.compareTo(total) < 0
                ? "PARCIAL" : (pagado.compareTo(total) >= 0
                ? CatalogoPedidos.PAGO_PAGADO : "PENDIENTE"));
        Pedido guardado = pedidoRepository.save(pedido);

        if (CatalogoPedidos.PAGO_PAGADO.equals(guardado.getPagoEstado())) {
            notificacionService.registrarPagoExitoso(guardado, pagado);
            publicarNotificacionDespuesDelCommit(guardado, pagado);
        }
        return guardado;
    }

    @Transactional
    public Pedido confirmarPago(Usuario usuario, UUID pedidoId) {
        if (usuario == null || usuario.getRol() == null
                || !ROLES_CONFIRMACION.contains(usuario.getRol())) {
            throw new IllegalStateException(
                    "Se requiere personal autorizado para confirmar el pago.");
        }
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        if (CatalogoPedidos.PAGO_PAGADO.equals(pedido.getPagoEstado())) {
            throw new IllegalArgumentException("El pago ya fue confirmado.");
        }
        if (CatalogoPedidos.ESTADO_CANCELADO.equals(pedido.getEstado())) {
            throw new IllegalArgumentException(
                    "No se puede confirmar el pago de un pedido cancelado.");
        }

        return marcarPagado(pedido);
    }

    /** Pago simulado de una transferencia hecha por el dueño del pedido (cliente o invitado). */
    public Pedido pagarTransferenciaSimulada(Usuario actor, UUID pedidoId, String cuentaOrigen) {
        return pagarTransferenciaSimulada(actor, pedidoId, cuentaOrigen, null);
    }

    /**
     * Transferencia PSE simulada: se guarda el banco (en la referencia del pago) y el número
     * de cuenta desde el que paga; a esa misma cuenta irá un eventual reembolso.
     */
    @Transactional
    public Pedido pagarTransferenciaSimulada(Usuario actor, UUID pedidoId, String cuentaOrigen, String banco) {
        if (!pagoSimulado) {
            throw new IllegalStateException("El pago simulado está desactivado.");
        }
        if (cuentaOrigen == null || cuentaOrigen.isBlank()) {
            throw new IllegalArgumentException("Indica el número de cuenta desde el que transfieres.");
        }
        solicitarMetodoPago(actor, pedidoId, CatalogoPedidos.METODO_TRANSFERENCIA, cuentaOrigen);
        Pedido pedido = cargarPedidoAutorizado(actor, pedidoId);
        if (banco != null && !banco.isBlank()) {
            String referencia = "PSE · " + banco.trim();
            pedido.setPagoReferencia(referencia.length() > 100 ? referencia.substring(0, 100) : referencia);
        }
        pedido.setPagoImporteRecibido(pedidoService.obtenerTotalCalculado(pedidoId).setScale(2, RoundingMode.HALF_UP));
        pedido.setPagoCambio(BigDecimal.ZERO);
        pedido.setPagoFechaActualizacion(LocalDateTime.now());
        return marcarPagado(pedido);
    }

    /**
     * Pago simulado con tarjeta hecho por el dueño del pedido. Los datos de la tarjeta nunca
     * llegan al servidor: solo los últimos 4 dígitos, para devolver un reembolso a esa tarjeta.
     */
    @Transactional
    public Pedido pagarTarjetaSimulada(Usuario actor, UUID pedidoId, String ultimos4) {
        if (!pagoSimulado) {
            throw new IllegalStateException("El pago simulado está desactivado.");
        }
        String digitos = ultimos4 == null ? "" : ultimos4.replaceAll("\\s", "");
        if (!digitos.matches("\\d{4}")) {
            throw new IllegalArgumentException("Indica los últimos 4 dígitos de la tarjeta.");
        }
        solicitarMetodoPago(actor, pedidoId, CatalogoPedidos.METODO_TARJETA, null);
        Pedido pedido = cargarPedidoAutorizado(actor, pedidoId);
        pedido.setPagoCuentaOrigen(digitos);
        pedido.setPagoReferencia(CatalogoPedidos.REFERENCIA_TARJETA_SIMULADA);
        pedido.setPagoImporteRecibido(pedidoService.obtenerTotalCalculado(pedidoId).setScale(2, RoundingMode.HALF_UP));
        pedido.setPagoCambio(BigDecimal.ZERO);
        pedido.setPagoFechaActualizacion(LocalDateTime.now());
        return marcarPagado(pedido);
    }

    private Pedido marcarPagado(Pedido pedido) {
        pedido.setPagoEstado(CatalogoPedidos.PAGO_PAGADO);
        Pedido guardado = pedidoRepository.save(pedido);

        if (pedido.getMesaId() != null) {
            mesaService.liberarMesaSiCorresponde(pedido.getMesaId());
        }

        BigDecimal monto = pedido.getPagoImporteRecibido() != null
                ? pedido.getPagoImporteRecibido()
                : (pedido.getTotal() != null ? pedido.getTotal() : BigDecimal.ZERO);
        notificacionService.registrarPagoExitoso(guardado, monto);
        publicarNotificacionDespuesDelCommit(guardado, monto);
        return guardado;
    }

    @Transactional
    public Pedido cancelarPago(Usuario usuario, UUID pedidoId) {
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        if (CatalogoPedidos.ESTADO_CANCELADO.equals(pedido.getEstado())) {
            throw new IllegalArgumentException("No se puede cancelar el pago de un pedido cancelado.");
        }

        String estadoPago = pedido.getPagoEstado() == null
                ? CatalogoPedidos.PAGO_PENDIENTE
                : pedido.getPagoEstado();
        if (CatalogoPedidos.PAGO_CANCELADO.equals(estadoPago)
                || "RECHAZADO".equals(estadoPago)) {
            throw new IllegalArgumentException("El pago no se puede cancelar en su estado actual.");
        }
        if (!CatalogoPedidos.PAGO_PENDIENTE.equals(estadoPago)
                && !CatalogoPedidos.PAGO_PARCIAL.equals(estadoPago)
                && !CatalogoPedidos.PAGO_PAGADO.equals(estadoPago)) {
            throw new IllegalStateException("El pago no está activo y no puede cancelarse.");
        }

        String metodo = pedido.getPagoMetodo() == null ? "" : pedido.getPagoMetodo();
        if (metodo.isBlank() || CatalogoPedidos.METODO_TARJETA.equals(metodo)
                || CatalogoPedidos.METODO_ONLINE.equals(metodo)) {
            throw new IllegalArgumentException(
                    "Solo se puede cancelar un pago local con método EFECTIVO, TRANSFERENCIA o CONTRA_ENTREGA.");
        }

        pedido.setPagoEstado(CatalogoPedidos.PAGO_CANCELADO);
        pedido.setPagoMetodo("");
        pedido.setPagoImporteRecibido(BigDecimal.ZERO);
        pedido.setPagoCambio(BigDecimal.ZERO);
        pedido.setPagoReferencia(null);
        pedido.setPagoAnticipo(false);
        pedido.setPagoFechaActualizacion(LocalDateTime.now());
        Pedido guardado = pedidoRepository.save(pedido);

        if (!CatalogoPedidos.ESTADOS_FINALES.contains(pedido.getEstado())
                && pedido.getMesaId() != null) {
            mesaService.ocuparMesa(pedido.getMesaId());
        }
        publicarEstadoPagoDespuesDelCommit(guardado, BigDecimal.ZERO);
        return guardado;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> obtenerPago(Usuario usuario, UUID pedidoId) {
        Pedido pedido = cargarPedidoAutorizado(usuario, pedidoId);
        Map<String, Object> respuesta = new LinkedHashMap<>();
        respuesta.put("pedidoId", pedido.getId());
        respuesta.put("numeroSeguimiento", pedido.getNumeroSeguimiento());
        respuesta.put("estado", pedido.getEstado());
        respuesta.put("tipoServicio", pedido.getTipoServicio());
        respuesta.put("pagoMetodo", pedido.getPagoMetodo() == null ? "" : pedido.getPagoMetodo());
        respuesta.put("pagoEstado", pedido.getPagoEstado() == null ? "" : pedido.getPagoEstado());
        respuesta.put("pagoImporteRecibido", pedido.getPagoImporteRecibido() == null
                ? BigDecimal.ZERO : pedido.getPagoImporteRecibido());
        respuesta.put("pagoCambio", pedido.getPagoCambio() == null
                ? BigDecimal.ZERO : pedido.getPagoCambio());
        respuesta.put("pagoReferencia", pedido.getPagoReferencia() == null
                ? "" : pedido.getPagoReferencia());
        respuesta.put("pagoCuentaOrigen", pedido.getPagoCuentaOrigen() == null ? "" : pedido.getPagoCuentaOrigen());
        respuesta.put("pagoAnticipo", pedido.isPagoAnticipo());
        respuesta.put("pagoFechaActualizacion", pedido.getPagoFechaActualizacion());
        respuesta.put("total", pedidoService.obtenerTotalCalculado(pedidoId));
        return respuesta;
    }

    private void publicarEstadoPagoDespuesDelCommit(Pedido pedido, BigDecimal monto) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notificacionService.publicarEstadoPago(pedido, monto);
                }
            });
        } else {
            notificacionService.publicarEstadoPago(pedido, monto);
        }
    }

    private Pedido cargarPedidoAutorizado(Usuario usuario, UUID pedidoId) {
        Pedido pedido = pedidoRepository.findById(pedidoId)
                .orElseThrow(() -> new IllegalArgumentException("Pedido no encontrado."));
        if (usuario == null) {
            return pedido;
        }
        if (usuario.getRol() == null || !ROLES_PERSONAL.contains(usuario.getRol())) {
            throw new IllegalStateException("Se requiere una sesión de personal autorizado.");
        }
        if (pedido.getSucursalId() == null) {
            throw new IllegalStateException("El pedido no está asociado a una sucursal.");
        }

        Sucursal sucursal = sucursalRepository.findById(pedido.getSucursalId())
                .orElseThrow(() -> new IllegalStateException("La sucursal del pedido no existe."));
        UsuarioContextService.UsuarioContext contexto = usuarioContextService.obtenerContexto(usuario);
        if (!sucursal.getRestauranteId().equals(contexto.getRestauranteId())
                || (contexto.getSucursalId() != null
                && !contexto.getSucursalId().equals(sucursal.getId()))) {
            throw new IllegalStateException("No tiene permisos sobre este pedido.");
        }
        return pedido;
    }

    private void publicarNotificacionDespuesDelCommit(Pedido pedido, BigDecimal monto) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notificacionService.publicarPagoExitoso(pedido, monto);
                }
            });
        } else {
            notificacionService.publicarPagoExitoso(pedido, monto);
        }
    }
}
