package edu.auk.acquisition.policy;

import static edu.auk.acquisition.policy.PolicyContexts.neutral;
import static edu.auk.acquisition.policy.PolicyContexts.provider;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import edu.auk.acquisition.provider.ProviderMetadata;
import edu.auk.acquisition.scenario.ProviderSettings;

class BudgetTest {

	static final ProviderMetadata REPAYMENT = neutral("REPAYMENT_HISTORY");

	@Test
	void noLimitsAllowEverything() {
		assertThat(Budget.NONE.unlimited()).isTrue();
		assertThat(Budget.NONE.allows(REPAYMENT, 1000, new BigDecimal("1e9"), Long.MAX_VALUE / 2)).isTrue();
		assertThat(Budget.orNone(null)).isEqualTo(Budget.NONE);
	}

	@Test
	void attemptsCountEveryCallIncludingFailedOnes() {
		Budget one = new Budget(1, null, null);
		assertThat(one.allows(REPAYMENT, 0, BigDecimal.ZERO, 0)).isTrue();
		assertThat(one.allows(REPAYMENT, 1, BigDecimal.ZERO, 0)).isFalse();
		assertThat(new Budget(0, null, null).allows(REPAYMENT, 0, BigDecimal.ZERO, 0)).isFalse();
	}

	@Test
	void costMayReachButNotExceedTheLimit() {
		Budget two = new Budget(null, new BigDecimal("2.0"), null);
		assertThat(two.allows(REPAYMENT, 0, new BigDecimal("1"), 0)).isTrue(); // 1 + 1 = 2
		assertThat(two.allows(REPAYMENT, 0, new BigDecimal("1.5"), 0)).isFalse();
		ProviderMetadata expensive = provider("REPAYMENT_HISTORY", 10, 200, true, 0);
		assertThat(two.allows(expensive, 0, BigDecimal.ZERO, 0)).isFalse();
	}

	@Test
	void timeUsesTheLongestChargeableDurationOfACall() {
		// 600-1400 ms with a 1000 ms timeout: at most 1000 ms can be charged.
		ProviderMetadata slow = provider("REPAYMENT_HISTORY",
				new ProviderSettings(BigDecimal.ONE, 600, true, 0.1, 1000L, 800));
		assertThat(Budget.worstCaseChargedMs(slow)).isEqualTo(1000);
		ProviderMetadata jitter = provider("PAYMENT_HISTORY", new ProviderSettings(BigDecimal.ONE, 300, true, 0, null, 400));
		assertThat(Budget.worstCaseChargedMs(jitter)).isEqualTo(700);
		Budget second = new Budget(null, null, 1000L);
		assertThat(second.allows(slow, 0, BigDecimal.ZERO, 0)).isTrue();
		assertThat(second.allows(slow, 0, BigDecimal.ZERO, 1)).isFalse();
		assertThat(second.allows(jitter, 0, BigDecimal.ZERO, 300)).isTrue();
		assertThat(second.allows(jitter, 0, BigDecimal.ZERO, 301)).isFalse();
	}

	@Test
	void invalidLimitsAreReported() {
		assertThat(new Budget(-1, new BigDecimal("-2"), -3L).problems()).hasSize(3);
		assertThat(new Budget(2, BigDecimal.TEN, 5000L).problems()).isEmpty();
		assertThat(new Budget(null, new BigDecimal("3"), null).maxCost()).isEqualTo(new BigDecimal("3.0"));
	}

	@Test
	void stopWithProvidersLeftOutsideTheBudgetIsBudgetExhausted() {
		var context = new AcquisitionContext(PolicyContexts.initial(PolicyContexts.neutralProviders(), null).observed(),
				0.3, PolicyContexts.neutralProviders(), List.of(), List.of(), BigDecimal.ZERO, 0, null,
				new Budget(0, null, null), PolicyContexts.neutralProviders(), 0);
		AcquisitionDecision.Stop stop = FeasibilityStop.of(context, action -> null);
		assertThat(stop.stopReason()).isEqualTo(StopReason.BUDGET_EXHAUSTED);
		assertThat(stop.reason()).contains("REPAYMENT_HISTORY");
	}

}
