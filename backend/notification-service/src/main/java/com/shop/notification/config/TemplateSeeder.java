package com.shop.notification.config;

import com.shop.notification.domain.Entities.Template;
import com.shop.notification.domain.repo.TemplateRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Default templates (EMAIL + IN_APP share a code). Editable later by admins; existing rows are never overwritten. */
@Component
public class TemplateSeeder implements ApplicationRunner {
    private final TemplateRepository templates;
    public TemplateSeeder(TemplateRepository templates) { this.templates = templates; }

    private static final String[][] DATA = {
            {"ORDER_PLACED", "Order {{orderNumber}} placed", "Thank you! We received your order {{orderNumber}} for {{totalFormatted}}."},
            {"ORDER_PAID", "Payment received for {{orderNumber}}", "Your payment of {{totalFormatted}} for order {{orderNumber}} was received. The seller will start preparing it."},
            {"PAYMENT_FAILED", "Payment failed for {{orderNumber}}", "The payment for order {{orderNumber}} did not go through. You can try again from your orders page."},
            {"ORDER_CANCELLED", "Order {{orderNumber}} cancelled", "Your order {{orderNumber}} was cancelled. {{reason}}"},
            {"ORDER_STATUS", "Order {{orderNumber}} is {{statusLabel}}", "Your order {{orderNumber}} is now {{statusLabel}}."},
            {"SHIPMENT_CREATED", "Your order has shipped", "A shipment was created for your order. Tracking: {{tracking}}."},
            {"SHIPMENT_DELIVERED", "Your parcel was delivered", "Your parcel was delivered. You can request a return within the return window if something is wrong."},
            {"RETURN_ACK", "Return requested for {{orderNumber}}", "We received your return request for order {{orderNumber}}. The seller will review it shortly."},
            {"RETURN_UPDATE", "Return for {{orderNumber}} {{returnStatus}}", "Your return for order {{orderNumber}} is now {{returnStatus}}."},
            {"REFUND_COMPLETED", "Refund of {{amountFormatted}} completed", "Your refund of {{amountFormatted}} has been issued to your original payment method."},
            {"NEW_ORDER", "New order {{orderNumber}}", "You have a new order {{orderNumber}}. Open your orders to accept and pack it."},
            {"ORDER_CANCELLED_SELLER", "Order {{orderNumber}} was cancelled", "The customer cancelled order {{orderNumber}}. No action is needed."},
            {"RETURN_REQUESTED_SELLER", "Return requested for {{orderNumber}}", "A customer asked to return items from order {{orderNumber}}. Please review the request."},
            {"SETTLEMENT_UPDATE", "Settlement update", "There is an update on your settlement or payout ({{type}})."},
            {"SELLER_STATUS", "Your seller account is {{statusLabel}}", "Your seller account status changed to {{statusLabel}}."},
            {"PRODUCT_STATUS", "{{title}}: {{statusLabel}}", "Your product {{title}} is now {{statusLabel}}. {{reason}}"},
            {"LOW_STOCK", "Low stock: {{sku}}", "Only {{available}} units of {{sku}} are available. Receive more stock to keep selling."},
            {"REFUND_FAILED_ADMIN", "A refund failed", "A customer refund failed and needs attention on the Refunds page."},
            {"PRODUCT_SUBMITTED_ADMIN", "Product waiting for review", "{{title}} was submitted for approval."},
    };

    @Override
    public void run(ApplicationArguments args) {
        for (String[] t : DATA) for (String ch : new String[]{"IN_APP", "EMAIL"}) {
            if (templates.findByCodeAndChannel(t[0], ch).isPresent()) continue;
            Template x = new Template(); x.setId(UUID.nameUUIDFromBytes((t[0] + ch).getBytes())); x.setCode(t[0]); x.setChannel(ch); x.setSubject(t[1]); x.setBody(t[2]); templates.save(x);
        }
    }
}
