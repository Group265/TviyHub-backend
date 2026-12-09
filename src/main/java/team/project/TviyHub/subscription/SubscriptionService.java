package team.project.TviyHub.subscription;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.project.TviyHub.booking.Booking;
import team.project.TviyHub.booking.BookingRepository;
import team.project.TviyHub.config.HubSchedule;
import team.project.TviyHub.exception.BadRequestException;
import team.project.TviyHub.exception.ConflictException;
import team.project.TviyHub.exception.ForbiddenException;
import team.project.TviyHub.exception.ResourceNotFoundException;
import team.project.TviyHub.payment.Payment;
import team.project.TviyHub.payment.dto.PaymentCompletedEvent;
import team.project.TviyHub.subscription.dto.SubscriptionRequest;
import team.project.TviyHub.subscription.dto.SubscriptionResponse;
import team.project.TviyHub.tariff.Tariff;
import team.project.TviyHub.tariff.TariffRepository;
import team.project.TviyHub.user.User;
import team.project.TviyHub.user.UserRepository;
import team.project.TviyHub.workspace.Workspace;
import team.project.TviyHub.workspace.WorkspaceRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static team.project.TviyHub.config.HubSchedule.KYIV_ZONE;

@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionService {
    private static final BigDecimal MONTHLY_SUBSCRIPTION_PRICE = BigDecimal.valueOf(3500.00);
    private static final int SUBSCRIPTION_DURATION_MONTHS = 1;

    private final SubscriptionRepository subscriptionRepository;
    private final WorkspaceRepository workspaceRepository;
    private final BookingRepository bookingRepository;
    private final TariffRepository tariffRepository;
    private final UserRepository userRepository;
    private final SubscriptionMapper subscriptionMapper;
    private final EntityManager entityManager;

    @Transactional
    public Subscription createSubscription(Long userId, SubscriptionRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        Workspace workspace = workspaceRepository.findByIdForUpdate(request.workspaceId())
                .orElseThrow(() -> new ResourceNotFoundException("Workspace not found with id: " + request.workspaceId()));

        if (workspace.getType() != Workspace.WorkspaceType.DESK) {
            throw new ConflictException("Subscriptions can only be created for DESK resources. MEETING_ROOM is hourly only.");
        }

        LocalDate startDate = request.startDate();
        LocalDate endDate = startDate.plusMonths(SUBSCRIPTION_DURATION_MONTHS).minusDays(1);

        List<Subscription> overlaps = subscriptionRepository.findOverlappingSubscriptionsInPeriod(
                workspace.getId(),
                startDate,
                endDate
                );
        if (!overlaps.isEmpty()) {
            throw new ConflictException("The desk is already held or active for the selected dates");
        }

        List<Booking> hasTargetBookings = bookingRepository.existsActiveBookingsInPeriod(workspace.getId(), startDate, endDate);
        if (!hasTargetBookings.isEmpty()) {
            throw new ConflictException("Cannot create subscription: this desk already has standard hourly/daily bookings within this period.");
        }

        BigDecimal subscriptionPrice = tariffRepository
                .findByWorkspaceTypeAndBookingType(Workspace.WorkspaceType.DESK, Tariff.BookingType.SUBSCRIPTION)
                .map(Tariff::getPrice)
                .orElse(MONTHLY_SUBSCRIPTION_PRICE);
        Payment pendingPayment = Payment.builder()
                .status(Payment.PaymentStatus.UNPAID)
                .amount(subscriptionPrice)
                .build();

        Subscription subscription = subscriptionMapper.toEntity(request);

        subscription.setUser(user);
        subscription.setWorkspace(workspace);
        subscription.setEndDate(endDate);
        subscription.setStatus(Subscription.SubscriptionStatus.PENDING_PAYMENT);
        subscription.setPayment(pendingPayment);
        pendingPayment.setSubscription(subscription);

        return subscriptionRepository.saveAndFlush(subscription);
    }

    @Transactional(readOnly = true)
    public List<Subscription> getAllSubscriptions() {
        return subscriptionRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<Subscription> getUserSubscriptions(Long userId) {
        return subscriptionRepository.getUserSubscriptions(userId);
    }

    @Transactional
    public Subscription confirmPayment(Long id, Payment.PaymentMethod paymentMethod) {
        Subscription subscription = subscriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found with id: " + id));

        if (subscription.getStatus() != Subscription.SubscriptionStatus.PENDING_PAYMENT) {
            throw new ConflictException("Subscription cannot be paid from its current state: " + subscription.getStatus());
        }

        subscription.setStatus(Subscription.SubscriptionStatus.ACTIVE);
        subscription.getPayment().setStatus(Payment.PaymentStatus.PAID);
        subscription.getPayment().setPaymentMethod(paymentMethod != null ? paymentMethod : Payment.PaymentMethod.CASH);
        subscription.getPayment().setPaidAt(LocalDateTime.now(KYIV_ZONE));

        return subscriptionRepository.save(subscription);
    }

    @Transactional
    public Subscription cancelUserSubscription(Long id, Long userId) {
        Subscription subscription = subscriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found with id: " + id));

        if (!subscription.getUser().getId().equals(userId)) {
            throw new ForbiddenException("You can only cancel your own subscriptions");
        }

        if (subscription.getStatus() == Subscription.SubscriptionStatus.ACTIVE) {
            LocalDateTime nowInKyiv = LocalDateTime.now(KYIV_ZONE);
            LocalDateTime subscriptionStart = subscription.getStartDate().atTime(HubSchedule.OPEN_TIME);
            if (nowInKyiv.plusHours(24).isAfter(subscriptionStart)) {
                throw new BadRequestException("Active subscriptions can only be cancelled by client at least 24 hours before the start time");
            }
        }
        return performCancellation(subscription);
    }

    @Transactional
    public Subscription cancelSubscription(Long id) {
        Subscription subscription = subscriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found with id: " + id));
        return performCancellation(subscription);
    }

    private Subscription performCancellation(Subscription subscription) {
        if (subscription.getStatus() == Subscription.SubscriptionStatus.CANCELLED) {
            throw new BadRequestException("Subscription is already cancelled");
        }

        if (subscription.getStatus() == Subscription.SubscriptionStatus.EXPIRED) {
            throw new BadRequestException("Cannot cancel an expired subscription");
        }

        LocalDate today = LocalDate.now(KYIV_ZONE);
        if (today.isAfter(subscription.getEndDate())) {
            throw new BadRequestException("Cannot cancel a subscription that has already ended");
        }

        subscription.setStatus(Subscription.SubscriptionStatus.CANCELLED);
        if (subscription.getPayment() != null && subscription.getPayment().getStatus() == Payment.PaymentStatus.PAID) {
            subscription.getPayment().setStatus(Payment.PaymentStatus.REFUND_PENDING);
        }
        return subscriptionRepository.save(subscription);
    }

    @Transactional
    public SubscriptionResponse extendSubscription(Long id, int days) {
        Subscription subscription = subscriptionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found with id: " + id));

        if (subscription.getStatus() != Subscription.SubscriptionStatus.ACTIVE) {
            throw new ConflictException("Only ACTIVE subscriptions can be extended");
        }

        if (days <= 0) {
            throw new ConflictException("Extension days must be greater than zero");
        }

        LocalDate checkStartDate = subscription.getEndDate().plusDays(1);
        LocalDate newEndDate = subscription.getEndDate().plusDays(days);

        List<Subscription> overlaps = subscriptionRepository
                .findOverlappingSubscriptionsInPeriod(
                        subscription.getWorkspace().getId(),
                        checkStartDate,
                        newEndDate
                );
        if (!overlaps.isEmpty()) {
            throw new ConflictException("Cannot extend subscription: the extension period conflicts with another client's upcoming subscription");
        }

        List<Booking> targetBookings = bookingRepository.existsActiveBookingsInPeriod(
                subscription.getWorkspace().getId(),
                checkStartDate,
                newEndDate
        );
        if (!targetBookings.isEmpty()) {
            throw new ConflictException("Cannot extend subscription: this desk already has standard hourly/daily bookings within the extension period.");
        }
        subscription.setEndDate(newEndDate);
        Subscription saved = subscriptionRepository.save(subscription);

        return subscriptionMapper.toDto(saved);
    }

    @EventListener
    public void onPaymentCompleted(PaymentCompletedEvent event) {
        if (event.subscriptionId() == null) {
            return;
        }

        subscriptionRepository.findById(event.subscriptionId()).ifPresent(sub -> {
            if (sub.getStatus() == Subscription.SubscriptionStatus.CANCELLED) {
                log.error("CRITICAL: Payment {} succeeded for already CANCELLED subscription {}. Manual refund required!",
                        event.paymentId(), sub.getId());
            } else {
                sub.setStatus(Subscription.SubscriptionStatus.ACTIVE);
                subscriptionRepository.save(sub);
            }
        });
    }
}
