package team.project.TviyHub.payment.dto;

public record PaymentCompletedEvent(
        Long paymentId,
        Long bookingId,
        Long subscriptionId
) {}
