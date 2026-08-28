package com.nexevent.nexevent.configs.rabbitmq;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
@Configuration
public class RabbitMQConfig {

    public static final String OTP_EMAIL_QUEUE = "nexevent.otp.email.queue";
    public static final String EMAIL_EXCHANGE = "nexevent.email.exchange";
    public static final String OTP_EMAIL_ROUTING_KEY = "email.otp.send";

    @Bean
    public Queue otpEmailQueue() {
        return new Queue(OTP_EMAIL_QUEUE, true);
    }

    @Bean
    public TopicExchange emailExchange() {
        return new TopicExchange(EMAIL_EXCHANGE);
    }

    @Bean
    public Binding otpEmailBinding(Queue otpEmailQueue, TopicExchange emailExchange) {
        return BindingBuilder
                .bind(otpEmailQueue)
                .to(emailExchange)
                .with(OTP_EMAIL_ROUTING_KEY);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }

    @Bean
    public AmqpTemplate amqpTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate rabbitTemplate = new RabbitTemplate(connectionFactory);
        rabbitTemplate.setMessageConverter(jsonMessageConverter());
        return rabbitTemplate;
    }
}