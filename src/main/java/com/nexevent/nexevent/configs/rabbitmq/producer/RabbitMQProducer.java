package com.nexevent.nexevent.configs.rabbitmq.producer;

import com.nexevent.nexevent.configs.rabbitmq.RabbitMQConfig;
import com.nexevent.nexevent.domains.dto.request.OtpEmailMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class RabbitMQProducer {

    private final RabbitTemplate rabbitTemplate;
    public RabbitMQProducer(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void sendOtpEmailMessage(OtpEmailMessage message) {
        log.info("Pushing OTP email task to RabbitMQ for: {}", message.getEmail());
        rabbitTemplate.convertAndSend(
                RabbitMQConfig.EMAIL_EXCHANGE,
                RabbitMQConfig.OTP_EMAIL_ROUTING_KEY,
                message
        );
    }
}
