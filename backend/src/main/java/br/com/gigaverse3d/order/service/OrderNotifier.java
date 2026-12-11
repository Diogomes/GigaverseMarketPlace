package br.com.gigaverse3d.order.service;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import br.com.gigaverse3d.account.security.AuthProperties;
import br.com.gigaverse3d.common.domain.AfterTransaction;
import br.com.gigaverse3d.mail.EmailSender;
import br.com.gigaverse3d.mail.EmailSender.EmailMessage;
import br.com.gigaverse3d.order.domain.Order;
import br.com.gigaverse3d.order.domain.OrderStatus;

/**
 * E-mails de pedido, enviados só após o commit (nunca anunciam algo que foi desfeito).
 * Além do cliente, avisa a loja (APP_NOTIFY_ADMIN_EMAIL) sobre pedido novo, pagamento confirmado,
 * cancelamento pelo cliente e estorno/contestação.
 */
@Component
public class OrderNotifier {

	private static final Logger log = LoggerFactory.getLogger(OrderNotifier.class);

	private final EmailSender email;

	private final AuthProperties auth;

	private final String adminEmail;

	public OrderNotifier(EmailSender email, AuthProperties auth,
			@Value("${app.notify.admin-email:}") String adminEmail) {
		this.email = email;
		this.auth = auth;
		this.adminEmail = adminEmail == null ? "" : adminEmail.strip();
	}

	static String label(OrderStatus status) {
		return switch (status) {
			case PENDING_PAYMENT -> "Aguardando pagamento";
			case PAID -> "Pagamento confirmado";
			case IN_PRODUCTION -> "Em produção";
			case READY_FOR_PICKUP -> "Pronto para retirada";
			case SHIPPED -> "Enviado";
			case DELIVERED -> "Entregue";
			case CANCELLED -> "Cancelado";
		};
	}

	static String money(BigDecimal value) {
		return NumberFormat.getCurrencyInstance(Locale.of("pt", "BR")).format(value);
	}

	// ------------------------------------------------------------------ cliente

	public void orderPlaced(Order order, String paymentInstructions) {
		orderPlaced(order, paymentInstructions, null);
	}

	public void orderPlaced(Order order, String paymentInstructions, String checkoutUrl) {
		String payLine = checkoutUrl == null ? "" : "\nPagar agora (página segura do Mercado Pago): " + checkoutUrl + "\n";
		send(new EmailMessage(order.getCustomerEmail(), "Gigaverse3D — pedido #" + order.getNumber() + " recebido", """
				Olá, %s!

				Recebemos o seu pedido #%d no valor de %s.
				Status: Aguardando pagamento.

				%s
				%s
				Acompanhe em: %s/conta/pedidos/%d
				""".formatted(order.getCustomerName(), order.getNumber(), money(order.getTotal()), paymentInstructions,
				payLine, auth.frontendBaseUrl(), order.getNumber())));
	}

	public void statusChanged(Order order, String note) {
		send(new EmailMessage(order.getCustomerEmail(),
				"Gigaverse3D — pedido #" + order.getNumber() + ": " + label(order.getStatus()), """
						Olá, %s!

						Seu pedido #%d agora está: %s.%s

						Detalhes: %s/conta/pedidos/%d
						""".formatted(order.getCustomerName(), order.getNumber(), label(order.getStatus()),
						note == null || note.isBlank() ? "" : "\n" + note, auth.frontendBaseUrl(),
						order.getNumber())));
	}

	// ------------------------------------------------------------------ loja (administração)

	public void adminOrderPlaced(Order order, String provider) {
		String items = order.getItems().stream()
			.map(i -> "  • %dx %s%s — %s".formatted(i.getQuantity(), i.getProductName(),
					i.getOptionsSummary() == null ? "" : " (" + i.getOptionsSummary() + ")", money(i.getLineTotal())))
			.collect(Collectors.joining("\n"));
		toAdmin("🛒 Novo pedido #" + order.getNumber() + " — " + money(order.getTotal()), """
				Novo pedido na loja (ainda AGUARDANDO PAGAMENTO).

				Pedido: #%d
				Cliente: %s <%s>
				Pagamento: %s via %s
				Entrega: %s
				Total: %s

				Itens:
				%s
				%s
				Painel: %s/admin/pedidos/%d
				""".formatted(order.getNumber(), order.getCustomerName(), order.getCustomerEmail(),
				order.getPaymentMethod() == Order.PaymentMethod.PIX ? "PIX" : "Cartão", provider,
				order.getShippingMethod() == Order.ShippingMethod.PICKUP ? "Retirada" : "Entrega",
				money(order.getTotal()), items,
				order.getCustomerNote() == null ? "" : "\nObservação do cliente: " + order.getCustomerNote() + "\n",
				auth.frontendBaseUrl(), order.getNumber()), order.getCustomerEmail());
	}

	public void adminPaymentConfirmed(Order order, String provider) {
		toAdmin("💰 Pagamento confirmado — pedido #" + order.getNumber() + " (" + money(order.getTotal()) + ")", """
				Pagamento CONFIRMADO. Pode iniciar a produção/separação.

				Pedido: #%d
				Cliente: %s <%s>
				Total: %s
				Confirmado por: %s

				Painel: %s/admin/pedidos/%d
				""".formatted(order.getNumber(), order.getCustomerName(), order.getCustomerEmail(),
				money(order.getTotal()), provider, auth.frontendBaseUrl(), order.getNumber()), order.getCustomerEmail());
	}

	public void adminOrderCancelledByCustomer(Order order) {
		toAdmin("Pedido #" + order.getNumber() + " cancelado pelo cliente", """
				O cliente %s <%s> cancelou o pedido #%d (%s) antes do pagamento.
				O estoque reservado já foi devolvido.
				""".formatted(order.getCustomerName(), order.getCustomerEmail(), order.getNumber(),
				money(order.getTotal())), order.getCustomerEmail());
	}

	public void adminPaymentIssue(Order order, String eventType) {
		String what = switch (eventType) {
			case "payment.refunded" -> "ESTORNADO";
			case "payment.charged_back" -> "CONTESTADO (chargeback)";
			case "payment.in_mediation" -> "EM MEDIAÇÃO (reclamação aberta)";
			default -> eventType;
		};
		toAdmin("⚠️ Pagamento " + what + " — pedido #" + order.getNumber(), """
				O provedor de pagamento informou que o pagamento do pedido #%d foi %s.
				Status atual do pedido: %s. Verifique no painel do Mercado Pago antes de produzir/enviar.

				Cliente: %s <%s>
				Painel: %s/admin/pedidos/%d
				""".formatted(order.getNumber(), what, label(order.getStatus()), order.getCustomerName(),
				order.getCustomerEmail(), auth.frontendBaseUrl(), order.getNumber()), null);
	}

	private void toAdmin(String subject, String body, String replyTo) {
		if (adminEmail.isBlank()) {
			return;
		}
		send(new EmailMessage(adminEmail, "[Gigaverse3D] " + subject, body, replyTo));
	}

	private void send(EmailMessage message) {
		AfterTransaction.onCommit(() -> {
			try {
				email.send(message);
			}
			catch (RuntimeException e) {
				log.error("Falha ao enviar e-mail de pedido: {}", e.getClass().getSimpleName());
			}
		});
	}

}
