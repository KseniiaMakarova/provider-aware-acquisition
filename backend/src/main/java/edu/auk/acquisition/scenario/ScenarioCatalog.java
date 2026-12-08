package edu.auk.acquisition.scenario;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.scenario.ScenarioExceptions.InvalidScenarioException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioNotFoundException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioProtectedException;

/**
 * The catalog of provider scenarios: presets shipped with the application and custom scenarios
 * created by users, all stored in the database.
 *
 * <p>Stored scenarios never change. "Editing" means creating a new custom scenario (for example a
 * copy with other values). Deleting a custom scenario archives it: it can no longer be selected,
 * but it can still be read by its ID, and sessions keep their own snapshot of it. Presets and the
 * default scenario cannot be archived.
 */
public class ScenarioCatalog {

	/** Seed of every preset, used for custom scenarios that give none. */
	public static final long DEFAULT_SEED = 42;

	public static final int MAX_DISPLAY_NAME = 100;

	public static final int MAX_DESCRIPTION = 1000;

	static final String CUSTOM_PREFIX = "custom-";

	private static final SecureRandom RANDOM = new SecureRandom();

	private final ScenarioRepository repository;
	private final String defaultId;
	private final FeatureConfiguration config;
	private final Clock clock;

	public ScenarioCatalog(ScenarioRepository repository, String defaultId, FeatureConfiguration config, Clock clock) {
		this.repository = repository;
		this.defaultId = defaultId;
		this.config = config;
		this.clock = clock;
	}

	/**
	 * Checks that the default scenario exists and can be selected.
	 *
	 * @throws ScenarioException if it does not
	 */
	public ProviderScenario verifyDefault() {
		return defaultScenario();
	}

	public String defaultId() {
		return defaultId;
	}

	/** @throws ScenarioException if the default scenario is not in the catalog */
	public ProviderScenario defaultScenario() {
		return find(defaultId).orElseThrow(() -> new ScenarioException(
				"Default scenario " + defaultId + " is not a selectable scenario of the catalog " + selectableIds()));
	}

	/** A scenario that can be selected for a new session or experiment. */
	public Optional<ProviderScenario> find(String id) {
		return repository.find(id).filter(CatalogScenario::selectable).map(CatalogScenario::scenario);
	}

	/** A catalog entry by ID, archived ones included (for provenance). */
	public Optional<CatalogScenario> entry(String id) {
		return repository.find(id);
	}

	/** Selectable scenarios: the default first, then the other presets by ID, then custom ones by creation time. */
	public List<CatalogScenario> selectable() {
		return repository.findAll()
			.stream()
			.filter(CatalogScenario::selectable)
			.sorted(Comparator.comparing((CatalogScenario s) -> !s.id().equals(defaultId))
				.thenComparing(CatalogScenario::kind)
				.thenComparing(s -> s.kind() == ScenarioKind.PRESET ? s.id() : "")
				.thenComparing(CatalogScenario::createdAt)
				.thenComparing(CatalogScenario::id))
			.toList();
	}

	/** The scenarios of {@link #selectable()}. */
	public List<ProviderScenario> all() {
		return selectable().stream().map(CatalogScenario::scenario).toList();
	}

	public List<String> selectableIds() {
		return selectable().stream().map(CatalogScenario::id).toList();
	}

	/**
	 * The scenario a stored session runs with: its own snapshot, or, for sessions stored before
	 * snapshots were kept, the catalog scenario with the same ID (archived or not).
	 */
	public ProviderScenario forSession(String version, ProviderScenario snapshot) {
		if (snapshot != null) {
			return snapshot;
		}
		return repository.find(version)
			.map(CatalogScenario::scenario)
			.orElseThrow(() -> new ScenarioException(
					"Session scenario " + version + " has no snapshot and is not in the catalog"));
	}

	/**
	 * Creates a custom scenario with a generated ID.
	 *
	 * @throws InvalidScenarioException with every problem found
	 */
	public CatalogScenario create(NewScenario request) {
		List<String> problems = new ArrayList<>();
		String name = request.displayName() == null ? "" : request.displayName().strip();
		if (name.isEmpty()) {
			problems.add("displayName: is required");
		}
		else if (name.length() > MAX_DISPLAY_NAME) {
			problems.add("displayName: at most " + MAX_DISPLAY_NAME + " characters");
		}
		String description = request.description() == null || request.description().isBlank() ? null
				: request.description().strip();
		if (description != null && description.length() > MAX_DESCRIPTION) {
			problems.add("description: at most " + MAX_DESCRIPTION + " characters");
		}
		problems.addAll(ScenarioInput.problems(request.providers(), config));
		if (!problems.isEmpty()) {
			throw new InvalidScenarioException(problems);
		}
		long seed = request.seed() == null ? DEFAULT_SEED : request.seed();
		String id = newId();
		CatalogScenario scenario = new CatalogScenario(
				new ProviderScenario(id, description, seed, ScenarioInput.toSettings(request.providers())), name,
				ScenarioKind.CUSTOM, clock.instant(), null);
		repository.insert(scenario);
		return repository.find(id).orElseThrow();
	}

	/**
	 * Removes a custom scenario from selection. Archiving an archived scenario does nothing.
	 *
	 * @throws ScenarioNotFoundException  if there is no such scenario
	 * @throws ScenarioProtectedException for presets and the default scenario
	 */
	public void archive(String id) {
		CatalogScenario scenario = repository.find(id).orElseThrow(() -> new ScenarioNotFoundException(id));
		if (scenario.kind() == ScenarioKind.PRESET) {
			throw new ScenarioProtectedException("Scenario " + id + " is a preset and cannot be deleted");
		}
		if (id.equals(defaultId)) {
			throw new ScenarioProtectedException("Scenario " + id + " is the default scenario and cannot be deleted");
		}
		if (scenario.selectable()) {
			repository.archive(id, clock.instant());
		}
	}

	private String newId() {
		for (int attempt = 0; attempt < 10; attempt++) {
			byte[] bytes = new byte[4];
			RANDOM.nextBytes(bytes);
			String id = CUSTOM_PREFIX + HexFormat.of().formatHex(bytes);
			if (repository.find(id).isEmpty()) {
				return id;
			}
		}
		throw new IllegalStateException("Could not generate a free scenario ID");
	}

}
