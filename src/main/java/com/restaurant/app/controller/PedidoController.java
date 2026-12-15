package com.restaurant.app.controller;

import com.restaurant.app.dto.PedidoInvitadoCompletoRequest;
import com.restaurant.app.dto.PedidoManualRequest;
import com.restaurant.app.services.PedidoInvitadoService;
import com.restaurant.app.model.ItemPedido;
import com.restaurant.app.model.Pedido;
import com.restaurant.app.model.Usuario;
import com.restaurant.app.services.PagoService;
import com.restaurant.app.services.PedidoEventosService;
import com.restaurant.app.services.PedidoService;
import com.restaurant.app.services.ReembolsoService;
import com.restaurant.app.services.StripePaymentService;
import com.restaurant.app.util.PedidosSesionHttp;
import com.stripe.exception.StripeException;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/pedidos")
public class PedidoController {

    private static final Logger logger = LoggerFactory.getLogger(PedidoController.class);

    private final PedidoService pedidoService;
    private final PedidoInvitadoService pedidoInvitadoService;
    private final PagoService pagoService;
    private final PedidoEventosService eventosService;
    private final StripePaymentService stripePaymentService;
    private final ReembolsoService reembolsoService;

    public PedidoController(PedidoService pedidoService,
                            PedidoInvitadoService pedidoInvitadoService,
                            PagoService pagoService,
                            PedidoEventosService eventosService,
                            StripePaymentService stripePaymentService,
                            ReembolsoService reembolsoService) {
        this.reembolsoService = reembolsoService;
        this.pedidoService = pedidoService;
        this.pedidoInvitadoService = pedidoInvitadoService;
        this.pagoService = pagoService;
        this.eventosService = eventosService;
        this.stripePaymentService = stripePaymentService;
    }

