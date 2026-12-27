package com.moldy.moldymarket.notification.factory;

import com.moldy.moldymarket.appraisal.report.event.AppraisalReportSubmittedEvent;
import com.moldy.moldymarket.dispute.event.DisputeStatusChangedEvent;
import com.moldy.moldymarket.dispute.enums.DisputeStatus;
import com.moldy.moldymarket.offer.event.OfferEvent;
import com.moldy.moldymarket.order.event.OrderCreatedEvent;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.payment.event.PaymentCompletedEvent;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.event.UserAccountStatusChangedEvent;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.event.WithdrawalChangedEvent;
import com.moldy.shared.notification.NotificationEvent;
import com.moldy.shared.notification.NotificationType;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class NotificationEventFactory {
    private final UserRepository users;

    private static final DateTimeFormatter VN_TIME =
            DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    public NotificationEventFactory(UserRepository users) {
        this.users = users;
    }

    public List<NotificationEvent> from(OrderCreatedEvent event) {
        if (event == null || event.orderId() == null || event.sellerId() == null
                || event.orderCode() == null || event.orderCode().isBlank()) return List.of();
        return List.of(create(event.sellerId(), "OrderCreated", NotificationType.ORDER_CREATED, "ORDER", event.orderId().toString(),
                event.orderId() + ":created", false, "Đơn hàng mới", "Bạn vừa nhận được đơn hàng #" + event.orderCode() + "."));
    }

    public List<NotificationEvent> from(OrderStatusChangedEvent event) {
        // Dispute decisions already notify both parties through DisputeStatusChangedEvent.
        if (event.oldStatus() == null || event.oldStatus() == event.newStatus()
                || event.oldStatus() == OrderStatus.DISPUTED) return List.of();
        return switch (event.newStatus()) {
            case CONFIRMED -> orderUpdate(event, NotificationType.ORDER_CONFIRMED, "Người bán đã xác nhận đơn hàng.", false);
            case SHIPPING -> orderUpdate(event, NotificationType.ORDER_SHIPPED, "Đơn hàng đang được giao.", false);
            case DELIVERED -> orderUpdate(event, NotificationType.ORDER_DELIVERED, "Đơn hàng đã được giao.", false);
            case COMPLETED -> orderUpdate(event, NotificationType.ORDER_COMPLETED, "Đơn hàng đã hoàn tất.", true);
            case EXPIRED -> orderUpdate(event, NotificationType.PAYMENT_EXPIRED, "Đã hết hạn thanh toán đơn hàng.", false);
            case CANCELLED -> orderUpdate(event, NotificationType.ORDER_CANCELLED, "Đơn hàng đã bị hủy.",
                    event.oldStatus() != OrderStatus.PENDING_PAYMENT);
            case REFUNDED -> orderUpdate(event, NotificationType.ESCROW_REFUNDED, "Đơn hàng đã được hoàn tiền.", true);
            case DISPUTED -> orderUpdate(event, NotificationType.DISPUTE_OPENED, "Đơn hàng có khiếu nại mới.", true);
            default -> List.of();
        };
    }

    private List<NotificationEvent> orderUpdate(OrderStatusChangedEvent event, NotificationType type,
                                                String message, boolean notifySeller) {
        var recipients = new java.util.LinkedHashSet<UUID>();
        recipients.add(event.buyerId());
        if (notifySeller) recipients.add(event.sellerId());
        recipients.remove(null);
        recipients.remove(event.actorId());
        return recipients.stream().map(id -> create(id, "OrderStatusChanged", type, "ORDER",
                event.orderId().toString(), event.orderId() + ":" + event.newStatus(), false,
                "Cập nhật đơn hàng", message)).toList();
    }

    public List<NotificationEvent> from(PaymentCompletedEvent event) {
        if (event == null || event.paymentId() == null || event.payerId() == null) return List.of();
        return List.of(create(event.payerId(), "PaymentCompleted", NotificationType.PAYMENT_SUCCEEDED, "PAYMENT", event.paymentId().toString(),
                event.paymentId() + ":completed", true, "Thanh toán thành công", "Thanh toán cho đơn hàng đã thành công."));
    }

    public List<NotificationEvent> from(AppraisalReportSubmittedEvent event) {
        if (event == null || event.reportId() == null || event.sellerId() == null) return List.of();
        return List.of(create(event.sellerId(), "AppraisalReportSubmitted", NotificationType.APPRAISAL_COMPLETED, "APPRAISAL_REPORT",
                event.reportId().toString(), event.reportId() + ":submitted", false, "Báo cáo thẩm định đã sẵn sàng",
                "Người thẩm định đã gửi báo cáo. Bạn có thể xem và phản hồi."));
    }

    public List<NotificationEvent> from(DisputeStatusChangedEvent event) {
        if (event == null || event.disputeId() == null || event.orderId() == null
                || event.buyerId() == null || event.sellerId() == null
                || (event.status() != DisputeStatus.APPROVED && event.status() != DisputeStatus.REJECTED)) return List.of();
        String key = event.disputeId() + ":" + event.status() + ":"
                + (event.transitionAt() == null ? "legacy" : event.transitionAt());
        String outcome = event.status() == DisputeStatus.APPROVED ? "được chấp thuận" : "bị từ chối";
        List<NotificationEvent> result = new ArrayList<>(2);
        result.add(create(event.buyerId(), "DisputeStatusChanged", NotificationType.DISPUTE_RESOLVED, "ORDER", event.orderId().toString(), key, true,
                "Tranh chấp đơn hàng đã được giải quyết", "Yêu cầu tranh chấp " + outcome + "."));
        if (!event.buyerId().equals(event.sellerId())) result.add(create(event.sellerId(), "DisputeStatusChanged", NotificationType.DISPUTE_RESOLVED,
                "ORDER", event.orderId().toString(), key, true, "Tranh chấp đơn hàng đã được giải quyết", "Yêu cầu tranh chấp " + outcome + "."));
        return List.copyOf(result);
    }

    public List<NotificationEvent> from(WithdrawalChangedEvent event) {
        if (event == null || event.withdrawalId() == null || event.userId() == null || event.status() == null) return List.of();
        return List.of(create(event.userId(), "WithdrawalChanged", NotificationType.WITHDRAWAL_STATUS_CHANGED, "WITHDRAWAL",
                event.withdrawalId().toString(), event.withdrawalId() + ":" + event.status(), true,
                "Cập nhật yêu cầu rút tiền", "Trạng thái yêu cầu rút tiền: " + event.status() + "."));
    }

    public List<NotificationEvent> from(UserAccountStatusChangedEvent event) {
        if (event == null || event.userId() == null || event.historyId() == null || event.newStatus() == null) return List.of();
        boolean locked = event.newStatus() == UserStatus.LOCKED;
        if (!locked && event.newStatus() != UserStatus.ACTIVE) return List.of();
        String content;
        if (locked) {
            String duration = event.lockedUntil() == null
                    ? "Tài khoản bị khóa cho đến khi quản trị viên mở lại."
                    : "Tài khoản sẽ tự động mở lại vào " + VN_TIME.format(event.lockedUntil()) + ".";
            content = "Lý do: " + event.reason() + ". " + duration
                    + " Nếu bạn cho rằng đây là nhầm lẫn, vui lòng liên hệ bộ phận hỗ trợ.";


        }
        else {
            content = "Bạn có thể đăng nhập và sử dụng Moldy Market bình thường.";
        }
        return List.of(create(event.userId(), "UserAccountStatusChanged",
                locked ? NotificationType.ACCOUNT_LOCKED : NotificationType.ACCOUNT_UNLOCKED,
                "USER", event.userId().toString(), event.historyId().toString(), true,
                locked ? "Tài khoản của bạn đã bị khóa" : "Tài khoản của bạn đã được mở khóa", content));
    }

    public List<NotificationEvent> from(OfferEvent event) {
        if (event == null || event.offer() == null || event.offer().getId() == null
                || event.recipientId() == null || event.status() == null) return List.of();

        var offer = event.offer();
        NotificationType type = switch (event.status()) {
            case PENDING -> offer.getPreviousOfferId() == null
                    ? NotificationType.OFFER_RECEIVED : NotificationType.OFFER_COUNTERED;
            case ACCEPTED -> NotificationType.OFFER_ACCEPTED;
            case REJECTED -> NotificationType.OFFER_REJECTED;
            case CANCELLED -> NotificationType.OFFER_CANCELLED;
            case EXPIRED -> NotificationType.OFFER_EXPIRED;
            case SUPERSEDED -> null;
        };
        if (type == null) return List.of();

        String title = switch (type) {
            case OFFER_RECEIVED -> "Bạn có đề nghị trả giá mới";
            case OFFER_COUNTERED -> "Đối phương vừa đề xuất mức giá mới";
            case OFFER_ACCEPTED -> "Đề nghị trả giá đã được chấp nhận";
            case OFFER_REJECTED -> "Đề nghị trả giá bị từ chối";
            case OFFER_CANCELLED -> "Đề nghị trả giá đã bị hủy";
            case OFFER_EXPIRED -> "Đề nghị trả giá đã hết hạn";
            default -> "Cập nhật thương lượng giá";
        };
        return List.of(create(event.recipientId(), "OfferStatusChanged", type, "OFFER",
                offer.getId().toString(), offer.getId() + ":" + event.status(), false,
                title, "Mức giá thương lượng: " + formatVnd(offer.getPrice()) + "."));
    }

    public List<NotificationEvent> from(SellerSettlementCompletedEvent event) {
        if (event == null
                || event.orderId() == null
                || event.sellerId() == null
                || event.orderCode() == null
                || event.orderCode().isBlank()
                || event.amount() == null) {
            return List.of();
        }

        if (event.invalidBankReason() != null) {
            return List.of(create(event.sellerId(), "SellerSettlementCreditedToWallet",
                    NotificationType.SELLER_SETTLEMENT_COMPLETED, "WALLET", event.orderId().toString(),
                    event.orderId() + ":invalid-bank-wallet-payout", false,
                    "Tiền bán hàng đã được cộng vào ví",
                    "Đơn #" + event.orderCode() + " đã được cộng " + formatVnd(event.amount())
                            + " vào ví do thông tin ngân hàng không hợp lệ. Lý do: " + event.invalidBankReason()
                            + ". Vui lòng kiểm tra lại tài khoản nhận tiền. Bạn có thể tạo yêu cầu rút tiền từ ví."));
        }

        return List.of(create(
                event.sellerId(),
                "SellerSettlementCompleted",
                NotificationType.SELLER_SETTLEMENT_COMPLETED,
                "ORDER",
                event.orderId().toString(),
                event.orderId() + ":bank-transfer-completed",
                true,
                "Tiền quyết toán đã được chuyển",
                "Khoản tiền " + formatVnd(event.amount())
                        + " của đơn hàng #" + event.orderCode()
                        + " đã được chuyển vào tài khoản ngân hàng của bạn."
        ));
    }

    private static String formatVnd(java.math.BigDecimal amount) {
        if (amount == null) return "0 ₫";
        var whole = amount.setScale(0, java.math.RoundingMode.HALF_UP);
        var formatter = java.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag("vi-VN"));
        return formatter.format(whole) + " ₫";
    }

    private NotificationEvent create(UUID recipient, String eventType, NotificationType type, String referenceType,
            String referenceId, String key, boolean emailEnabled, String title, String content) {
        String identity = eventType + ":" + key + ":" + recipient;
        String eventId = stableId("event:" + identity);
        String notificationId = stableId("notification:" + identity);
        String email = emailEnabled
                ? users.findById(recipient).map(User::getEmail).orElse(null)
                : null;
        return new NotificationEvent(1, eventId, eventType, notificationId, referenceType, referenceId,
                recipient.toString(), type, referenceType, referenceId,
                title, content, Instant.now(), email, emailEnabled && email != null && !email.isBlank());
    }

    private static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
