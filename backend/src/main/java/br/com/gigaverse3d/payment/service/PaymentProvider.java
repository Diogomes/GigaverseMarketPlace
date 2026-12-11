package br.com.gigaverse3d.payment.service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import br.com.gigaverse3d.order.domain.Order;

/**
 * Integração de pagamento desacoplada do fornecedor. Regra central: o pedido só vira PAGO por
 * confirmação do provedor (webhook com assinatura verificada) ou baixa manual de um administrador —
 * nunca pelo retorno do navegador.
 */
public interface PaymentProvider {

	/** Evento de webhook já autenticado (assinatura conferida pelo provedor). */
	record WebhookEvent(String eventId, String type, String providerReference, BigDecimal amount) {
	}

	String code();

	/** Inicia a cobrança e devolve a referência no provedor (ou null) e as instruções ao cliente. */
	PaymentStart start(Order order);

	/**
	 * @param checkoutUrl página de pagamento hospedada pelo provedor (o cliente paga lá; este site nunca vê dados
	 * de cartão) — null quando o provedor não tem página própria
	 */
	record PaymentStart(String providerReference, String customerInstructions, String checkoutUrl) {

		public PaymentStart(String providerReference, String customerInstructions) {
			this(providerReference, customerInstructions, null);
		}

	}

	/** Instruções exibidas ao cliente enquanto o pagamento estiver pendente. */
	String instructions(Order order);

	/**
	 * Valida a assinatura e interpreta o webhook. Provedores sem webhook retornam vazio.
	 * @throws InvalidWebhookSignatureException se a assinatura não conferir
	 */
	default Optional<WebhookEvent> verifyWebhook(Map<String, String> headers, byte[] body) {
		return Optional.empty();
	}

	/**
	 * Variante com os parâmetros da URL (alguns provedores assinam valores da query string).
	 * Por padrão ignora a query e delega para {@link #verifyWebhook(Map, byte[])}.
	 */
	default Optional<WebhookEvent> verifyWebhook(Map<String, String> headers, Map<String, String> query, byte[] body) {
		return verifyWebhook(headers, body);
	}

	/**
	 * Consulta ativa no provedor (servidor→provedor, com credencial própria) do pagamento ligado à referência.
	 * Usada para reconciliar quando o cliente volta da página de pagamento antes do webhook chegar.
	 * Provedores sem consulta retornam vazio.
	 */
	default Optional<WebhookEvent> lookup(String providerReference) {
		return Optional.empty();
	}

	class InvalidWebhookSignatureException extends RuntimeException {

		public InvalidWebhookSignatureException() {
			super("Assinatura de webhook inválida.");
		}

	}

}