    @PostMapping("/manual")
    public ResponseEntity<?> crearPedidoManual(@RequestBody PedidoManualRequest solicitud,
                                               HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esMeseroOAdmin(usuario)) {
            return ResponseEntity.status(403).body(Map.of("error", "No tiene permisos para registrar pedidos."));
        }
        try {
            Pedido pedido = pedidoService.crearPedidoManual(usuario, solicitud);
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible registrar el pedido manual"));
        }
    }

    @GetMapping("/activos")
    public ResponseEntity<?> listarActivos(HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esPersonal(usuario)) {
            return ResponseEntity.status(403).body(Map.of("error", "No tiene permisos para consultar pedidos."));
        }
        try {
            return ResponseEntity.ok(pedidoService.listarPedidosActivos(usuario));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/mesas/{mesaId}/pedidos")
    public ResponseEntity<?> listarPedidosDeMesa(@PathVariable UUID mesaId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esPersonal(usuario)) {
            return ResponseEntity.status(403).body(Map.of("error", "No tiene permisos para consultar pedidos."));
        }
        try {
            return ResponseEntity.ok(pedidoService.listarPedidosDeMesa(usuario, mesaId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/{pedidoId}/estado")
    public ResponseEntity<?> actualizarEstado(@PathVariable UUID pedidoId,
                                              @RequestParam String estado,
                                              @RequestParam(required = false) String motivo,
                                              HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esPersonal(usuario)) {
            return ResponseEntity.status(403).body(Map.of("error", "No tiene permisos para actualizar pedidos."));
        }
        try {
            Pedido pedido = pedidoService.actualizarEstado(usuario, pedidoId, estado, motivo);
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    /**
     * RF009 + RF033: cancela un pedido que todavía no pasó a preparación.
     * Lo puede hacer el personal de la sucursal o el propio cliente, y siempre
     * exige un motivo.
     */
    @PostMapping("/{pedidoId}/cancelar")
    public ResponseEntity<?> cancelarPedido(@PathVariable UUID pedidoId,
                                            @RequestParam(required = false) String motivo,
                                            HttpSession session) {
        Usuario usuario = usuarioActual(session);
        try {
            Pedido pedido;
            if (usuario != null && esPersonal(usuario)) {
                pedido = pedidoService.cancelarPedido(usuario, pedidoId, motivo);
            } else if (esDuenoDelPedido(usuario, pedidoId, session)) {
                pedido = pedidoService.cancelarPedidoPropio(pedidoId, motivo);
            } else {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    /** RF032: qué pasará (o pasó) con el dinero de este pedido; lo ve su dueño o el personal. */
    @GetMapping("/{pedidoId}/reembolso")
    public ResponseEntity<?> estadoReembolso(@PathVariable UUID pedidoId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok(reembolsoService.estadoParaCliente(pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** RF010: historial de pedidos del cliente que inició sesión. */
    @GetMapping("/mis-pedidos")
    public ResponseEntity<?> listarMisPedidos(HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!"CLIENTE".equals(usuario.getRol())) {
            return ResponseEntity.status(403)
                    .body(Map.of("error", "El historial de pedidos es para clientes."));
        }
        return ResponseEntity.ok(pedidoService.listarPedidosCliente(usuario.getId()));
    }

    // El tipo debe ser ResponseEntity<SseEmitter>: con ResponseEntity<?> Spring busca un conversor
    // JSON para text/event-stream, no lo encuentra y responde 500. EventSource no lee el cuerpo
    // de los errores, así que 401/403 van sin cuerpo.
    @GetMapping("/activos/eventos")
    public ResponseEntity<SseEmitter> escucharCambios(HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esPersonal(usuario)) {
            return ResponseEntity.status(403).build();
        }
        try {
            List<UUID> sucursalIds = pedidoService.sucursalesParaEventos(usuario);
            SseEmitter emitter = eventosService.suscribir(sucursalIds);
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .body(emitter);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).build();
        }
    }

    /** Crea el pedido completo (productos, propina, cupón y pago) de una vez: todo o nada. */
    @PostMapping("/invitado/completo")
    public ResponseEntity<?> crearPedidoInvitadoCompleto(@RequestBody PedidoInvitadoCompletoRequest solicitud,
                                                         HttpSession session) {
        if (solicitud.nombre() == null || solicitud.nombre().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "El nombre es obligatorio"));
        }
        if (solicitud.telefono() == null || solicitud.telefono().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "El teléfono es obligatorio"));
        }
        if (!"DOMICILIO".equals(solicitud.tipoServicio()) && !"PARA_LLEVAR".equals(solicitud.tipoServicio())) {
            return ResponseEntity.badRequest().body(Map.of("error", "Tipo de servicio inválido"));
        }
        if ("DOMICILIO".equals(solicitud.tipoServicio())
                && (solicitud.direccion() == null || solicitud.direccion().isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "La dirección es obligatoria para domicilio"));
        }
        try {
            Usuario usuario = usuarioActual(session);
            UUID clienteId = null;
            String correoAviso = solicitud.correo();
            if (usuario != null && "CLIENTE".equals(usuario.getRol())) {
                clienteId = usuario.getId();
                if (correoAviso == null || correoAviso.isBlank()) {
                    correoAviso = usuario.getCorreo();
                }
            }
            Pedido pedido = pedidoInvitadoService.crearCompleto(solicitud, clienteId, correoAviso);
            PedidosSesionHttp.registrar(session, pedido.getId());
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            logger.error("No se pudo crear el pedido completo", e);
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible crear el pedido"));
        }
    }

    @PostMapping("/invitado")
    public ResponseEntity<?> crearPedidoInvitado(
            @RequestParam String nombre,
            @RequestParam String telefono,
            @RequestParam String tipoServicio,
            @RequestParam(required = false) String direccion,
            @RequestParam(required = false) String referencia,
            @RequestParam(required = false) UUID sucursalId,
            @RequestParam(required = false) String correo,
            HttpSession session) {

        if (nombre == null || nombre.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "El nombre es obligatorio"));
        }
        if (telefono == null || telefono.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "El teléfono es obligatorio"));
        }
        if (!"DOMICILIO".equals(tipoServicio) && !"PARA_LLEVAR".equals(tipoServicio)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Tipo de servicio inválido"));
        }
        if ("DOMICILIO".equals(tipoServicio) && (direccion == null || direccion.isBlank())) {
            return ResponseEntity.badRequest().body(Map.of("error", "La dirección es obligatoria para domicilio"));
        }

        try {
            // RF010 / RF016: si es un cliente registrado, el pedido queda en su
            // historial y los avisos van a su correo salvo que indique otro.
            Usuario usuario = usuarioActual(session);
            UUID clienteId = null;
            String correoAviso = correo;
            if (usuario != null && "CLIENTE".equals(usuario.getRol())) {
                clienteId = usuario.getId();
                if (correoAviso == null || correoAviso.isBlank()) {
                    correoAviso = usuario.getCorreo();
                }
            }
            Pedido pedido = pedidoService.crearPedidoInvitado(nombre.trim(), telefono.trim(),
                    tipoServicio, direccion, referencia, sucursalId, null, clienteId, correoAviso);
            PedidosSesionHttp.registrar(session, pedido.getId());
            return ResponseEntity.ok(Map.of(
                    "id", pedido.getId(),
                    "numeroSeguimiento", pedido.getNumeroSeguimiento(),
                    "estado", pedido.getEstado()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible crear el pedido"));
        }
    }

    @PostMapping("/{pedidoId}/items")
    public ResponseEntity<?> agregarItem(
            @PathVariable UUID pedidoId,
            @RequestParam UUID productoId,
            @RequestParam int cantidad,
            @RequestParam(required = false) List<UUID> opcionIds,
            @RequestParam(required = false) String observaciones,
            HttpSession session) {

        if (!PedidosSesionHttp.esPropietario(session, pedidoId)) {
            return ResponseEntity.notFound().build();
        }
        if (cantidad < 1) {
            return ResponseEntity.badRequest().body(Map.of("error", "La cantidad debe ser al menos 1"));
        }

        try {
            ItemPedido item = pedidoService.agregarItem(pedidoId, productoId, cantidad, opcionIds, observaciones);
            return ResponseEntity.ok(Map.of(
                    "id", item.getId(),
                    "productoNombre", item.getProductoNombre(),
                    "cantidad", item.getCantidad()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible agregar el item"));
        }
    }

    @GetMapping("/{pedidoId}/resumen")
    public ResponseEntity<?> obtenerResumen(@PathVariable UUID pedidoId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        boolean esInvitadoPropietario = esDuenoDelPedido(usuario, pedidoId, session);
        if (!esInvitadoPropietario && (usuario == null || !esPersonal(usuario))) {
            return ResponseEntity.notFound().build();
        }
        try {
            Map<String, Object> resumen = esInvitadoPropietario
                    ? pedidoService.obtenerResumen(pedidoId)
                    : pedidoService.obtenerResumen(usuario, pedidoId);
            return ResponseEntity.ok(resumen);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible obtener el resumen"));
        }
    }

    @PostMapping("/{pedidoId}/confirmar")
    public ResponseEntity<?> confirmarPedido(
            @PathVariable UUID pedidoId,
            @RequestParam(required = false) String propinaTipo,
            @RequestParam(required = false) BigDecimal propinaValor,
            @RequestParam(required = false) BigDecimal propinaPorcentaje,
            @RequestParam(required = false) String cuponCodigo,
            HttpSession session) {

        if (!PedidosSesionHttp.esPropietario(session, pedidoId)) {
            return ResponseEntity.notFound().build();
        }
        try {
            Pedido pedido = pedidoService.confirmarPedido(pedidoId, propinaTipo, propinaValor,
                    propinaPorcentaje, cuponCodigo);
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", "No fue posible confirmar el pedido"));
        }
    }

    @PutMapping("/{pedidoId}/pago/metodo")
    public ResponseEntity<?> seleccionarMetodoPago(@PathVariable UUID pedidoId,
                                                   @RequestParam String metodo,
                                                   @RequestParam(required = false) String cuentaOrigen,
                                                   HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            pagoService.solicitarMetodoPago(actorPago(usuario), pedidoId, metodo, cuentaOrigen);
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PutMapping("/{pedidoId}/pago/efectivo")
    public ResponseEntity<?> registrarMontoEfectivo(@PathVariable UUID pedidoId,
                                                   @RequestParam BigDecimal montoRecibido,
                                                   HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            pagoService.registrarMontoEfectivo(actorPago(usuario), pedidoId, montoRecibido);
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/confirmar")
    public ResponseEntity<?> confirmarPago(@PathVariable UUID pedidoId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esMeseroOAdmin(usuario)) {
            return ResponseEntity.status(403)
                    .body(Map.of("error", "No tiene permisos para confirmar pagos."));
        }
        try {
            Pedido pedido = pagoService.confirmarPago(usuario, pedidoId);
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/transferencia-simulada")
    public ResponseEntity<?> pagarTransferenciaSimulada(@PathVariable UUID pedidoId,
                                                        @RequestParam String cuentaOrigen,
                                                        @RequestParam(required = false) String banco,
                                                        HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            pagoService.pagarTransferenciaSimulada(actorPago(usuario), pedidoId, cuentaOrigen, banco);
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/tarjeta-simulada")
    public ResponseEntity<?> pagarTarjetaSimulada(@PathVariable UUID pedidoId,
                                                  @RequestParam String ultimos4,
                                                  HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            pagoService.pagarTarjetaSimulada(actorPago(usuario), pedidoId, ultimos4);
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/en-linea")
    public ResponseEntity<?> registrarPagoEnLinea(@PathVariable UUID pedidoId,
                                                  @RequestParam BigDecimal monto,
                                                  @RequestParam String referencia,
                                                  @RequestParam(defaultValue = "false") boolean anticipo,
                                                  HttpSession session) {
        // Solo el personal puede registrar un pago en línea: el monto y la
        // referencia no se verifican contra una pasarela, así que un invitado
        // podría marcar su pedido como pagado sin pagar.
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esMeseroOAdmin(usuario)) {
            return ResponseEntity.status(403)
                    .body(Map.of("error", "Solo el personal autorizado puede registrar pagos en línea."));
        }
        try {
            Pedido pedido = pagoService.registrarPagoEnLinea(
                    usuario, pedidoId, monto, referencia, anticipo);
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/cancelar")
    public ResponseEntity<?> cancelarPago(@PathVariable UUID pedidoId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (usuario == null) {
            return ResponseEntity.status(401).build();
        }
        if (!esMeseroOAdmin(usuario)) {
            return ResponseEntity.status(403)
                    .body(Map.of("error", "No tiene permisos para cancelar pagos."));
        }
        try {
            Pedido pedido = pagoService.cancelarPago(usuario, pedidoId);
            return ResponseEntity.ok(pedidoService.obtenerResumen(pedido.getId()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{pedidoId}/pago/stripe")
    public ResponseEntity<?> crearPagoStripe(
            @PathVariable UUID pedidoId,
            @RequestParam(defaultValue = "false") boolean anticipo,
            HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok(stripePaymentService.crearPaymentIntent(
                    actorPago(usuario), pedidoId, anticipo));
        } catch (StripePaymentService.StripeNoConfiguradoException e) {
            return ResponseEntity.status(503).body(Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        } catch (StripeException e) {
            logger.error("Stripe rechazó la creación del pago. requestId={}", e.getRequestId());
            return ResponseEntity.status(502)
                    .body(Map.of("error", "Stripe no pudo iniciar el pago. Inténtalo nuevamente."));
        }
    }

    @DeleteMapping({"/{pedidoId}/pago", "/{pedidoId}/pago/stripe"})
    public ResponseEntity<?> cancelarPagoStripe(
            @PathVariable UUID pedidoId,
            HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok(
                    stripePaymentService.cancelarPaymentIntent(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        } catch (StripePaymentService.StripeNoConfiguradoException e) {
            return ResponseEntity.status(503).body(Map.of("error", e.getMessage()));
        } catch (StripeException e) {
            logger.error("Stripe rechazó la cancelación del pago. requestId={}", e.getRequestId());
            return ResponseEntity.status(502)
                    .body(Map.of("error", "Stripe no pudo cancelar el pago. Inténtalo nuevamente."));
        }
    }

    @GetMapping("/{pedidoId}/pago")
    public ResponseEntity<?> obtenerPago(@PathVariable UUID pedidoId, HttpSession session) {
        Usuario usuario = usuarioActual(session);
        if (!puedeAccederPago(usuario, pedidoId, session)) {
            return ResponseEntity.notFound().build();
        }
        try {
            return ResponseEntity.ok(pagoService.obtenerPago(actorPago(usuario), pedidoId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
        }
    }

    private Usuario usuarioActual(HttpSession session) {
        Object usuario = session.getAttribute("currentUser");
        return usuario instanceof Usuario u ? u : null;
    }

    private boolean esPersonal(Usuario usuario) {
        return usuario.getRol() != null
                && List.of("MESERO", "COCINERO", "ADMINISTRADOR", "SUPERADMIN")
                .contains(usuario.getRol());
    }

    private boolean esMeseroOAdmin(Usuario usuario) {
        return usuario.getRol() != null
                && List.of("MESERO", "ADMINISTRADOR", "SUPERADMIN").contains(usuario.getRol());
    }

    private boolean puedeAccederPago(Usuario usuario, UUID pedidoId, HttpSession session) {
        return (usuario != null && esPersonal(usuario))
                || esDuenoDelPedido(usuario, pedidoId, session);
    }

    /**
     * Los servicios de pago solo validan permisos de personal. El dueño del pedido
     * (ya validado con puedeAccederPago) se les pasa como null, igual que un invitado.
     */
    private Usuario actorPago(Usuario usuario) {
        return usuario != null && esPersonal(usuario) ? usuario : null;
    }

    /** El pedido se creó en esta sesión o pertenece al cliente registrado. */
    private boolean esDuenoDelPedido(Usuario usuario, UUID pedidoId, HttpSession session) {
        if (PedidosSesionHttp.esPropietario(session, pedidoId)) {
            return true;
        }
        return usuario != null && "CLIENTE".equals(usuario.getRol())
                && pedidoService.esPedidoDelCliente(pedidoId, usuario.getId());
    }
}
