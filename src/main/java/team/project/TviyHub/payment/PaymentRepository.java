package team.project.TviyHub.payment;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    @Override
    @EntityGraph(attributePaths = {
            "booking",
            "booking.user",
            "booking.workspace",
            "subscription",
            "subscription.user",
            "subscription.workspace"
    })
    List<Payment> findAll();

    Optional<Payment> findByExternalTransactionId(String externalTransactionId);

    List<Payment> findAllByExternalTransactionId(String externalTransactionId);
}
