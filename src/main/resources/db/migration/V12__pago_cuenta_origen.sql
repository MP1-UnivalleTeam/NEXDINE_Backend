-- RF032: celular Nequi desde el que el cliente transfirió, para reembolsarle a la misma cuenta.
ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS pago_cuenta_origen VARCHAR(20);
