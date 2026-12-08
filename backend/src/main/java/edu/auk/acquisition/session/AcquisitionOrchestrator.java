package edu.auk.acquisition.session;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.SplittableRandom;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.stereotype.Service;

import edu.auk.acquisition.config.AcquisitionProperties;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.policy.AcquisitionContext;
import edu.auk.acquisition.policy.AcquisitionDecision;
import edu.auk.acquisition.policy.AcquisitionPolicy;
import edu.auk.acquisition.policy.Budget;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.prediction.Prediction;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.prediction.ValueEstimate;
import edu.auk.acquisition.provider.ProviderAttempt;
import edu.auk.acquisition.provider.ProviderContractException;
import edu.auk.acquisition.provider.ProviderExecutor;
import edu.auk.acquisition.provider.ProviderMetadata;
import edu.auk.acquisition.provider.ProviderRegistry;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.session.AdvanceResult.Outcome;
import edu.auk.acquisition.session.SessionExceptions.AdvanceInProgressException;
import edu.auk.acquisition.session.SessionExceptions.SessionNotActiveException;
import edu.auk.acquisition.session.SessionExceptions.SessionNotFoundException;

/**
 * Runs one acquisition decision per call (FR-6 to FR-12).
 *
 * <p>Only one advance can run per session: it first claims the session with a short atomic
 * update, then runs the policy, the provider call and the prediction with no database
 * transaction open, and finally saves the step, the prediction and the new session state in one
 * transaction that also releases the claim. If anything fails before saving, the claim is
 * released and the session is unchanged; a crashed request's claim expires after the lease.
 */
@Service
public class AcquisitionOrchestrator {

	private static final Logger log = LoggerFactory.getLogger(AcquisitionOrchestrator.class);

	private final SessionRepository repository;
	private final PolicyCatalog policies;
	private final ProviderRegistry providers;

	private final ScenarioCatalog scenarios;
	private final ProviderExecutor executor;
	private final PredictionClient predictionClient;
	private final FeatureConfiguration config;
	private final Clock clock;
	private final Duration lease;
	private final boolean logSteps;

	@Autowired
	public AcquisitionOrchestrator(SessionRepository repository, PolicyCatalog policies, ProviderRegistry providers,
			ScenarioCatalog scenarios, ProviderExecutor executor, PredictionClient predictionClient,
			FeatureConfiguration config, Clock clock, AcquisitionProperties properties) {
		this(repository, policies, providers, scenarios, executor, predictionClient, config, clock, properties, true);
	}

	/**
	 * @param logSteps whether every step and stop is logged at INFO level (interactive sessions);
	 *                 batch experiments log them at DEBUG level only
	 */
	public AcquisitionOrchestrator(SessionRepository repository, PolicyCatalog policies, ProviderRegistry providers,
			ScenarioCatalog scenarios, ProviderExecutor executor, PredictionClient predictionClient,
			FeatureConfiguration config, Clock clock, AcquisitionProperties properties, boolean logSteps) {
		this.logSteps = logSteps;
		this.repository = repository;
		this.policies = policies;
		this.providers = providers;
		this.scenarios = scenarios;
		this.executor = executor;
		this.predictionClient = predictionClient;
		this.config = config;
		this.clock = clock;
		this.lease = properties.advanceLease();
	}

	/**
	 * @throws SessionNotFoundException    if the session does not exist
	 * @throws SessionNotActiveException   if the session has already finished
	 * @throws AdvanceInProgressException  if another advance of the session is running
	 * @throws edu.auk.acquisition.prediction.PredictionException if no prediction can be made; nothing is saved
	 */
	public AdvanceResult advance(UUID sessionId) {
		long start = System.nanoTime();
		ensureActive(find(sessionId));

		UUID token = UUID.randomUUID();
		Instant now = clock.instant();
		if (!repository.claim(sessionId, token, now, now.minus(lease))) {
			ensureActive(find(sessionId));
			throw new AdvanceInProgressException(sessionId);
		}

		boolean saved = false;
		try {
			// Re-read under the claim so the decision uses the latest committed state.
			SessionHistory history = find(sessionId);
			AdvanceResult result = decideAndApply(history, token, start);
			saved = true;
			return result;
		}
		finally {
			if (!saved) {
				repository.release(sessionId, token);
			}
		}
	}

