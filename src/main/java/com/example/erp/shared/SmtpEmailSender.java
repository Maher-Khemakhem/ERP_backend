package com.example.erp.shared;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * SMTP delivery configured from the environment (or the ignored local .env file):
 * {@code SMTP_HOST} (unset = e-mail disabled), {@code SMTP_PORT} (default 25), {@code SMTP_USERNAME}/{@code SMTP_PASSWORD}
 * (optional), {@code SMTP_ENABLE_SSL} (STARTTLS, default false), {@code MAIL_FROM} and {@code MAIL_FROM_NAME}.
 * In development, Mailpit listens on localhost:1025 and shows every message at http://localhost:8025 without
 * delivering anything.
 */
@Component
class SmtpEmailSender implements EmailSender {

    private static final int TIMEOUT_MILLIS = 15_000;

    private final String host;
    private final JavaMailSenderImpl mailer;
    private final String from;
    private final String fromName;

    SmtpEmailSender(@Value("${SMTP_HOST:}") String host,
                    @Value("${SMTP_PORT:25}") int port,
                    @Value("${SMTP_USERNAME:}") String username,
                    @Value("${SMTP_PASSWORD:}") String password,
                    @Value("${SMTP_ENABLE_SSL:false}") boolean enableSsl,
                    @Value("${MAIL_FROM:}") String from,
                    @Value("${MAIL_FROM_NAME:}") String fromName) {
        this.host = host == null ? "" : host.trim();
        this.from = from == null || from.isBlank() ? "achats@supermarket-erp.local" : from.trim();
        this.fromName = fromName == null || fromName.isBlank() ? "Supermarket ERP" : fromName.trim();
        this.mailer = new JavaMailSenderImpl();
        mailer.setHost(this.host);
        mailer.setPort(port);
        mailer.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties properties = mailer.getJavaMailProperties();
        properties.put("mail.smtp.connectiontimeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.timeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.writetimeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.starttls.enable", enableSsl);
        properties.put("mail.smtp.starttls.required", enableSsl);
        if (username != null && !username.isBlank()) {
            mailer.setUsername(username);
            mailer.setPassword(password);
            properties.put("mail.smtp.auth", true);
        }
    }

    @Override
    public boolean isConfigured() {
        return !host.isEmpty();
    }

    @Override
    public void send(EmailMessage message) {
        if (!isConfigured()) {
            throw new IllegalStateException("SMTP_HOST is not configured.");
        }
        try {
            MimeMessage mime = mailer.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
            helper.setFrom(from, fromName);
            helper.setTo(message.to());
            helper.setSubject(message.subject());
            helper.setText(message.textBody(), message.htmlBody());
            mailer.send(mime);
        } catch (MessagingException | UnsupportedEncodingException ex) {
            throw new MailPreparationFailed(ex);
        }
    }

    /** The message could not be built (for example an invalid address). */
    static final class MailPreparationFailed extends MailException {
        MailPreparationFailed(Exception cause) {
            super(cause.getMessage(), cause);
        }
    }
}
