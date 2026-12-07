package com.example.erp.shared;

/** Sends e-mail. Modules depend on this, never on SMTP itself. */
public interface EmailSender {

    /** False when no mail server is configured: callers record that nothing was sent instead of failing. */
    boolean isConfigured();

    /** Sends one message. Throws when the mail server refuses it or cannot be reached. */
    void send(EmailMessage message);

    /** An e-mail with a plain-text body and an HTML alternative. */
    record EmailMessage(String to, String subject, String textBody, String htmlBody) {
    }
}
