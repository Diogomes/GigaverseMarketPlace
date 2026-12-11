package br.com.gigaverse3d.contact;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import br.com.gigaverse3d.account.api.AccountDtos.MessageResponse;
import br.com.gigaverse3d.account.security.RateLimiter;
import br.com.gigaverse3d.common.domain.BusinessTime;
import br.com.gigaverse3d.mail.EmailSender;
import br.com.gigaverse3d.mail.EmailSender.EmailMessage;

/**
 * Formulário "Fale conosco": a mensagem vai por e-mail para a loja (APP_NOTIFY_ADMIN_EMAIL) com "Responder"
 * apontando para o cliente. Não envia nada ao endereço informado pelo visitante (evita uso do formulário para
 * mandar spam a terceiros). Protegido por CSRF, limite por IP e por dia, e campo-isca contra robôs.
 */
@Tag(name = "Contato")
@RestController
public class ContactController {

	private static final Logger log = LoggerFactory.getLogger(ContactController.class);

	public record ContactRequest(
			@NotBlank(message = "Informe seu nome.") @Size(min = 2, max = 120, message = "Entre 2 e 120 caracteres.") String name,
			@NotBlank(message = "Informe o e-mail.") @Email(message = "E-mail inválido.") @Size(max = 254) String email,
			@Size(max = 30, message = "Telefone muito longo.") String phone,
			@NotBlank(message = "Escreva sua mensagem.") @Size(min = 10, max = 3000,
					message = "A mensagem deve ter entre 10 e 3000 caracteres.") String message,
			/** campo-isca invisível: pessoas deixam vazio, robôs preenchem */
			@Size(max = 200) String website) {
	}

	private final EmailSender email;

	private final RateLimiter rateLimiter;

	private final String adminEmail;

	private final int dailyLimit;

	public ContactController(EmailSender email, RateLimiter rateLimiter,
			@Value("${app.notify.admin-email:}") String adminEmail,
			@Value("${app.contact.daily-limit:40}") int dailyLimit) {
		this.email = email;
		this.rateLimiter = rateLimiter;
		this.adminEmail = adminEmail == null ? "" : adminEmail.strip();
		this.dailyLimit = dailyLimit;
	}

	@Operation(summary = "Envia uma pergunta/mensagem para a loja")
	@PostMapping("/api/v1/contact")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public MessageResponse send(@Valid @RequestBody ContactRequest req, HttpServletRequest request) {
		MessageResponse ok = new MessageResponse("Mensagem enviada! Responderemos no e-mail informado.");
		if (req.website() != null && !req.website().isBlank()) {
			return ok; // robô: finge sucesso, não envia
		}
		rateLimiter.check("contact:ip:" + request.getRemoteAddr(), 5, Duration.ofHours(1));
		rateLimiter.check("contact:global", dailyLimit, Duration.ofDays(1));
		if (adminEmail.isBlank()) {
			log.warn("Mensagem de contato recebida, mas APP_NOTIFY_ADMIN_EMAIL não está configurado");
			return ok;
		}
		String name = oneLine(req.name());
		String when = ZonedDateTime.now(BusinessTime.ZONE)
			.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
		email.send(new EmailMessage(adminEmail, "[Gigaverse3D] ❓ Nova pergunta de " + name, """
				Nova mensagem pelo formulário de contato do site.
				Para responder, use "Responder" no seu e-mail — vai direto para o cliente.

				Nome: %s
				E-mail: %s
				Telefone: %s
				Enviado em: %s

				Mensagem:
				%s
				""".formatted(name, req.email().strip(), req.phone() == null || req.phone().isBlank() ? "—"
						: oneLine(req.phone()), when, req.message().strip()), req.email().strip()));
		return ok;
	}

	/** Remove quebras de linha (evita injeção de cabeçalho no assunto) e espaços repetidos. */
	static String oneLine(String s) {
		return s.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").strip();
	}

}
