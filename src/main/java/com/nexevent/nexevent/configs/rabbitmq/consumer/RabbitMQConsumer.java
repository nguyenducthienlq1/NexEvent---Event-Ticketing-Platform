package com.nexevent.nexevent.configs.rabbitmq.consumer;

import com.nexevent.nexevent.configs.rabbitmq.RabbitMQConfig;
import com.nexevent.nexevent.domains.dto.request.OtpEmailMessage;
import com.nexevent.nexevent.services.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class RabbitMQConsumer {

    private final EmailService emailService;
    public RabbitMQConsumer(EmailService emailService) {
        this.emailService = emailService;
    }

    @RabbitListener(queues = RabbitMQConfig.OTP_EMAIL_QUEUE)
    public void handleEmailNotification(OtpEmailMessage message) {
        log.info("Received request to send email: {}", message.getEmail());
        emailService.sendOtpEmail(message.getEmail(), message.getOtp());
    }
}