	private AdvanceResult decideAndApply(SessionHistory history, UUID token, long start) {
		AcquisitionSession session = history.session();
		PolicyConfiguration configuration = policies.forSession(session.policyId(), session.policyConfig());
		AcquisitionPolicy policy = policies.policy(configuration);
		Budget budget = configuration.budget();
		List<String> attempted = history.attemptedProviders();
		ProviderScenario scenario = scenarios.forSession(session.scenarioVersion(), session.scenario());
		// The budget is enforced here, the same way for every policy: a provider that could exceed it
		// is not offered to the policy.
		List<ProviderMetadata> feasible = new ArrayList<>();
		List<ProviderMetadata> overBudget = new ArrayList<>();
		for (ProviderMetadata p : providers.feasibleProviders(scenario, attempted)) {
			boolean fits = budget.allows(p, history.steps().size(), session.totalCost(), session.accumulatedSimulatedMs());
			(fits ? feasible : overBudget).add(p);
		}
		// Value estimates are made from the observed state only, and only for policies that use them.
		ValueEstimate estimate = null;
		OptionalInt sampleSize = policy.valueSampleSize();
		if (sampleSize.isPresent() && !feasible.isEmpty()) {
			estimate = predictionClient.estimateValue(session.observed(),
					feasible.stream().map(ProviderMetadata::id).toList(), sampleSize.getAsInt());
		}
		AcquisitionContext context = new AcquisitionContext(session.observed(), history.latestPrediction().probability(),
				providers.metadata(scenario), feasible, attempted, session.totalCost(), session.accumulatedSimulatedMs(),
				estimate, budget, overBudget, randomSeed(session.recordId(), session.replicate()));

		AcquisitionDecision decision = withBudget(policy.selectNext(context), budget);
		return switch (decision) {
			case AcquisitionDecision.Stop stop -> stop(history, token, stop, start);
			case AcquisitionDecision.Acquire acquire -> {
				if (feasible.stream().noneMatch(m -> m.id().equals(acquire.providerId()))) {
					throw new ProviderContractException(
							"Policy " + policy.id() + " selected infeasible provider " + acquire.providerId());
				}
				yield acquire(history, token, acquire, attempted, scenario, start);
			}
		};
	}

	/** Stores the session's budget with the decision details, so every decision shows its limits. */
	private static AcquisitionDecision withBudget(AcquisitionDecision decision, Budget budget) {
		if (budget.unlimited() || decision.details() == null) {
			return decision;
		}
		return switch (decision) {
			case AcquisitionDecision.Stop s -> new AcquisitionDecision.Stop(s.stopReason(), s.reason(),
					s.details().withBudget(budget));
			case AcquisitionDecision.Acquire a -> new AcquisitionDecision.Acquire(a.providerId(), a.reason(),
					a.details().withBudget(budget));
		};
	}

	/**
	 * Seed for policies that randomize: the same for a record and replicate under every policy and
	 * scenario, and drawn from a stream of its own (not the provider outcome streams).
	 */
	static long randomSeed(String recordId, int replicate) {
		return new SplittableRandom(recordId.hashCode() * 0x94D049BB133111EBL ^ (replicate + 1L) * 0xBF58476D1CE4E5B9L)
			.nextLong();
	}

	private AdvanceResult stop(SessionHistory history, UUID token, AcquisitionDecision.Stop stop, long start) {
		AcquisitionSession s = history.session();
		AcquisitionSession completed = new AcquisitionSession(s.id(), s.recordId(), s.datasetSplit(), s.accessMode(),
				s.policyId(), s.scenarioVersion(), s.scenario(), s.featureConfigVersion(), s.modelVersion(),
				SessionStatus.COMPLETED, stop.stopReason().name(), stop.reason(), stop.details(), s.observed(), s.totalCost(),
				s.accumulatedSimulatedMs(), s.executionMs() + elapsedMs(start), s.createdAt(), clock.instant(),
				s.replicate(), s.policyConfig());
		repository.saveAdvance(token, completed, null, null);
		log.atLevel(logSteps ? Level.INFO : Level.DEBUG)
			.log("Session {} stopped: {} ({})", s.id(), stop.stopReason(), stop.reason());
		return new AdvanceResult(Outcome.STOPPED, stop.reason(), stop.details(), null,
				new SessionHistory(completed, history.predictions(), history.steps()));
	}

