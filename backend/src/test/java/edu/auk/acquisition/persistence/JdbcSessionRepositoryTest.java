package edu.auk.acquisition.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestScenarios;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.feature.InvalidObservationException;
import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.session.AcquisitionSession;
import edu.auk.acquisition.session.AcquisitionStep;
import edu.auk.acquisition.session.PredictionSnapshot;
import edu.auk.acquisition.session.SessionExceptions.ClaimLostException;
import edu.auk.acquisition.session.SessionHistory;
import edu.auk.acquisition.session.SessionStatus;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
class JdbcSessionRepositoryTest {

	static final FeatureConfiguration config = SharedFeatureConfig.CONFIG;

	static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

	@Autowired
	JdbcSessionRepository repository;

	@Autowired
	JdbcTemplate jdbc;

	/** A scenario with every kind of setting, so the stored snapshot can be compared field by field. */
	static final ProviderScenario SCENARIO = TestScenarios.neutral("default-v1",
			Map.of("PAYMENT_HISTORY", new ProviderSettings(new BigDecimal("2.5"), 300, true, 0.25, 600L, 400)));

	static AcquisitionSession session(Map<String, Double> values) {
		return new AcquisitionSession(UUID.randomUUID(), "101", "validation", "DEVELOPMENT", "FIXED_ORDER", "default-v1",
				SCENARIO, config.version(), "mask-hgb-test", SessionStatus.ACTIVE, null, null, null,
				ObservedFeatures.of(values, config), BigDecimal.ZERO, 0, 4, NOW, NOW);
	}

	static Map<String, Double> initialValues() {
		Map<String, Double> values = new LinkedHashMap<>();
		values.put("LIMIT_BAL", 50000.0);
		values.put("BILL_AMT1", 0.0);
		values.put("PAY_AMT1", 2000.0);
		return values;
	}

	@Test
	void sessionAndInitialPredictionRoundTrip() {
		AcquisitionSession session = session(initialValues());
		PredictionSnapshot initial = new PredictionSnapshot(0, 0.2564467723419965, config.initialFeatures(),
				"mask-hgb-test", config.version(), NOW);

		repository.insertNew(session, initial);
		SessionHistory loaded = repository.find(session.id()).orElseThrow();

		// NUMERIC(14,4) returns 0.0000 for 0, so decimals are compared by value.
		assertThat(loaded.session()).usingRecursiveComparison()
			.withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
			.isEqualTo(session);
		assertThat(loaded.session().observed().values()).containsEntry("BILL_AMT1", 0.0);
		assertThat(loaded.predictions()).containsExactly(initial);
		assertThat(loaded.steps()).isEmpty();
	}

	@Test
	void storedValuesAreExactlyTheObservedFeatures() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session,
				new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test", config.version(), NOW));

