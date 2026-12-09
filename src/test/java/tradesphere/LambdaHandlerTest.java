package tradesphere;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class LambdaHandlerTest {
    @Test
    void recognizesEventBridgeScheduledInvocations() {
        assertTrue(LambdaHandler.isScheduledEvent(Map.of(
                "source", "aws.events",
                "detail-type", "Scheduled Event")));
        assertFalse(LambdaHandler.isScheduledEvent(Map.of(
                "requestContext", Map.of("http", Map.of("method", "GET")))));
    }
}
