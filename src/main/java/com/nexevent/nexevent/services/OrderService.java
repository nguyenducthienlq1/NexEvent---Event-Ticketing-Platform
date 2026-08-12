package com.nexevent.nexevent.services;

import com.nexevent.nexevent.domains.dto.request.OrderItemReqDTO;
import com.nexevent.nexevent.domains.dto.request.OrderReqDTO;
import com.nexevent.nexevent.domains.dto.response.OrderResDTO;
import com.nexevent.nexevent.domains.dto.response.ResOrderPaidDTO;
import com.nexevent.nexevent.domains.entities.*;
import com.nexevent.nexevent.domains.enums.OrderStatus;
import com.nexevent.nexevent.domains.enums.StatusTicketType;
import com.nexevent.nexevent.repositories.*;
import com.nexevent.nexevent.utils.exception.IdInvalidException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
public class OrderService {
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final RedisTemplate<String, String> redisTemplate;
    private final TicketTypeRepository ticketTypeRepository;
    private final UserRepository userRepository;
    private final TicketService ticketService;
    public OrderService(OrderRepository orderRepository,
                        RedisTemplate<String, String> redisTemplate,
                        OrderItemRepository orderItemRepository,
                        TicketTypeRepository ticketTypeRepository,
                        UserRepository userRepository,
                        TicketService ticketService) {
        this.orderRepository = orderRepository;
        this.redisTemplate = redisTemplate;
        this.orderItemRepository = orderItemRepository;
        this.ticketTypeRepository = ticketTypeRepository;
        this.userRepository = userRepository;
        this.ticketService = ticketService;
    }
    @Value("${nexevent.order.max-ticket-per-order}")
    private int MAX_TICKET_PER_ORDER;

    private String generateOrderCode() {
        String currentDate = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        String redisKey = "nexevent:order_seq:" + currentDate;
        Long sequenceNumber = redisTemplate.opsForValue().increment(redisKey);
        if (sequenceNumber != null && sequenceNumber == 1) {
            redisTemplate.expire(redisKey, 24, TimeUnit.HOURS);
        }
        return String.format("ORD-%s-%04d", currentDate, sequenceNumber);
    }

    @Transactional
    public OrderResDTO createOrder(OrderReqDTO dto, String userEmail) {
        //Lấy thông tin người dùng
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new IdInvalidException("User doesn't exists"));

