/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.core.service;

import java.util.Properties;
import javax.mail.internet.MimeMessage;

import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.configuration.data.SMTPCredentialsData;
import org.apache.fineract.infrastructure.configuration.service.ExternalServicesPropertiesReadPlatformService;
import org.apache.fineract.infrastructure.core.domain.EmailDetail;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class GmailBackedPlatformEmailService implements PlatformEmailService {

    /**
     * The value application.properties ships for CBS_ENVIRONMENT_LINK. While it is still in place the environment has not
     * been configured, and an invitation would send new users a link they cannot open.
     */
    static final String UNCONFIGURED_DEFAULT_LINK = "http://localhost:8443";

    private final ExternalServicesPropertiesReadPlatformService externalServicesReadPlatformService;
    private final String cbsEnvironmentLink;

    @Autowired
    public GmailBackedPlatformEmailService(final ExternalServicesPropertiesReadPlatformService externalServicesReadPlatformService,
            @Value("${CBS_ENVIRONMENT_LINK}") final String cbsEnvironmentLink) {
        this.externalServicesReadPlatformService = externalServicesReadPlatformService;
        this.cbsEnvironmentLink = cbsEnvironmentLink;
        if (!isConfigured(cbsEnvironmentLink)) {
            log.warn("CBS_ENVIRONMENT_LINK is not set (value '{}'). User invitations will be refused and hook e-mails will carry this"
                    + " link until it is set to this environment's address.", cbsEnvironmentLink);
        }
    }

    /** Whether the link is set to a real address: not blank and not the shipped default. */
    static boolean isConfigured(final String link) {
        return link != null && !link.isBlank() && !UNCONFIGURED_DEFAULT_LINK.equalsIgnoreCase(link.strip().replaceAll("/+$", ""));
    }

    @Override
    public void sendToUserAccount(String organisationName, String contactName, String address, String username, String unencodedPassword) {
        final String subject = "Welcome to Inkomoko Core Banking System";
        final EmailDetail emailDetail = new EmailDetail(subject,
                invitationHtml(contactName, username, unencodedPassword, this.cbsEnvironmentLink), address, contactName);
        sendDefinedEmail(emailDetail);
    }

    /**
     * Invitation body for a new CBS user. The access link is the configured environment link, the same value hook
     * mail already uses, so a change of address does not require another hardcoded URL.
     */
    public static String invitationHtml(final String contactName, final String username, final String unencodedPassword,
            final String accessLink) {
        if (!isConfigured(accessLink)) {
            throw new GeneralPlatformDomainRuleException("error.msg.cbs.environment.link.not.configured",
                    "The invitation was not sent and the user was not created: CBS_ENVIRONMENT_LINK is not set to this environment's"
                            + " address (current value '" + accessLink + "').",
                    accessLink);
        }
        final StringBuilder builder = new StringBuilder();
        builder.append("<html>").append("<body>").append("<p>Dear <strong>").append(contactName).append("</strong>,</p>")
                .append("<p>Your CBS account has been created. Below are your access credentials:</p>")
                .append("<ul><li><strong>System access link:</strong> <a href=\"").append(accessLink).append("\">").append(accessLink)
                .append("</a></li>").append("<li><strong>Username:</strong> <em>").append(username)
                .append("</em></li><li><strong>Password:</strong> <em>").append(unencodedPassword).append("</em></li>").append("</ul>")
                .append("<p>Please log in and change your password.</p>")
                .append("<p><strong>Note:</strong> Your password has to include uppercase letters, lowercase letters, numbers, and special characters.</p>")
                .append("<p>If you have any questions, kindly reach out to our <a href=\"https://inkomoko.freshservice.com/support/tickets/new\">support team</a></p>")
                .append("<p>Best regards,<br>Inkomoko Team</p>").append("</body>").append("</html>");
        return builder.toString();
    }

    @Override
    public void sendDefinedEmail(EmailDetail emailDetails) {
        final SMTPCredentialsData smtpCredentialsData = this.externalServicesReadPlatformService.getSMTPCredentials();

        final String authuser = smtpCredentialsData.getUsername();
        final String authpwd = smtpCredentialsData.getPassword();

        final JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(smtpCredentialsData.getHost()); // smtp.gmail.com
        mailSender.setPort(Integer.parseInt(smtpCredentialsData.getPort())); // 587

        // Important: Enable less secure app access for the gmail account used in the following authentication

        mailSender.setUsername(authuser); // use valid gmail address
        mailSender.setPassword(authpwd); // use password of the above gmail account

        Properties props = mailSender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.debug", "false");

        // these are the added lines
        props.put("mail.smtp.starttls.enable", "true");
        // props.put("mail.smtp.ssl.enable", "true");

        props.put("mail.smtp.socketFactory.port", Integer.parseInt(smtpCredentialsData.getPort()));
        props.put("mail.smtp.socketFactory.class", "javax.net.ssl.SSLSocketFactory");// NOSONAR
        props.put("mail.smtp.socketFactory.fallback", "true");

        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(smtpCredentialsData.getFromEmail()); // same email address used for the authentication
            helper.setTo(emailDetails.getAddress());
            if (emailDetails.getCc() != null && !emailDetails.getCc().trim().isEmpty()) {
                helper.setCc(emailDetails.getCc().split("\\s*,\\s*"));
            }
            if (emailDetails.getBcc() != null && !emailDetails.getBcc().trim().isEmpty()) {
                helper.setBcc(emailDetails.getBcc().split("\\s*,\\s*"));
            }
            helper.setSubject(emailDetails.getSubject());
            helper.setText(emailDetails.getBody(), true); // 'true' indicates HTML content

            if (emailDetails.getAttachment() != null && emailDetails.getAttachment().length > 0) {
                helper.addAttachment(
                        emailDetails.getAttachmentName(),
                        new javax.mail.util.ByteArrayDataSource(emailDetails.getAttachment(), emailDetails.getAttachmentMimeType())
                );
            }


            mailSender.send(message);

            log.info("Email successfully sent to: {}. Subject: {}", emailDetails.getAddress(), emailDetails.getSubject());

        } catch (Exception e) {
            log.error("Email failed sending to: {}. Subject: {}", emailDetails.getAddress(), emailDetails.getSubject());
            throw new PlatformEmailSendException(e);
        }
    }
}