		String stored = jdbc.queryForObject("SELECT observed_features::text FROM acquisition_session WHERE id = ?",
				String.class, session.id());
		assertThat(stored).contains("LIMIT_BAL", "BILL_AMT1", "PAY_AMT1");
		config.providers().forEach(p -> p.features().forEach(f -> assertThat(stored).doesNotContain(f)));
		assertThat(jdbc.queryForObject("SELECT acquired_providers::text FROM acquisition_session WHERE id = ?",
				String.class, session.id())).isEqualTo("[]");
	}

	@Test
	void unknownSessionIsEmpty() {
		assertThat(repository.find(UUID.randomUUID())).isEmpty();
	}

	@Test
	void corruptedStoredStateIsNotReturnedAsAValidSession() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session,
				new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test", config.version(), NOW));
		jdbc.update("UPDATE acquisition_session SET observed_features = observed_features || '{\"PAY_2\": 0}'::jsonb "
				+ "WHERE id = ?", session.id());

		assertThatThrownBy(() -> repository.find(session.id())).isInstanceOf(InvalidObservationException.class)
			.hasMessageContaining("Partial group");
	}

	@Test
	void acquiredProvidersMustMatchObservedFeatures() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session,
				new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test", config.version(), NOW));
		jdbc.update("UPDATE acquisition_session SET acquired_providers = '[\"BILLING_HISTORY\"]'::jsonb WHERE id = ?",
				session.id());

		assertThatThrownBy(() -> repository.find(session.id())).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("do not match");
	}

	// --- Claim used by /advance (R9) ---

	AcquisitionSession storedSession() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session,
				new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test", config.version(), NOW));
		return session;
	}

	@Test
	void onlyOneClaimCanBeHeldAtATime() {
		UUID id = storedSession().id();
		Instant now = Instant.now();

		assertThat(repository.claim(id, UUID.randomUUID(), now, now.minusSeconds(30))).isTrue();
		assertThat(repository.claim(id, UUID.randomUUID(), now, now.minusSeconds(30))).isFalse();
	}

	@Test
	void releasedClaimCanBeTakenAgainButOnlyByItsOwnerToRelease() {
		UUID id = storedSession().id();
		Instant now = Instant.now();
		UUID owner = UUID.randomUUID();
		repository.claim(id, owner, now, now.minusSeconds(30));

		repository.release(id, UUID.randomUUID());
		assertThat(repository.claim(id, UUID.randomUUID(), now, now.minusSeconds(30))).isFalse();

		repository.release(id, owner);
		assertThat(repository.claim(id, UUID.randomUUID(), now, now.minusSeconds(30))).isTrue();
	}

	@Test
	void staleClaimCanBeTakenOver() {
		UUID id = storedSession().id();
		Instant longAgo = Instant.now().minusSeconds(3600);
		repository.claim(id, UUID.randomUUID(), longAgo, longAgo.minusSeconds(30));

		Instant now = Instant.now();
		assertThat(repository.claim(id, UUID.randomUUID(), now, now.minusSeconds(30))).isTrue();
	}

	@Test
	void finishedSessionCannotBeClaimed() {
		AcquisitionSession session = storedSession();
		Instant now = Instant.now();
		UUID token = UUID.randomUUID();
		repository.claim(session.id(), token, now, now.minusSeconds(30));
		repository.saveAdvance(token, completed(session), null, null);

		assertThat(repository.claim(session.id(), UUID.randomUUID(), now, now.minusSeconds(30))).isFalse();
	}

	@Test
	void saveWithALostClaimStoresNothing() {
		AcquisitionSession session = storedSession();
		Instant now = Instant.now();
		UUID lost = UUID.randomUUID();
		repository.claim(session.id(), lost, now.minusSeconds(3600), now.minusSeconds(7200));
		repository.claim(session.id(), UUID.randomUUID(), now, now.minusSeconds(30)); // takes over the stale claim

		AcquisitionStep step = new AcquisitionStep(1, "BILLING_HISTORY", "test", "FAILED", "FAILURE", "down", null,
				BigDecimal.ONE, BigDecimal.ZERO, 200, 1, null, null, NOW);
		assertThatThrownBy(() -> repository.saveAdvance(lost, session, step, null))
			.isInstanceOf(ClaimLostException.class);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM acquisition_step WHERE session_id = ?", Integer.class,
				session.id())).isZero();
	}

	static AcquisitionSession completed(AcquisitionSession s) {
		return new AcquisitionSession(s.id(), s.recordId(), s.datasetSplit(), s.accessMode(), s.policyId(),
				s.scenarioVersion(), s.scenario(), s.featureConfigVersion(), s.modelVersion(), SessionStatus.COMPLETED,
				"NO_FEASIBLE_PROVIDERS", "No available provider left", null, s.observed(), s.totalCost(),
				s.accumulatedSimulatedMs(), s.executionMs(), s.createdAt(), s.updatedAt());
	}

	@Test
	void timedOutStepKeepsItsFailureType() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session, new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test",
				config.version(), NOW));
		UUID token = UUID.randomUUID();
		repository.claim(session.id(), token, NOW, NOW.minusSeconds(30));
		AcquisitionStep step = new AcquisitionStep(1, "PAYMENT_HISTORY", "test", "FAILED", "TIMEOUT",
				"Simulated timeout: no response within 600 ms", null, new BigDecimal("2.5"), BigDecimal.ZERO, 600, 1, null,
				null, NOW);

		repository.saveAdvance(token, session, step, null);

		AcquisitionStep loaded = repository.find(session.id()).orElseThrow().steps().getFirst();
		assertThat(loaded.failureType()).isEqualTo("TIMEOUT");
		assertThat(loaded.simulatedLatencyMs()).isEqualTo(600);
		assertThat(repository.find(session.id()).orElseThrow().session().scenario().settings("PAYMENT_HISTORY").timeoutMs())
			.isEqualTo(600L);
	}

	@Test
	void replicateAndProviderExecutionTimeRoundTrip() {
		AcquisitionSession base = session(initialValues());
		AcquisitionSession session = new AcquisitionSession(base.id(), base.recordId(), base.datasetSplit(),
				base.accessMode(), base.policyId(), base.scenarioVersion(), base.scenario(), base.featureConfigVersion(),
				base.modelVersion(), base.status(), null, null, null, base.observed(), base.totalCost(), 0, 4, NOW, NOW, 3,
				null);
		repository.insertNew(session, new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test",
				config.version(), NOW));
		UUID token = UUID.randomUUID();
		repository.claim(session.id(), token, NOW, NOW.minusSeconds(30));
		AcquisitionStep step = new AcquisitionStep(1, "BILLING_HISTORY", "test", "FAILED", "FAILURE", "down", null,
				BigDecimal.ONE, BigDecimal.ZERO, 200, 1, null, null, NOW, 1234L);
		repository.saveAdvance(token, session, step, null);

		SessionHistory loaded = repository.find(session.id()).orElseThrow();
		assertThat(loaded.session().replicate()).isEqualTo(3);
		assertThat(loaded.steps().getFirst().providerExecutionMicros()).isEqualTo(1234L);
	}

	@Test
	void sessionsAndStepsWithoutTheNewValuesReadAsReplicateZeroAndUnknownTime() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session, new PredictionSnapshot(0, 0.3, config.initialFeatures(), "mask-hgb-test",
				config.version(), NOW));
		UUID token = UUID.randomUUID();
		repository.claim(session.id(), token, NOW, NOW.minusSeconds(30));
		repository.saveAdvance(token, session, new AcquisitionStep(1, "BILLING_HISTORY", "test", "FAILED", "FAILURE",
				"down", null, BigDecimal.ONE, BigDecimal.ZERO, 200, 1, null, null, NOW), null);
		// Rows written before V5 have the column defaults.
		jdbc.update("UPDATE acquisition_step SET provider_execution_us = NULL WHERE session_id = ?", session.id());

		SessionHistory loaded = repository.find(session.id()).orElseThrow();
		assertThat(loaded.session().replicate()).isZero();
		assertThat(loaded.steps().getFirst().providerExecutionMicros()).isNull();
		assertThatThrownBy(() -> jdbc.update("UPDATE acquisition_session SET replicate = -1 WHERE id = ?", session.id()))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void masksComeBackInCanonicalOrder() {
		AcquisitionSession session = session(initialValues());
		repository.insertNew(session, new PredictionSnapshot(0, 0.3, List.of("PAY_AMT1", "LIMIT_BAL", "BILL_AMT1"),
				"mask-hgb-test", config.version(), NOW));

		assertThat(repository.find(session.id()).orElseThrow().latestPrediction().observedMask())
			.isEqualTo(config.initialFeatures());
	}

}