        // Dùng Redis khóa request spam, lỡ bấm nhanh quá
        String lockKey = "lock:create_order:" + user.getId();
        Boolean isLocked = redisTemplate.opsForValue().setIfAbsent(lockKey, "locked", 5, TimeUnit.SECONDS);
        if (Boolean.FALSE.equals(isLocked)) {
            throw new IdInvalidException("You're working too fast! Please wait a few seconds.");
        }
        try {
            // Bắt buộc thanh toán Order trước khi tạo Order mới
            if (orderRepository.existsByUserAndStatus(user, OrderStatus.PENDING)) {
                throw new IdInvalidException("You have an outstanding order! Please complete or cancel the old order.");
            }

            // Chỉ cho phép mua số lượng vé giới hạn
            int totalTicket = dto.getItems().stream().mapToInt(OrderItemReqDTO::getQuantity).sum();
            if (totalTicket > MAX_TICKET_PER_ORDER) {
                throw new IdInvalidException("Excessive purchase limit! You can only buy a maximum of " + MAX_TICKET_PER_ORDER + " ticket.");
            }

            // Gom nhóm tránh Hacker gửi trùng ID vé
            Map<Long, Integer> ticketQuantityMap = dto.getItems().stream()
                    .collect(Collectors.groupingBy(
                            OrderItemReqDTO::getTicketTypeId,
                            Collectors.summingInt(OrderItemReqDTO::getQuantity)
                    ));

            Order newOrder = Order.builder()
                    .user(user)
                    .orderCode(generateOrderCode())
                    .totalAmount(BigDecimal.ZERO)
                    .status(OrderStatus.PENDING)
                    .build();
            newOrder = orderRepository.save(newOrder);

            BigDecimal totalOrderAmount = BigDecimal.ZERO;
            List<OrderItem> orderItems = new ArrayList<>();
            LocalDateTime now = LocalDateTime.now();

            for (Map.Entry<Long, Integer> entry : ticketQuantityMap.entrySet()) {
                Integer quantityToBuy = entry.getValue();
                TicketType ticketType = ticketTypeRepository.findByIdWithLock(entry.getKey())
                        .orElseThrow(() -> new IdInvalidException("Ticket not found"));

                if (ticketType.getStatus() != StatusTicketType.AVAILABLE) {
                    throw new IdInvalidException("Ticket '" + ticketType.getTitle() + "' is currently unavailable for sale.");
                }

                if (ticketType.getStartTime() != null && now.isBefore(ticketType.getStartTime())) {
                    throw new IdInvalidException("The sale period for ticket '" + ticketType.getTitle() + "' has not started yet.");
                }

                if (ticketType.getEndTime() != null && now.isAfter(ticketType.getEndTime())) {
                    throw new IdInvalidException("The sale period for ticket '" + ticketType.getTitle() + "' has ended.");
                }

                if (ticketType.getEvent() == null || !ticketType.getEvent().isActive()) {
                    throw new IdInvalidException("The event associated with this ticket has been canceled or is inactive.");
                }

                // Tính toán số lượng vé còn lại
                int currentSold = ticketType.getSoldQuantity() == null ? 0 : ticketType.getSoldQuantity();
                int remainQty = ticketType.getTotalQuantity() - currentSold;

                if (remainQty < quantityToBuy) {
                    throw new IdInvalidException("Not enough tickets available. Ticket '" + ticketType.getTitle() + "' only has " + remainQty + " remaining.");
                }

                BigDecimal itemSubtotal = ticketType.getPrice().multiply(BigDecimal.valueOf(quantityToBuy));
                totalOrderAmount = totalOrderAmount.add(itemSubtotal);

                // Cập nhật số lượng vé
                ticketType.setSoldQuantity(currentSold + quantityToBuy);
                if (ticketType.getSoldQuantity().equals(ticketType.getTotalQuantity())) {
                    ticketType.setStatus(StatusTicketType.SOLD_OUT);
                }

                OrderItem orderItem = OrderItem.builder()
                        .order(newOrder)
                        .ticketType(ticketType)
                        .quantity(quantityToBuy)
                        .unitPrice(ticketType.getPrice())
                        .subtotal(itemSubtotal)
                        .build();
                orderItems.add(orderItem);
            }

            orderItemRepository.saveAll(orderItems);
            newOrder.setTotalAmount(totalOrderAmount);

            return revertToResDTO(newOrder);

        } finally {
            // Mở khóa Redis ngay lập tức sau khi chạy xong (dù thành công hay thất bại)
            redisTemplate.delete(lockKey);
        }
    }
    @Transactional
    public void cancelOrder(Long id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new IdInvalidException("Order with id '" + id + "' does not exist!"));

        if (order.getStatus() == OrderStatus.CANCELLED) {
            throw new IdInvalidException("Order with id '" + id + "' is already cancelled!");
        }
        order.setStatus(OrderStatus.CANCELLED);
        List<OrderItem> orderItems = orderItemRepository.findByOrderIdWithTicketType(id);
        for (OrderItem orderItem : orderItems) {
            TicketType ticketType = orderItem.getTicketType();
            int currentSold = ticketType.getSoldQuantity() == null ? 0 : ticketType.getSoldQuantity();
            // Trả lại số lượng đã bán cho Loại vé
            ticketType.setSoldQuantity(currentSold - orderItem.getQuantity());
            // Nếu loại vé đó SOLD_OUT thì chuyển lại thành AVAILABLE
            if (ticketType.getStatus() == StatusTicketType.SOLD_OUT){
                ticketType.setStatus(StatusTicketType.AVAILABLE);
            }
        }
        orderRepository.save(order);
    }
    @Transactional
    public ResOrderPaidDTO processPayment(Long idOrder){
        Optional<Order> order = orderRepository.findById(idOrder);
        if (!order.isPresent()) {
            throw new IdInvalidException("Order with id '" + idOrder + "' does not exist!");
        }
        if (order.get().getStatus() == OrderStatus.PAID) {
            throw new RuntimeException("This order have been paid.");
        }
        order.get().setStatus(OrderStatus.PAID);
        orderRepository.save(order.get());
        List<Ticket> createdTicket =  ticketService.createAllTicketsOfOrder(idOrder);
        return ResOrderPaidDTO.builder()
                .orderCode(order.get().getOrderCode())
                .status(order.get().getStatus().toString())
                .totalTicketsGenerated(createdTicket.size())
                .tickets(createdTicket.stream().map(t -> ResOrderPaidDTO.TicketInfo.builder()
                        .id(t.getId())
                        .ticketTypeName(t.getOrderItem().getTicketType().getTitle())
                        .qrCode(t.getQrCode()).build()).toList())
                .build();
    }

    public Optional<Order> findById(Long id){
        return orderRepository.findById(id);
    }
    public OrderResDTO revertToResDTO(Order order) {
        return OrderResDTO
                .builder()
                .id(order.getId())
                .orderCode(order.getOrderCode())
                .totalAmount(order.getTotalAmount())
                .status(order.getStatus())
                .createdAt(order.getCreatedAt())
                .build();

    }
}
