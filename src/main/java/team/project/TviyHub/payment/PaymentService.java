package team.project.TviyHub.payment;

import com.stripe.model.Event;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import team.project.TviyHub.booking.Booking;
import team.project.TviyHub.config.HubSchedule;
import team.project.TviyHub.exception.ConflictException;
import team.project.TviyHub.exception.ResourceNotFoundException;
import team.project.TviyHub.payment.dto.PaymentCompletedEvent;
import team.project.TviyHub.payment.dto.PaymentUpdateDto;
import team.project.TviyHub.payment.dto.StripeSessionResponseDto;
import team.project.TviyHub.subscription.Subscription;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.stream.Collectors;

import static team.project.TviyHub.config.HubSchedule.KYIV_ZONE;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final StripeGateway stripeGateway;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;

    @Transactional(readOnly = true)
    public List<Payment> getAllPayments() {
        return paymentRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Payment getPaymentById(Long id) {
        return paymentRepository.findById(id).orElseThrow(
                () -> new ResourceNotFoundException("Payment transaction not found with id: " + id));
    }

    @Transactional
    public Payment updatePaymentStatus(Long id, PaymentUpdateDto dto) {
        Payment payment = getPaymentById(id);

        if (dto.status() == Payment.PaymentStatus.PAID) {
            validatePayableState(payment);
        }

        return markAsPaidOrUnpaid(payment, dto.status(), dto.paymentMethod());
    }

    public StripeSessionResponseDto createStripeSession(
            Long paymentId,
            String successUrl,
            String cancelUrl,
            Long currentUserId
    ) {
        SessionCreateParams params = transactionTemplate.execute(status -> {
            Payment payment = getPaymentById(paymentId);
            validatePaymentOwnership(payment, currentUserId);
            validatePayableState(payment);

            long stripeAmount = payment.getAmount().multiply(new BigDecimal(100)).longValue();

            return SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.PAYMENT)
                    .setSuccessUrl(successUrl + "?session_id={CHECKOUT_SESSION_ID}")
                    .setCancelUrl(cancelUrl)
                    .setExpiresAt(calculateStripeExpiresAt(payment))
                    .setCurrency("uah")
                    .addLineItem(buildLineItem(payment, stripeAmount))
                    .build();
        });

        Session session = stripeGateway.createCheckoutSession(params, "checkout-single-" + paymentId);

        transactionTemplate.executeWithoutResult(status -> {
            Payment payment = getPaymentById(paymentId);
            payment.setExternalTransactionId(session.getId());
            payment.setPaymentMethod(Payment.PaymentMethod.STRIPE);
            paymentRepository.save(payment);
        });

        return new StripeSessionResponseDto(session.getUrl(), session.getId());
    }

    public StripeSessionResponseDto createBatchStripeSession(
            List<Long> paymentIds,
            String successUrl,
            String cancelUrl,
            Long currentUserId
    ) {
        List<Long> uniqueIds = paymentIds.stream().distinct().sorted().toList();

        SessionCreateParams params = transactionTemplate.execute(status -> {
            List<Payment> payments = paymentRepository.findAllById(uniqueIds);
            if (payments.size() != uniqueIds.size()) {
                throw new ResourceNotFoundException("One or more payment transactions were not found.");
            }

            for (Payment payment : payments) {
                validatePaymentOwnership(payment, currentUserId);
                validatePayableState(payment);
            }

            long earliestExpiresAt = payments.stream()
                    .mapToLong(this::calculateStripeExpiresAt)
                    .min()
                    .orElseGet(() -> ZonedDateTime.now(KYIV_ZONE).plusHours(24).toEpochSecond());

            SessionCreateParams.Builder paramsBuilder = SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.PAYMENT)
                    .setSuccessUrl(successUrl + "?session_id={CHECKOUT_SESSION_ID}")
                    .setCancelUrl(cancelUrl)
                    .setExpiresAt(earliestExpiresAt)
                    .setCurrency("uah");

            for (Payment payment : payments) {
                long stripeAmount = payment.getAmount().multiply(new BigDecimal(100)).longValue();
                paramsBuilder.addLineItem(buildLineItem(payment, stripeAmount));
            }
            return paramsBuilder.build();
        });

        String batchKey = uniqueIds.stream().map(String::valueOf).collect(Collectors.joining("-"));
        Session session = stripeGateway.createCheckoutSession(params, "checkout-batch-" + batchKey);

        transactionTemplate.executeWithoutResult(status -> {
            List<Payment> payments = paymentRepository.findAllById(uniqueIds);
            for (Payment payment : payments) {
                payment.setExternalTransactionId(session.getId());
                payment.setPaymentMethod(Payment.PaymentMethod.STRIPE);
            }
            paymentRepository.saveAll(payments);
        });

        return new StripeSessionResponseDto(session.getUrl(), session.getId());
    }

    public List<Payment> verifyStripePayment(String sessionId) {
        List<Payment> existing = paymentRepository.findAllByExternalTransactionId(sessionId);
        if (existing.isEmpty()) {
            throw new ResourceNotFoundException("Payments with Stripe session ID not found: " + sessionId);
        }

        if (existing.stream().allMatch(p -> p.getStatus() == Payment.PaymentStatus.PAID)) {
            return existing;
        }

        Session session = stripeGateway.retrieveSession(sessionId);

        if (!"paid".equals(session.getPaymentStatus())) {
            throw new IllegalStateException("Stripe payment was not completed successfully. Status: " + session.getPaymentStatus());
        }

        return transactionTemplate.execute(status -> {
            List<Payment> payments = paymentRepository.findAllByExternalTransactionId(sessionId);
            return payments.stream()
                    .map(p -> p.getStatus() == Payment.PaymentStatus.PAID
                            ? p
                            : markAsPaidOrUnpaid(p, Payment.PaymentStatus.PAID, Payment.PaymentMethod.STRIPE))
                    .toList();
        });
    }

    public void handleStripeWebhook(String payload, String sigHeader) {
        Event event = stripeGateway.parseWebhookEvent(payload, sigHeader);

        if ("checkout.session.completed".equals(event.getType())) {
            EventDataObjectDeserializer dataObjectDeserializer = event.getDataObjectDeserializer();
            if (dataObjectDeserializer.getObject().isPresent()
                    && dataObjectDeserializer.getObject().get() instanceof Session session
                    && "paid".equals(session.getPaymentStatus())) {

                transactionTemplate.executeWithoutResult(status -> {
                    List<Payment> payments = paymentRepository.findAllByExternalTransactionId(session.getId());
                    if (payments.isEmpty()) {
                        log.warn("Payments not found for Stripe session ID: {}", session.getId());
                    } else {
                        for (Payment payment : payments) {
                            if (payment.getStatus() != Payment.PaymentStatus.PAID) {
                                markAsPaidOrUnpaid(payment, Payment.PaymentStatus.PAID, Payment.PaymentMethod.STRIPE);
                                log.info("Payment {} confirmed via Stripe webhook (session {})", payment.getId(), session.getId());
                            }
                        }
                    }
                });
            }
        }
    }

    private Payment markAsPaidOrUnpaid(Payment payment, Payment.PaymentStatus status, Payment.PaymentMethod method) {
        payment.setStatus(status);
        payment.setPaymentMethod(method);

        if (status == Payment.PaymentStatus.PAID) {
            payment.setPaidAt(LocalDateTime.now(KYIV_ZONE));
            Payment saved = paymentRepository.save(payment);

            Long bookingId = payment.getBooking() != null ? payment.getBooking().getId() : null;
            Long subscriptionId = payment.getSubscription() != null ? payment.getSubscription().getId() : null;
            eventPublisher.publishEvent(new PaymentCompletedEvent(saved.getId(), bookingId, subscriptionId));
            return saved;
        } else if (status == Payment.PaymentStatus.UNPAID) {
            payment.setPaidAt(null);
        }
        return paymentRepository.save(payment);
    }

    private SessionCreateParams.LineItem buildLineItem(Payment payment, long stripeAmount) {
        return SessionCreateParams.LineItem.builder()
                .setQuantity(1L)
                .setPriceData(
                        SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("uah")
                                .setUnitAmount(stripeAmount)
                                .setProductData(
                                        SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                                .setName(buildProductName(payment))
                                                .setDescription(buildProductDescription(payment))
                                                .build()
                                )
                                .build()
                )
                .build();
    }

    private String buildProductName(Payment payment) {
        if (payment.getBooking() != null && payment.getBooking().getWorkspace() != null) {
            return payment.getBooking().getWorkspace().getName();
        } else if (payment.getSubscription() != null && payment.getSubscription().getWorkspace() != null) {
            return payment.getSubscription().getWorkspace().getName();
        }
        return "Оплата послуг хабу #" + payment.getId();
    }

    private String buildProductDescription(Payment payment) {
        if (payment.getBooking() != null) {
            Booking b = payment.getBooking();
            String timeRange = (b.getStartTime() != null && b.getEndTime() != null)
                    ? ", " + b.getStartTime() + "–" + b.getEndTime()
                    : "";
            return "Бронювання • " + b.getBookingDate() + timeRange;
        } else if (payment.getSubscription() != null) {
            Subscription s = payment.getSubscription();
            return "Абонемент • з " + s.getStartDate() + " до " + s.getEndDate();
        }
        return null;
    }

    private void validatePaymentOwnership(Payment payment, Long currentUserId) {
        Long ownerId = null;
        if (payment.getBooking() != null && payment.getBooking().getUser() != null) {
            ownerId = payment.getBooking().getUser().getId();
        } else if (payment.getSubscription() != null && payment.getSubscription().getUser() != null) {
            ownerId = payment.getSubscription().getUser().getId();
        }

        if (ownerId == null || !ownerId.equals(currentUserId)) {
            throw new AccessDeniedException("You do not have permission to pay for this order.");
        }
    }

    private void validatePayableState(Payment payment) {
        if (payment.getStatus() == Payment.PaymentStatus.PAID) {
            throw new ConflictException("Payment is already paid.");
        }
        if (payment.getBooking() != null && payment.getBooking().getStatus() == Booking.BookingStatus.CANCELLED) {
            throw new ConflictException("Cannot pay for a cancelled booking.");
        }
        if (payment.getSubscription() != null && payment.getSubscription().getStatus() == Subscription.SubscriptionStatus.CANCELLED) {
            throw new ConflictException("Cannot pay for a cancelled subscription.");
        }
    }

    private long calculateStripeExpiresAt(Payment payment) {
        ZonedDateTime now = ZonedDateTime.now(KYIV_ZONE);
        long minExpiresAt = now.plusMinutes(31).toEpochSecond();
        long maxExpiresAt = now.plusHours(24).toEpochSecond();

        if (payment.getBooking() != null) {
            Booking booking = payment.getBooking();
            LocalTime start = booking.getStartTime() != null ? booking.getStartTime() : HubSchedule.OPEN_TIME;
            ZonedDateTime bookingStart = LocalDateTime.of(booking.getBookingDate(), start).atZone(KYIV_ZONE);
            ZonedDateTime createdPlus24h = booking.getCreatedAt().plusHours(24).atZone(KYIV_ZONE);

            ZonedDateTime deadline = createdPlus24h.isBefore(bookingStart) ? createdPlus24h : bookingStart;
            return Math.max(minExpiresAt, Math.min(deadline.toEpochSecond(), maxExpiresAt));
        }

        if (payment.getSubscription() != null) {
            Subscription sub = payment.getSubscription();
            ZonedDateTime createdPlus24h = sub.getCreatedAt().plusHours(24).atZone(KYIV_ZONE);
            ZonedDateTime startDayClose = sub.getStartDate().atTime(HubSchedule.CLOSE_TIME).atZone(KYIV_ZONE);

            ZonedDateTime deadline = createdPlus24h.isBefore(startDayClose) ? createdPlus24h : startDayClose;
            return Math.max(minExpiresAt, Math.min(deadline.toEpochSecond(), maxExpiresAt));
        }

        return maxExpiresAt;
    }

    public Payment confirmRefund(Long id) {
        Payment payment = transactionTemplate.execute(status -> {
            Payment p = paymentRepository.findById(id)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + id));

            if (p.getStatus() != Payment.PaymentStatus.REFUND_PENDING) {
                throw new ConflictException("Only payments with REFUND_PENDING status can be confirmed as refunded");
            }
            return p;
        });

        boolean isStripe = payment.getPaymentMethod() == Payment.PaymentMethod.STRIPE
                || (payment.getExternalTransactionId() != null && payment.getExternalTransactionId().startsWith("cs_"));

        if (isStripe) {
            String sessionId = payment.getExternalTransactionId();
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalStateException("Missing Stripe session ID for payment: " + payment.getId());
            }
            stripeGateway.refundPayment(sessionId, payment.getAmount(), "refund-payment-" + payment.getId());
            log.info("Stripe refund succeeded for payment {} (amount: {} UAH)", payment.getId(), payment.getAmount());
        }

        return transactionTemplate.execute(status -> {
            Payment p = getPaymentById(id);
            p.setStatus(Payment.PaymentStatus.REFUNDED);
            p.setRefundedAt(LocalDateTime.now(KYIV_ZONE));
            return paymentRepository.save(p);
        });
    }
}
