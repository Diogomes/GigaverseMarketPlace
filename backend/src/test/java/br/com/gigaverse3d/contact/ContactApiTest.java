package br.com.gigaverse3d.contact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import br.com.gigaverse3d.account.AuthTestSupport.CapturingEmailSender;
import br.com.gigaverse3d.catalog.CatalogFixtures;
import br.com.gigaverse3d.mail.EmailSender.EmailMessage;
import br.com.gigaverse3d.persistence.PostgresIntegrationTest;
import tools.jackson.databind.json.JsonMapper;

/** Formulário de contato: chega por e-mail à loja com "Responder" para o cliente; robôs e abusos barrados. */
class ContactApiTest extends PostgresIntegrationTest {

	static final String STORE = "loja@exemplo.com";

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	CapturingEmailSender emails;

	private ResultActions contact(Map<String, Object> body, String ip) throws Exception {
		return mvc.perform(post("/api/v1/contact").with(csrf()).with(r -> {
			r.setRemoteAddr(ip);
			return r;
		}).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
	}

	private static Map<String, Object> message(String marker) {
		Map<String, Object> body = new HashMap<>();
		body.put("name", "Maria\r\nBcc: alvo@exemplo.com");
		body.put("email", "maria@exemplo.com");
		body.put("message", "Vocês fazem o dragão articulado em azul? " + marker);
		return body;
	}

	private long countWith(String marker) {
		return emails.to(STORE).stream().filter(m -> m.textBody().contains(marker)).count();
	}

	@Test
	void anonymousVisitorQuestionReachesStoreWithReplyToCustomer() throws Exception {
		String marker = CatalogFixtures.unique("q");
		contact(message(marker), "10.9.0.1").andExpect(status().isAccepted());
		EmailMessage sent = emails.to(STORE).stream().filter(m -> m.textBody().contains(marker)).findFirst().orElseThrow();
		assertThat(sent.replyTo()).isEqualTo("maria@exemplo.com");
		// quebras de linha do nome não chegam ao assunto (injeção de cabeçalho)
		assertThat(sent.subject()).doesNotContain("\r").doesNotContain("\n").contains("Maria Bcc:");
		// nada é enviado ao e-mail digitado pelo visitante
		assertThat(emails.to("maria@exemplo.com")).noneMatch(m -> m.textBody().contains(marker));
	}

	@Test
	void honeypotFilledLooksSuccessfulButSendsNothing() throws Exception {
		String marker = CatalogFixtures.unique("bot");
		Map<String, Object> body = message(marker);
		body.put("website", "http://spam.example");
		contact(body, "10.9.0.2").andExpect(status().isAccepted());
		assertThat(countWith(marker)).isZero();
	}

	@Test
	void invalidInputAndCsrfAreRejected() throws Exception {
		Map<String, Object> body = message("x");
		body.put("email", "nao-e-email");
		contact(body, "10.9.0.3").andExpect(status().isBadRequest());
		mvc.perform(post("/api/v1/contact").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(message("y")))).andExpect(status().isForbidden());
	}

	@Test
	void tooManyMessagesFromSameIpAreLimited() throws Exception {
		for (int i = 0; i < 5; i++) {
			contact(message(CatalogFixtures.unique("rl")), "10.9.0.4").andExpect(status().isAccepted());
		}
		contact(message("excesso"), "10.9.0.4").andExpect(status().isTooManyRequests());
	}

}
