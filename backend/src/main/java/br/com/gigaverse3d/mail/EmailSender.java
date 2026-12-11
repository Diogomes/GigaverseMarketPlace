package br.com.gigaverse3d.mail;

/**
 * Envio de e-mail transacional. Implementações: SMTP (Mailpit em dev; provedor real a definir — D-P05)
 * e um registro sem conteúdo quando nenhum provedor está configurado.
 */
public interface EmailSender {

	/** @param replyTo endereço para "Responder" (ex.: e-mail do cliente num aviso de contato); pode ser null */
	record EmailMessage(String to, String subject, String textBody, String replyTo) {

		public EmailMessage(String to, String subject, String textBody) {
			this(to, subject, textBody, null);
		}

	}

	void send(EmailMessage message);

}
