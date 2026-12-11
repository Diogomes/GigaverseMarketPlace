-- Página de pagamento hospedada pelo provedor (ex.: Mercado Pago Checkout Pro).
-- Guardada para o cliente poder voltar a pagar a partir do detalhe do pedido.
ALTER TABLE payments ADD COLUMN checkout_url VARCHAR(500);
