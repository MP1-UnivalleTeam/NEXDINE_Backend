package com.restaurant.app.controller;

import com.restaurant.app.model.Mesero;
import com.restaurant.app.model.Usuario;
import com.restaurant.app.services.PagoService;
import com.restaurant.app.services.PedidoEventosService;
import com.restaurant.app.services.PedidoService;
import com.restaurant.app.services.ReembolsoService;
import com.restaurant.app.services.StripePaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Notificaciones en vivo (SSE) y pago del pedido propio de un cliente registrado. */
class PedidoEventosSseTest {

    private MockMvc mockMvc;
    private PedidoService pedidoService;
    private PagoService pagoService;

    @BeforeEach
    void configurar() {
        pedidoService = mock(PedidoService.class);
        pagoService = mock(PagoService.class);
        PedidoController controller = new PedidoController(pedidoService, mock(com.restaurant.app.services.PedidoInvitadoService.class), pagoService,
                new PedidoEventosService(), mock(StripePaymentService.class), mock(ReembolsoService.class));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private MockHttpSession sesionDe(Usuario usuario) {
        MockHttpSession sesion = new MockHttpSession();
        sesion.setAttribute("currentUser", usuario);
        return sesion;
    }

    @Test
    void elPersonalRecibeUnFlujoDeEventos() throws Exception {
        Usuario mesero = new Mesero();
        mesero.setRol("MESERO");
        when(pedidoService.sucursalesParaEventos(any())).thenReturn(List.of(UUID.randomUUID()));

        MvcResult resultado = mockMvc.perform(get("/api/pedidos/activos/eventos").session(sesionDe(mesero)))
                .andExpect(request().asyncStarted())
                .andReturn();

        assertThat(resultado.getResponse().getStatus()).isEqualTo(200);
        assertThat(resultado.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(resultado.getResponse().getContentAsString()).contains("event:conectado");
    }

    @Test
    void unClienteRegistradoEligeElMetodoDePagoDeSuPedido() throws Exception {
        Usuario cliente = new com.restaurant.app.model.Cliente();
        cliente.setRol("CLIENTE");
        UUID pedidoId = UUID.randomUUID();
        MockHttpSession sesion = sesionDe(cliente);
        com.restaurant.app.util.PedidosSesionHttp.registrar(sesion, pedidoId);

        mockMvc.perform(put("/api/pedidos/" + pedidoId + "/pago/metodo").param("metodo", "EFECTIVO")
                        .session(sesion))
                .andExpect(status().isOk());
        // El dueño del pedido no es personal: el servicio de pagos lo recibe como cliente anónimo.
        verify(pagoService).solicitarMetodoPago(isNull(), eq(pedidoId), eq("EFECTIVO"), isNull());
    }

    @Test
    void sinSesionResponde401() throws Exception {
        mockMvc.perform(get("/api/pedidos/activos/eventos")).andExpect(status().isUnauthorized());
    }

    @Test
    void unClienteNoPuedeEscucharPedidos() throws Exception {
        Usuario cliente = new com.restaurant.app.model.Cliente();
        cliente.setRol("CLIENTE");
        mockMvc.perform(get("/api/pedidos/activos/eventos").session(sesionDe(cliente)))
                .andExpect(status().isForbidden());
    }
}
