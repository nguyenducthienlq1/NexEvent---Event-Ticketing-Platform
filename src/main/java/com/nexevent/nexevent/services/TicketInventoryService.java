package com.nexevent.nexevent.services;

import com.nexevent.nexevent.domains.entities.OrderItem;
import com.nexevent.nexevent.domains.entities.TicketType;
import com.nexevent.nexevent.domains.enums.StatusTicketType;
import com.nexevent.nexevent.repositories.TicketTypeRepository;
import com.nexevent.nexevent.utils.exception.IdInvalidException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
public class TicketInventoryService {

    private final TicketTypeRepository ticketTypeRepository;

    /**
     * Trả lại (restock) soldQuantity cho các TicketType bị ảnh hưởng bởi danh sách OrderItem.
     * Dùng Pessimistic Locking, lock theo thứ tự id tăng dần để tránh deadlock
     * khi nhiều transaction (user cancel tay + job scheduled) chạy song song.
     *
     * Method này PHẢI được gọi từ bên trong 1 @Transactional đã mở sẵn
     * (không tự mở transaction riêng) để cùng transaction với việc cancel Order.
     */
    public void restockTicketTypes(List<OrderItem> orderItems) {
        if (orderItems.isEmpty()) {
            return;
        }

        // Gom số lượng cần trừ theo từng ticketTypeId
        Map<Long, Integer> quantityToRestockByTicketTypeId = new TreeMap<>();
        for (OrderItem orderItem : orderItems) {
            Long ticketTypeId = orderItem.getTicketType().getId();
            quantityToRestockByTicketTypeId.merge(ticketTypeId, orderItem.getQuantity(), Integer::sum);
        }

        // Lock từng TicketType theo thứ tự id tăng dần rồi mới update
        for (Map.Entry<Long, Integer> entry : quantityToRestockByTicketTypeId.entrySet()) {
            Long ticketTypeId = entry.getKey();
            int qtyToRestock = entry.getValue();

            TicketType ticketType = ticketTypeRepository.findByIdForUpdate(ticketTypeId)
                    .orElseThrow(() -> new IdInvalidException("TicketType with id '" + ticketTypeId + "' does not exist!"));

            int currentSold = ticketType.getSoldQuantity() == null ? 0 : ticketType.getSoldQuantity();
            ticketType.setSoldQuantity(currentSold - qtyToRestock);

            if (ticketType.getStatus() == StatusTicketType.SOLD_OUT) {
                ticketType.setStatus(StatusTicketType.AVAILABLE);
            }
        }
    }
}