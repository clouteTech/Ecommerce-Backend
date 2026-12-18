package com.shop.admin.service;

import com.shop.admin.config.AppProps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class MailService {
    private static final Logger log = LoggerFactory.getLogger(MailService.class);
    private final JavaMailSender sender;
    private final AppProps props;

    public MailService(JavaMailSender sender, AppProps props) { this.sender = sender; this.props = props; }

    public void sendInvitation(String to, String fullName, String token) {
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(props.mailFrom()); m.setTo(to); m.setSubject("You are invited to administer MarketHub");
        m.setText("Hello " + fullName + ",\n\nYou have been invited as an Administrator.\n\nOpen this link to set your password and enrol your authenticator app (valid for "
                + props.invitationTtlHours() + " hours):\n" + props.appBaseUrl() + "/accept-invite?token=" + token
                + "\n\nIf you did not expect this, ignore this email.");
        sender.send(m);
        log.info("Invitation email sent for {}", fullName);
    }
}