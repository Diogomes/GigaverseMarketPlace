package br.com.gigaverse3d.payment.service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import br.com.gigaverse3d.common.web.ApiExceptions.ConflictException;
import br.com.gigaverse3d.order.domain.Order;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mercado Pago — Checkout Pro (PIX e cartão).
 * <p>
 * Segurança:
 * <ul>
 * <li>O cliente paga na página do Mercado Pago: nenhum dado de cartão passa por este servidor (escopo PCI mínimo).</li>
 * <li>O webhook só é aceito com assinatura {@code x-signature} válida (HMAC-SHA256 com a chave secreta do painel).</li>
 * <li>Mesmo com assinatura válida, o conteúdo da notificação NÃO é confiado: o pagamento é sempre consultado na API do
 * Mercado Pago com o Access Token antes de confirmar o pedido (status, valor e moeda vêm da API).</li>
 * <li>O retorno do navegador ({@code back_urls}) nunca confirma nada; só dispara uma consulta servidor→API.</li>
 * </ul>
 * Credenciais via ambiente: {@code MERCADOPAGO_ACCESS_TOKEN} e {@code MERCADOPAGO_WEBHOOK_SECRET}.
 */
@Component
public class MercadoPagoPaymentProvider implements PaymentProvider {

	public static final String CODE = "MERCADOPAGO";

	private static final Logger log = LoggerFactory.getLogger(MercadoPagoPaymentProvider.class);

	private static final Pattern NUMERIC_ID = Pattern.compile("^\\d{1,30}$");

	private static final Pattern REFERENCE = Pattern.compile("^gv3d-\\d{1,18}$");

	private final HttpClient http;

	private final JsonMapper json = JsonMapper.builder().build();

	private final String apiBaseUrl;

	private final String accessToken;

	private final String webhookSecret;

	private final String publicBaseUrl;

	private final String statementDescriptor;

	private final Duration pendingExpiration;

	private final Clock clock;

