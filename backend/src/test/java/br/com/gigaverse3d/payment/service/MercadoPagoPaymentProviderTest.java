package br.com.gigaverse3d.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import br.com.gigaverse3d.order.domain.Order;
import br.com.gigaverse3d.payment.service.PaymentProvider.InvalidWebhookSignatureException;
import br.com.gigaverse3d.payment.service.PaymentProvider.WebhookEvent;
import tools.jackson.databind.json.JsonMapper;

/** Mercado Pago: assinatura do webhook (x-signature) e leitura do pagamento consultado na API. */
class MercadoPagoPaymentProviderTest {

	static MercadoPagoPaymentProvider provider(String secret) {
		return new MercadoPagoPaymentProvider(HttpClient.newHttpClient(), "https://api.invalid", "TEST-token", secret,
				"https://loja.exemplo.com.br", "GIGAVERSE3D", Duration.ofHours(72), Clock.systemUTC());
	}

	final MercadoPagoPaymentProvider mp = provider("segredo-de-teste");

	final JsonMapper json = JsonMapper.builder().build();

	@Test
	void acceptsSignatureBuiltFromManifest() {
		String ts = "1742505638683";
		String v1 = mp.hmac("id:123456;request-id:abc-123;ts:" + ts + ";");
		mp.verifySignature("ts=" + ts + ",v1=" + v1, "123456", "abc-123");
	}

	@Test
	void rejectsWrongOrMissingSignature() {
		String ts = "1742505638683";
		String v1 = mp.hmac("id:123456;request-id:abc-123;ts:" + ts + ";");
		assertThatThrownBy(() -> mp.verifySignature("ts=" + ts + ",v1=" + v1, "999999", "abc-123"))
			.isInstanceOf(InvalidWebhookSignatureException.class);
		assertThatThrownBy(() -> mp.verifySignature("", "123456", "abc-123"))
			.isInstanceOf(InvalidWebhookSignatureException.class);
		assertThatThrownBy(() -> mp.verifySignature("ts=" + ts + ",v1=00", "123456", "abc-123"))
			.isInstanceOf(InvalidWebhookSignatureException.class);
	}

	@Test
	void rejectsEverythingWithoutConfiguredSecret() {
		MercadoPagoPaymentProvider noSecret = provider("");
		assertThatThrownBy(
				() -> noSecret.verifyWebhook(Map.of(), Map.of("type", "payment", "data.id", "1"), new byte[0]))
			.isInstanceOf(InvalidWebhookSignatureException.class);
	}

	@Test
	void approvedBrlPaymentBecomesPaidEvent() {
		WebhookEvent paid = MercadoPagoPaymentProvider.toEvent(json.readTree("""
				{"id":123,"status":"approved","external_reference":"gv3d-42","currency_id":"BRL","transaction_amount":150.50}"""));
		assertThat(paid.type()).isEqualTo("payment.paid");
		assertThat(paid.providerReference()).isEqualTo("gv3d-42");
		assertThat(paid.amount()).isEqualByComparingTo(new BigDecimal("150.50"));
		assertThat(paid.eventId()).isEqualTo("payment:123:approved");

		WebhookEvent pending = MercadoPagoPaymentProvider.toEvent(json.readTree("""
				{"id":124,"status":"pending","external_reference":"gv3d-42","currency_id":"BRL","transaction_amount":150.50}"""));
		assertThat(pending.type()).isEqualTo("payment.pending");

		// moeda diferente de BRL: valor nulo → divergência auditada, nunca confirma
		WebhookEvent usd = MercadoPagoPaymentProvider.toEvent(json.readTree("""
				{"id":125,"status":"approved","external_reference":"gv3d-42","currency_id":"USD","transaction_amount":150.50}"""));
		assertThat(usd.amount()).isNull();
	}

	@Test
	void pixExcludesCardsAndCardExcludesPix() {
		assertThat(excludedTypes(Order.PaymentMethod.PIX)).contains("credit_card", "debit_card")
			.doesNotContain("bank_transfer");
		assertThat(excludedTypes(Order.PaymentMethod.CARD)).contains("bank_transfer").doesNotContain("credit_card");
	}

	@SuppressWarnings("unchecked")
	static List<String> excludedTypes(Order.PaymentMethod method) {
		var excluded = (List<Map<String, String>>) MercadoPagoPaymentProvider.paymentMethods(method)
			.get("excluded_payment_types");
		return excluded.stream().map(m -> m.get("id")).toList();
	}

}
