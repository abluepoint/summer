package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.common.error.SummerException;
import jakarta.activation.DataHandler;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.UnsupportedEncodingException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import javax.net.ssl.SSLException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.jsoup.Jsoup;

final class SmtpTestMail {
    static final String SUBJECT = "Summer 邮箱账号测试邮件";
    static final String BODY = "这是一封由 Summer 邮箱账号管理发送的 SMTP 测试邮件。\n"
            + "This is an SMTP test message from Summer Mail Accounts.";

    enum Reason {
        INVALID_ADDRESS, PASSWORD_REQUIRED, CREDENTIAL_UNAVAILABLE, AUTHENTICATION, TLS, TIMEOUT, CONNECTION,
        SENDER_REJECTED, RECIPIENT_REJECTED, MESSAGE_REJECTED
    }

    record Result(boolean sent, Reason reason, Integer smtpCode) {
        static Result failed(Reason reason, Integer code) {
            return new Result(false, reason, code);
        }
    }

    private SmtpTestMail() {}

    static Result send(MailAccounts.Settings account, String password, String recipient, String displayName,
                       String subject, String body, boolean html) {
        var properties = new Properties();
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.ssl.enable", Boolean.toString(account.sslEnabled()));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(account.starttlsEnabled()));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(account.starttlsEnabled()));
        properties.setProperty("mail.smtp.connectiontimeout", "5000");
        properties.setProperty("mail.smtp.timeout", "5000");
        properties.setProperty("mail.smtp.writetimeout", "5000");
        properties.setProperty("mail.smtp.quitwait", "false");
        var session = Session.getInstance(properties);
        SMTPTransport smtp = null;
        boolean connected = false;
        try {
            var from = address(account.email());
            if (!displayName.isEmpty()) from.setPersonal(displayName, StandardCharsets.UTF_8.name());
            var to = address(recipient);
            var message = new MimeMessage(session);
            message.setFrom(from);
            message.setRecipient(Message.RecipientType.TO, to);
            message.setSubject(subject, StandardCharsets.UTF_8.name());
            if (html) setHtml(message, body);
            else message.setText(body, StandardCharsets.UTF_8.name());
            message.saveChanges();
            smtp = (SMTPTransport) session.getTransport("smtp");
            smtp.connect(account.smtpHost(), account.smtpPort(), account.username(), password);
            connected = true;
            smtp.sendMessage(message, message.getAllRecipients());
            return new Result(true, null, null);
        } catch (AddressException | UnsupportedEncodingException failure) {
            return Result.failed(Reason.INVALID_ADDRESS, null);
        } catch (MessagingException failure) {
            return failed(failure, smtp, connected);
        } finally {
            if (smtp != null) {
                try {
                    smtp.close();
                } catch (MessagingException ignored) {
                    // Closing the connection does not change the SMTP result already received.
                }
            }
        }
    }

    private static void setHtml(MimeMessage message, String body) throws MessagingException {
        var document = Jsoup.parseBodyFragment(body);
        document.outputSettings().prettyPrint(false);
        var inlineImages = document.select("img[src^=data:]");
        if (inlineImages.isEmpty()) {
            message.setText(body, StandardCharsets.UTF_8.name(), "html");
            return;
        }

        var multipart = new MimeMultipart("related");
        var html = new MimeBodyPart();
        multipart.addBodyPart(html);
        for (var image : inlineImages) {
            MailTemplateImages.Upload upload;
            try {
                upload = MailTemplateImages.decode(image.attr("src"));
            } catch (SummerException invalidImage) {
                throw new MessagingException("Invalid template image", invalidImage);
            }
            String cid = UUID.randomUUID() + "@summer";
            var part = new MimeBodyPart();
            part.setDataHandler(new DataHandler(new ByteArrayDataSource(upload.bytes(), upload.mediaType())));
            part.setContentID("<" + cid + ">");
            part.setDisposition(jakarta.mail.Part.INLINE);
            multipart.addBodyPart(part);
            image.attr("src", "cid:" + cid);
        }
        html.setText(document.body().html(), StandardCharsets.UTF_8.name(), "html");
        message.setContent(multipart);
    }

    private static InternetAddress address(String value) throws AddressException {
        var address = new InternetAddress(value, true);
        address.validate();
        if (address.isGroup() || address.getPersonal() != null) throw new AddressException("Expected a single mailbox");
        return address;
    }

    private static Result failed(MessagingException failure, SMTPTransport smtp, boolean connected) {
        Integer smtpCode = smtp == null ? null : failureCode(smtp.getLastReturnCode());
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof AuthenticationFailedException) return Result.failed(Reason.AUTHENTICATION, smtpCode);
            if (cause instanceof SSLException
                    || (cause instanceof MessagingException && cause.getMessage() != null
                    && cause.getMessage().toUpperCase(Locale.ROOT).contains("STARTTLS"))) {
                return Result.failed(Reason.TLS, smtpCode);
            }
            if (cause instanceof SocketTimeoutException) return Result.failed(Reason.TIMEOUT, smtpCode);
            if (cause instanceof SMTPAddressFailedException rejected)
                return Result.failed(Reason.RECIPIENT_REJECTED, failureCode(rejected.getReturnCode()));
            if (cause instanceof SMTPSenderFailedException rejected)
                return Result.failed(Reason.SENDER_REJECTED, failureCode(rejected.getReturnCode()));
            if (cause instanceof SMTPSendFailedException rejected) {
                Reason reason = rejected.getCommand().startsWith("MAIL FROM")
                        ? Reason.SENDER_REJECTED : Reason.MESSAGE_REJECTED;
                return Result.failed(reason, failureCode(rejected.getReturnCode()));
            }
        }
        return Result.failed(connected ? Reason.MESSAGE_REJECTED : Reason.CONNECTION, smtpCode);
    }

    private static Integer failureCode(int code) {
        return code >= 400 && code < 600 ? code : null;
    }
}