	private AdvanceResult acquire(SessionHistory history, UUID token, AcquisitionDecision.Acquire acquire,
			List<String> attempted, ProviderScenario scenario, long start) {
		AcquisitionSession s = history.session();
		ProviderAttempt attempt = executor.execute(acquire.providerId(), s.recordId(), attempted, scenario,
				s.replicate());
		int stepNumber = history.steps().size() + 1;

		ObservedFeatures observed = s.observed();
		String modelVersion = s.modelVersion();
		PredictionSnapshot snapshot = null;
		if (attempt.succeeded()) {
			Map<String, Double> values = new LinkedHashMap<>(observed.values());
			values.putAll(attempt.values());
			observed = ObservedFeatures.of(values, config);
			Prediction prediction = predictionClient.predict(observed);
			modelVersion = prediction.modelVersion();
			snapshot = new PredictionSnapshot(history.predictions().size(), prediction.probability(), observed.mask(),
					prediction.modelVersion(), prediction.featureConfigVersion(), clock.instant());
		}

		long executionMs = elapsedMs(start);
		Instant now = clock.instant();
		AcquisitionStep step = new AcquisitionStep(stepNumber, attempt.providerId(), acquire.reason(),
				attempt.status().name(), attempt.failureType() == null ? null : attempt.failureType().name(),
				attempt.failureReason(), attempt.succeeded() ? attempt.values() : null,
				attempt.configuredCost(), attempt.chargedCost(), attempt.simulatedLatencyMs(), executionMs,
				snapshot == null ? null : snapshot.sequenceNumber(), acquire.details(), now,
				attempt.executionTime() == null ? null : attempt.executionTime().toNanos() / 1_000);
		AcquisitionSession updated = new AcquisitionSession(s.id(), s.recordId(), s.datasetSplit(), s.accessMode(),
				s.policyId(), s.scenarioVersion(), s.scenario(), s.featureConfigVersion(), modelVersion, SessionStatus.ACTIVE,
				null, null, null, observed, s.totalCost().add(attempt.chargedCost()),
				s.accumulatedSimulatedMs() + attempt.simulatedLatencyMs(), s.executionMs() + executionMs, s.createdAt(),
				now, s.replicate(), s.policyConfig());
		repository.saveAdvance(token, updated, step, snapshot);

		List<AcquisitionStep> steps = new ArrayList<>(history.steps());
		steps.add(step);
		List<PredictionSnapshot> predictions = new ArrayList<>(history.predictions());
		if (snapshot != null) {
			predictions.add(snapshot);
		}
		log.atLevel(logSteps ? Level.INFO : Level.DEBUG)
			.log("Session {} step {}: {} {} (charged {}, simulated {} ms)", s.id(), stepNumber, attempt.providerId(),
				attempt.status(), attempt.chargedCost(), attempt.simulatedLatencyMs());
		return new AdvanceResult(attempt.succeeded() ? Outcome.ACQUIRED : Outcome.PROVIDER_FAILED, acquire.reason(),
				acquire.details(), step,
				new SessionHistory(updated, predictions, steps));
	}

	private SessionHistory find(UUID sessionId) {
		return repository.find(sessionId).orElseThrow(() -> new SessionNotFoundException(sessionId));
	}

	private static void ensureActive(SessionHistory history) {
		AcquisitionSession s = history.session();
		if (s.status() != SessionStatus.ACTIVE) {
			throw new SessionNotActiveException(s.id(), s.status(), s.stopReason());
		}
	}

	private static long elapsedMs(long startNanos) {
		return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
	}

}
