package team.project.TviyHub.payment;

import com.stripe.StripeClient;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StripeGateway {

    private final StripeClient stripeClient;

    @Value("${stripe.webhook.secret}")
    private String stripeWebhookSecret;

    public Session createCheckoutSession(SessionCreateParams params, String idempotencyKey) {
        try {
            RequestOptions options = RequestOptions.builder()
                    .setIdempotencyKey(idempotencyKey)
                    .build();
            return stripeClient.checkout().sessions().create(params, options);
        } catch (StripeException e) {
            throw new RuntimeException("Unable to create Stripe payment session", e);
        }
    }

    public Session retrieveSession(String sessionId) {
        try {
            return stripeClient.checkout().sessions().retrieve(sessionId);
        } catch (StripeException e) {
            throw new RuntimeException("Error verifying Stripe session status", e);
        }
    }

    public Event parseWebhookEvent(String payload, String sigHeader) {
        try {
            return Webhook.constructEvent(payload, sigHeader, stripeWebhookSecret);
        } catch (SignatureVerificationException e) {
            throw new IllegalArgumentException("Invalid Stripe signature", e);
        }
    }
}
