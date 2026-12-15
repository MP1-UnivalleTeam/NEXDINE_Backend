-- RF032: un pedido pagado en efectivo se devuelve en efectivo (queda registrado).
ALTER TABLE reembolsos DROP CONSTRAINT IF EXISTS reembolsos_metodo_check;
ALTER TABLE reembolsos ADD CONSTRAINT reembolsos_metodo_check
    CHECK (metodo IN ('NEQUI', 'TARJETA', 'EFECTIVO'));
