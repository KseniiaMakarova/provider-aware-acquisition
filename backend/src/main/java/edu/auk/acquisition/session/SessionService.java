package edu.auk.acquisition.session;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.stereotype.Service;

import edu.auk.acquisition.dataset.RecordNotAvailableException;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.prediction.Prediction;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.provider.ProviderMetadata;
import edu.auk.acquisition.provider.ProviderRegistry;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.session.SessionExceptions.SessionNotFoundException;
import edu.auk.acquisition.session.SessionExceptions.UnknownRecordException;
import edu.auk.acquisition.session.SessionExceptions.UnsupportedScenarioException;

/** Creates acquisition sessions and reads their history. */
@Service
public class SessionService {

	private static final Logger log = LoggerFactory.getLogger(SessionService.class);

	private final InitialInformationLoader initialLoader;

	private final PredictionClient predictionClient;

	private final SessionRepository repository;

	private final ProviderRegistry providers;

	private final ScenarioCatalog scenarios;

	private final PolicyCatalog policies;

	private final FeatureConfiguration config;

	private final Clock clock;

	private final boolean logSessions;

	@Autowired
	public SessionService(InitialInformationLoader initialLoader, PredictionClient predictionClient,
			SessionRepository repository, ProviderRegistry providers, ScenarioCatalog scenarios, PolicyCatalog policies,
			FeatureConfiguration config, Clock clock) {
		this(initialLoader, predictionClient, repository, providers, scenarios, policies, config, clock, true);
	}

	/** @param logSessions whether new sessions are logged at INFO level (batch experiments: DEBUG) */
	public SessionService(InitialInformationLoader initialLoader, PredictionClient predictionClient,
			SessionRepository repository, ProviderRegistry providers, ScenarioCatalog scenarios, PolicyCatalog policies,
			FeatureConfiguration config, Clock clock, boolean logSessions) {
		this.logSessions = logSessions;
		this.initialLoader = initialLoader;
		this.predictionClient = predictionClient;
		this.repository = repository;
		this.providers = providers;
		this.scenarios = scenarios;
		this.policies = policies;
		this.config = config;
		this.clock = clock;
	}

	/**
	 * Starts a session from the initial information only and stores it with its initial
	 * prediction and a snapshot of its scenario. Nothing is stored if the record is unknown or no
	 * prediction can be obtained.
	 *
	 * @param policyId   a policy preset
	 * @param scenarioId scenario version, or {@code null} for the default scenario
	 * @throws edu.auk.acquisition.policy.PolicyExceptions.UnknownPolicyException if there is no such preset
	 * @throws UnsupportedScenarioException if the scenario is not configured
	 * @throws UnknownRecordException       if the record is not in the served split
	 * @throws edu.auk.acquisition.prediction.PredictionException if the ML service fails
	 */
	public SessionHistory create(String recordId, String policyId, String scenarioId) {
		return create(recordId, policyId, scenarioId, 0);
	}

	/**
	 * Creates a session whose simulated provider outcomes come from the given replicate. Interactive
	 * sessions use replicate 0; experiment runs use further replicates for repeated stochastic trials.
	 */
	public SessionHistory create(String recordId, String policyId, String scenarioId, int replicate) {
		return create(recordId, policies.configure(policyId, null, null), scenarioId, replicate);
	}

	/**
	 * Creates a session with a complete policy configuration (a preset, possibly with other
	 * parameters or a budget). The configuration is stored with the session.
	 */
	public SessionHistory create(String recordId, PolicyConfiguration policy, String scenarioId, int replicate) {
		ProviderScenario scenario = scenarioId == null ? scenarios.defaultScenario()
				: scenarios.find(scenarioId)
					.orElseThrow(() -> new UnsupportedScenarioException(scenarioId,
							scenarios.all().stream().map(ProviderScenario::version).toList()));
		return create(recordId, policy, scenario, replicate);
	}

	/**
	 * Creates a session that runs with the given scenario snapshot, whether or not it is still
	 * selectable in the catalog (experiment runs keep the scenarios they were started with).
	 */
	public SessionHistory create(String recordId, PolicyConfiguration policy, ProviderScenario scenario,
			int replicate) {
		if (replicate < 0) {
			throw new IllegalArgumentException("replicate must be zero or positive");
		}
		long start = System.nanoTime();
		String policyId = policy.presetId() != null ? policy.presetId() : policy.family();
		ObservedFeatures observed;
		try {
			observed = initialLoader.load(recordId);
		}
		catch (RecordNotAvailableException e) {
			throw new UnknownRecordException(recordId, initialLoader.split());
		}
		// The ML call happens before any database write, so a failure leaves no partial session.
		Prediction prediction = predictionClient.predict(observed);
		Instant now = clock.instant();
		long executionMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
		AcquisitionSession session = new AcquisitionSession(UUID.randomUUID(), recordId, initialLoader.split(),
				initialLoader.accessMode(), policyId, scenario.version(), scenario, config.version(),
				prediction.modelVersion(), SessionStatus.ACTIVE, null, null, null, observed, BigDecimal.ZERO, 0, executionMs,
				now, now, replicate, policy);
		PredictionSnapshot initial = new PredictionSnapshot(0, prediction.probability(), observed.mask(),
				prediction.modelVersion(), prediction.featureConfigVersion(), now);
		repository.insertNew(session, initial);
		log.atLevel(logSessions ? Level.INFO : Level.DEBUG)
			.log("Created session {} for record {} with policy {} ({}) and scenario {}: initial probability {}",
				session.id(), recordId, policyId, policy.key(), scenario.version(), prediction.probability());
		return new SessionHistory(session, List.of(initial), List.of());
	}

	/** Sessions, newest first. */
	public List<SessionSummary> list(SessionSummary.Filter filter, int offset, int limit) {
		return repository.list(filter, offset, limit);
	}

	public int count(SessionSummary.Filter filter) {
		return repository.count(filter);
	}

	/** @throws SessionNotFoundException if no such session exists */
	public SessionHistory get(UUID sessionId) {
		return repository.find(sessionId).orElseThrow(() -> new SessionNotFoundException(sessionId));
	}

	/** The complete policy configuration the session runs with. */
	public PolicyConfiguration policyOf(SessionHistory history) {
		return policies.forSession(history.session().policyId(), history.session().policyConfig());
	}

	/** The scenario the session runs with. */
	public ProviderScenario scenarioOf(SessionHistory history) {
		return scenarios.forSession(history.session().scenarioVersion(), history.session().scenario());
	}

	/** All providers with their characteristics in the session's scenario. */
	public List<ProviderMetadata> providersOf(SessionHistory history) {
		return providers.metadata(scenarioOf(history));
	}

	/** Providers that are still feasible for the session: available and not yet attempted. */
	public List<String> remainingProviders(SessionHistory history) {
		if (history.session().status() != SessionStatus.ACTIVE) {
			return List.of();
		}
		return providers.feasibleProviders(scenarioOf(history), history.attemptedProviders())
			.stream()
			.map(ProviderMetadata::id)
			.toList();
	}

}
