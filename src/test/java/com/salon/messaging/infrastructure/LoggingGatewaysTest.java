package com.salon.messaging.infrastructure;

import java.util.Map;

import com.salon.messaging.EmailMessage;
import com.salon.messaging.PushMessage;
import com.salon.messaging.PushResult;
import com.salon.messaging.SmsMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The placeholders log masked destinations only (ADR-0014 consequences, KVKK). Codes stay in the
 * text, because local development reads them from the log.
 */
@ExtendWith(OutputCaptureExtension.class)
class LoggingGatewaysTest {

	private final LoggingGateways gateways = new LoggingGateways();

	@Test
	void smsPlaceholderMasksThePhoneNumber(CapturedOutput output) {
		gateways.loggingSmsGateway().send(new SmsMessage("+905321234567", "Kodunuz: 123456"));

		assertThat(output.getAll()).contains("+90532*****67", "123456").doesNotContain("+905321234567");
	}

	@Test
	void emailPlaceholderMasksTheAddress(CapturedOutput output) {
		gateways.loggingEmailGateway().send(new EmailMessage("ayse.yilmaz@example.com", "Kod", "Kodunuz: 654321"));

		assertThat(output.getAll()).contains("a***@example.com", "654321").doesNotContain("ayse.yilmaz@example.com");
	}

	@Test
	void pushPlaceholderMasksTheTokenAndReportsSubmission(CapturedOutput output) {
		PushResult result = gateways.loggingPushGateway()
			.send(new PushMessage("delivery-1", "com.salon.customer", "ANDROID", "fcm-token-abcdefghijklmnop",
					"Randevunuz onaylandı", "Gövde", Map.of()));

		assertThat(result).isEqualTo(new PushResult.Submitted("placeholder-delivery-1"));
		assertThat(output.getAll()).contains("fcm-to***", "Randevunuz onaylandı")
			.doesNotContain("fcm-token-abcdefghijklmnop");
	}

}