	@Autowired
	public MercadoPagoPaymentProvider(
			@Value("${app.payments.mercadopago.api-base-url:https://api.mercadopago.com}") String apiBaseUrl,
			@Value("${app.payments.mercadopago.access-token:}") String accessToken,
			@Value("${app.payments.mercadopago.webhook-secret:}") String webhookSecret,
			@Value("${app.auth.frontend-base-url}") String publicBaseUrl,
			@Value("${app.payments.mercadopago.statement-descriptor:GIGAVERSE3D}") String statementDescriptor,
			@Value("${app.orders.pending-expiration:PT72H}") Duration pendingExpiration, Clock clock) {
		this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), apiBaseUrl, accessToken,
				webhookSecret, publicBaseUrl, statementDescriptor, pendingExpiration, clock);
	}

	MercadoPagoPaymentProvider(HttpClient http, String apiBaseUrl, String accessToken, String webhookSecret,
			String publicBaseUrl, String statementDescriptor, Duration pendingExpiration, Clock clock) {
		this.http = http;
		this.apiBaseUrl = stripSlash(apiBaseUrl);
		this.accessToken = accessToken == null ? "" : accessToken.strip();
		this.webhookSecret = webhookSecret == null ? "" : webhookSecret.strip();
		this.publicBaseUrl = stripSlash(publicBaseUrl);
		this.statementDescriptor = statementDescriptor;
		this.pendingExpiration = pendingExpiration;
		this.clock = clock;
	}

	@Override
	public String code() {
		return CODE;
	}

	public static String referenceFor(Order order) {
		return "gv3d-" + order.getNumber();
	}

	// ------------------------------------------------------------------ início da cobrança

	@Override
	public PaymentStart start(Order order) {
		requireToken();
		String reference = referenceFor(order);
		String orderUrl = publicBaseUrl + "/conta/pedidos/" + order.getNumber() + "?pagamento=retorno";
		OffsetDateTime now = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.ofHours(-3));
		String expiresAt = now.plus(pendingExpiration).truncatedTo(ChronoUnit.SECONDS)
			.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

		Map<String, Object> item = new LinkedHashMap<>();
		item.put("id", "pedido-" + order.getNumber());
		item.put("title", "Pedido #" + order.getNumber() + " — Gigaverse3D");
		item.put("quantity", 1);
		item.put("currency_id", "BRL");
		item.put("unit_price", order.getTotal());

		Map<String, Object> pref = new LinkedHashMap<>();
		pref.put("items", List.of(item));
		pref.put("payer", Map.of("email", order.getCustomerEmail()));
		pref.put("external_reference", reference);
		pref.put("back_urls", Map.of("success", orderUrl, "pending", orderUrl, "failure", orderUrl));
		pref.put("auto_return", "approved");
		// source_news=webhooks: só Webhooks assinados (sem as notificações IPN antigas, que não têm assinatura).
		pref.put("notification_url", publicBaseUrl + "/api/v1/payments/webhooks/mercadopago?source_news=webhooks");
		pref.put("statement_descriptor", statementDescriptor);
		pref.put("expires", true);
		pref.put("expiration_date_to", expiresAt);
		pref.put("date_of_expiration", expiresAt);
		pref.put("payment_methods", paymentMethods(order.getPaymentMethod()));

		JsonNode body = call(HttpRequest.newBuilder(URI.create(apiBaseUrl + "/checkout/preferences"))
			.header("X-Idempotency-Key", reference)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(pref))), "criar preferência")
			.orElseThrow(() -> unavailable());
		String checkoutUrl = body.path("init_point").asString("");
		if (!checkoutUrl.startsWith("https://")) {
			log.error("Mercado Pago: resposta sem init_point válido");
			throw unavailable();
		}
		return new PaymentStart(reference, instructions(order), checkoutUrl);
	}

	static Map<String, Object> paymentMethods(Order.PaymentMethod method) {
		List<Map<String, String>> excluded = new ArrayList<>();
		List<String> types = switch (method) {
			// PIX é do tipo bank_transfer: excluímos cartões e boleto
			case PIX -> List.of("credit_card", "debit_card", "prepaid_card", "ticket", "atm");
			case CARD -> List.of("bank_transfer", "ticket", "atm");
		};
		types.forEach(t -> excluded.add(Map.of("id", t)));
		Map<String, Object> pm = new LinkedHashMap<>();
		pm.put("excluded_payment_types", excluded);
		pm.put("installments", 12);
		return pm;
	}

	@Override
	public String instructions(Order order) {
		return switch (order.getPaymentMethod()) {
			case PIX -> "Pague com PIX na página segura do Mercado Pago (QR Code ou copia-e-cola). "
					+ "A confirmação é automática em poucos instantes.";
			case CARD -> "Pague com cartão na página segura do Mercado Pago. Os dados do cartão são digitados "
					+ "somente no Mercado Pago — nunca neste site.";
		};
	}

	// ------------------------------------------------------------------ webhook

	@Override
	public Optional<WebhookEvent> verifyWebhook(Map<String, String> headers, Map<String, String> query, byte[] body) {
		if (webhookSecret.isBlank()) {
			log.error("Mercado Pago: MERCADOPAGO_WEBHOOK_SECRET não configurado — webhook recusado");
			throw new InvalidWebhookSignatureException();
		}
		JsonNode node;
		try {
			node = body.length == 0 ? json.createObjectNode() : json.readTree(body);
		}
		catch (RuntimeException e) {
			throw new InvalidWebhookSignatureException();
		}
		String dataId = query.getOrDefault("data.id", node.path("data").path("id").asString(""));
		String type = query.getOrDefault("type", node.path("type").asString(""));
		String requestId = headers.getOrDefault("x-request-id", "");

		verifySignature(headers.getOrDefault("x-signature", ""), dataId, requestId);

		if (!"payment".equals(type)) {
			// outros tópicos (merchant_order etc.) não alteram pedidos; registra e responde 200
			return Optional.of(new WebhookEvent("other:" + type + ":" + dataId + ":" + requestId, "ignored", null, null));
		}
		if (!NUMERIC_ID.matcher(dataId).matches()) {
			throw new InvalidWebhookSignatureException();
		}
		// API indisponível: falha (409) para o Mercado Pago reenviar depois
		return Optional.of(fetchPayment(dataId).orElseThrow(MercadoPagoPaymentProvider::unavailable));
	}

	void verifySignature(String xSignature, String dataId, String requestId) {
		String ts = null;
		String v1 = null;
		for (String part : xSignature.split(",")) {
			String[] kv = part.split("=", 2);
			if (kv.length == 2) {
				if ("ts".equals(kv[0].strip())) {
					ts = kv[1].strip();
				}
				else if ("v1".equals(kv[0].strip())) {
					v1 = kv[1].strip();
				}
			}
		}
		if (ts == null || v1 == null || !ts.matches("^\\d{1,16}$")) {
			throw new InvalidWebhookSignatureException();
		}
		StringBuilder manifest = new StringBuilder();
		if (!dataId.isBlank()) {
			manifest.append("id:").append(dataId.toLowerCase()).append(';');
		}
		if (!requestId.isBlank()) {
			manifest.append("request-id:").append(requestId).append(';');
		}
		manifest.append("ts:").append(ts).append(';');
		String expected = hmac(manifest.toString());
		if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
				v1.toLowerCase().getBytes(StandardCharsets.UTF_8))) {
			throw new InvalidWebhookSignatureException();
		}
		// Sem janela de tempo de propósito: reenvios do Mercado Pago podem chegar horas depois, e um reenvio
		// malicioso de notificação capturada só provoca uma nova consulta à API (que é a fonte da verdade).
	}

	String hmac(String manifest) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(manifest.getBytes(StandardCharsets.UTF_8)));
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	// ------------------------------------------------------------------ consulta na API (fonte da verdade)

	@Override
	public Optional<WebhookEvent> lookup(String providerReference) {
		if (accessToken.isBlank() || providerReference == null || !REFERENCE.matcher(providerReference).matches()) {
			return Optional.empty();
		}
		String url = apiBaseUrl + "/v1/payments/search?sort=date_created&criteria=desc&limit=10&external_reference="
				+ URLEncoder.encode(providerReference, StandardCharsets.UTF_8);
		return call(HttpRequest.newBuilder(URI.create(url)).GET(), "buscar pagamentos").flatMap(body -> {
			WebhookEvent fallback = null;
			JsonNode results = body.path("results");
			for (int i = 0; i < results.size(); i++) {
				WebhookEvent e = toEvent(results.get(i));
				if ("payment.paid".equals(e.type())) {
					return Optional.of(e);
				}
				if (fallback == null) {
					fallback = e;
				}
			}
			return Optional.ofNullable(fallback);
		});
	}

	private Optional<WebhookEvent> fetchPayment(String paymentId) {
		requireToken();
		return call(HttpRequest.newBuilder(URI.create(apiBaseUrl + "/v1/payments/" + paymentId)).GET(),
				"consultar pagamento")
			.map(MercadoPagoPaymentProvider::toEvent);
	}

	/** Converte o pagamento da API num evento; valor nulo se a moeda não for BRL (vira divergência auditada). */
	static WebhookEvent toEvent(JsonNode p) {
		String id = p.path("id").asString("");
		String status = p.path("status").asString("unknown");
		String reference = p.path("external_reference").asString(null);
		BigDecimal amount = null;
		if ("BRL".equals(p.path("currency_id").asString("")) && p.path("transaction_amount").isNumber()) {
			amount = p.path("transaction_amount").decimalValue();
		}
		String type = "approved".equals(status) ? "payment.paid" : "payment." + status;
		return new WebhookEvent("payment:" + id + ":" + status, type, reference, amount);
	}

	private Optional<JsonNode> call(HttpRequest.Builder request, String what) {
		requireToken();
		try {
			HttpResponse<byte[]> response = http.send(request.header("Authorization", "Bearer " + accessToken)
				.header("Accept", "application/json")
				.timeout(Duration.ofSeconds(20))
				.build(), HttpResponse.BodyHandlers.ofByteArray());
			if (response.statusCode() / 100 != 2) {
				// não registra o corpo: pode conter dados pessoais
				log.error("Mercado Pago: falha ao {} (HTTP {})", what, response.statusCode());
				return Optional.empty();
			}
			return Optional.of(json.readTree(response.body()));
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log.error("Mercado Pago: interrompido ao {}", what);
			return Optional.empty();
		}
		catch (Exception e) {
			log.error("Mercado Pago: erro ao {} ({})", what, e.getClass().getSimpleName());
			return Optional.empty();
		}
	}

	private void requireToken() {
		if (accessToken.isBlank()) {
			throw new IllegalStateException("MERCADOPAGO_ACCESS_TOKEN não configurado");
		}
	}

	private static ConflictException unavailable() {
		return new ConflictException(
				"Não foi possível iniciar o pagamento agora. Tente novamente em alguns instantes.");
	}

	private static String stripSlash(String s) {
		return s == null ? "" : s.strip().replaceAll("/+$", "");
	}

}
