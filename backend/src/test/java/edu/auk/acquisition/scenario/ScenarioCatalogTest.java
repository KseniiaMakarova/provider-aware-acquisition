package edu.auk.acquisition.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import edu.auk.acquisition.InMemoryScenarioRepository;
import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestScenarios;
import edu.auk.acquisition.scenario.ScenarioExceptions.InvalidScenarioException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioNotFoundException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioProtectedException;

class ScenarioCatalogTest {

	static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

	final InMemoryScenarioRepository repository = new InMemoryScenarioRepository();

	ScenarioCatalog catalog(String defaultId) {
		return new ScenarioCatalog(repository, defaultId, SharedFeatureConfig.CONFIG, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	void preset(String id) {
		repository.insert(new CatalogScenario(TestScenarios.neutral(id, Map.of()), id, ScenarioKind.PRESET,
				Instant.EPOCH, null));
	}

	static Map<String, ScenarioInput.Settings> validSettings() {
		Map<String, ScenarioInput.Settings> settings = new LinkedHashMap<>();
		settings.put("REPAYMENT_HISTORY",
				new ScenarioInput.Settings(new BigDecimal("2.5"), 300L, 400L, 600L, 0.25, true));
		settings.put("BILLING_HISTORY", new ScenarioInput.Settings(BigDecimal.ONE, 200L, null, null, 0.0, false));
		settings.put("PAYMENT_HISTORY", new ScenarioInput.Settings(BigDecimal.ZERO, 0L, 0L, null, 1.0, true));
		return settings;
	}

	@Test
	void selectableScenariosListTheDefaultFirstThenPresetsThenCustomOnes() {
		preset("b-v1");
		preset("a-v1");
		preset("default-v1");
		ScenarioCatalog catalog = catalog("default-v1");
		CatalogScenario custom = catalog.create(new NewScenario("Mine", null, null, validSettings()));

		assertThat(catalog.selectableIds()).containsExactly("default-v1", "a-v1", "b-v1", custom.id());
		assertThat(catalog.defaultScenario().version()).isEqualTo("default-v1");
		assertThat(catalog.verifyDefault().version()).isEqualTo("default-v1");
	}

	@Test
	void aMissingOrArchivedDefaultIsRejected() {
		preset("default-v1");
		assertThatThrownBy(() -> catalog("storm-v9").verifyDefault()).isInstanceOf(ScenarioException.class)
			.hasMessageContaining("storm-v9");
	}

	@Test
	void customScenariosGetAGeneratedIdTheDefaultSeedAndTheGivenSettings() {
		preset("default-v1");
		CatalogScenario created = catalog("default-v1")
			.create(new NewScenario("  Slow repayment  ", "  copy of neutral  ", null, validSettings()));

		assertThat(created.id()).matches("custom-[0-9a-f]{8}");
		assertThat(created.displayName()).isEqualTo("Slow repayment");
		assertThat(created.scenario().description()).isEqualTo("copy of neutral");
		assertThat(created.kind()).isEqualTo(ScenarioKind.CUSTOM);
		assertThat(created.createdAt()).isEqualTo(NOW);
		assertThat(created.scenario().seed()).isEqualTo(ScenarioCatalog.DEFAULT_SEED);
		ProviderSettings repayment = created.scenario().settings("REPAYMENT_HISTORY");
		assertThat(repayment).isEqualTo(new ProviderSettings(new BigDecimal("2.5"), 300, true, 0.25, 600L, 400));
		assertThat(created.scenario().settings("BILLING_HISTORY").latencyJitterMs()).isZero();
		assertThat(created.scenario().settings("BILLING_HISTORY").available()).isFalse();
		assertThat(catalog("default-v1").create(new NewScenario("Seeded", null, 7L, validSettings())).scenario().seed())
			.isEqualTo(7);
	}

	@Test
	void invalidScenariosListEveryProblem() {
		preset("default-v1");
		Map<String, ScenarioInput.Settings> settings = validSettings();
		settings.put("REPAYMENT_HISTORY", new ScenarioInput.Settings(new BigDecimal("-1"), -5L, 700_000L, 0L, 1.5, null));
		settings.remove("BILLING_HISTORY");
		settings.put("CREDIT_BUREAU", settings.get("PAYMENT_HISTORY"));

		assertThatThrownBy(() -> catalog("default-v1").create(new NewScenario(" ", "x".repeat(1001), null, settings)))
			.isInstanceOfSatisfying(InvalidScenarioException.class, e -> assertThat(e.problems()).anySatisfy(
					p -> assertThat(p).contains("displayName"))
				.anySatisfy(p -> assertThat(p).contains("description"))
				.anySatisfy(p -> assertThat(p).contains("missing [BILLING_HISTORY]").contains("unknown [CREDIT_BUREAU]"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: cost"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: latencyMs"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: latencyJitterMs"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: timeoutMs"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: failureRate"))
				.anySatisfy(p -> assertThat(p).startsWith("REPAYMENT_HISTORY: available")));
		assertThat(repository.findAll()).hasSize(1);
	}

	@Test
	void valuesBeyondTheUpperLimitsOrPrecisionAreRejected() {
		preset("default-v1");
		Map<String, ScenarioInput.Settings> settings = validSettings();
		settings.put("PAYMENT_HISTORY", new ScenarioInput.Settings(new BigDecimal("0.00001"), 3_600_001L, 0L,
				3_600_001L, Double.NaN, true));
		settings.put("BILLING_HISTORY", new ScenarioInput.Settings(new BigDecimal("1000000.01"), 0L, 0L, null, 0.0, true));
		assertThatThrownBy(() -> catalog("default-v1").create(new NewScenario("x", null, null, settings)))
			.isInstanceOfSatisfying(InvalidScenarioException.class, e -> assertThat(e.problems()).containsExactly(
					"BILLING_HISTORY: cost must be zero or positive, at most 1000000",
					"PAYMENT_HISTORY: cost may have at most 4 decimal places",
					"PAYMENT_HISTORY: latencyMs must be zero or positive, at most 3600000",
					"PAYMENT_HISTORY: timeoutMs must be positive when given, at most 3600000",
					"PAYMENT_HISTORY: failureRate must be between 0 and 1"));
		assertThatThrownBy(() -> catalog("default-v1").create(new NewScenario("x", null, null, null)))
			.isInstanceOf(InvalidScenarioException.class)
			.hasMessageContaining("providers");
	}

	@Test
	void archivingRemovesACustomScenarioFromSelectionButKeepsItReadable() {
		preset("default-v1");
		ScenarioCatalog catalog = catalog("default-v1");
		String id = catalog.create(new NewScenario("Temporary", null, null, validSettings())).id();

		catalog.archive(id);

		assertThat(catalog.find(id)).isEmpty();
		assertThat(catalog.selectableIds()).doesNotContain(id);
		CatalogScenario archived = catalog.entry(id).orElseThrow();
		assertThat(archived.archivedAt()).isEqualTo(NOW);
		assertThat(archived.selectable()).isFalse();
		assertThat(catalog.forSession(id, null)).isEqualTo(archived.scenario());
		catalog.archive(id); // already archived: nothing happens
		assertThat(catalog.entry(id).orElseThrow().archivedAt()).isEqualTo(NOW);
	}

	@Test
	void presetsTheDefaultAndUnknownScenariosCannotBeArchived() {
		preset("default-v1");
		preset("other-v1");
		ScenarioCatalog catalog = catalog("default-v1");
		assertThatThrownBy(() -> catalog.archive("other-v1")).isInstanceOf(ScenarioProtectedException.class)
			.hasMessageContaining("preset");
		assertThatThrownBy(() -> catalog.archive("custom-00000000")).isInstanceOf(ScenarioNotFoundException.class);

		String custom = catalog.create(new NewScenario("Default", null, null, validSettings())).id();
		assertThatThrownBy(() -> catalog(custom).archive(custom)).isInstanceOf(ScenarioProtectedException.class)
			.hasMessageContaining("default");
		assertThat(catalog.find("other-v1")).isPresent();
	}

	@Test
	void aStoredSessionKeepsItsSnapshotEvenIfTheCatalogDiffers() {
		preset("test-scenario");
		ProviderScenario snapshot = TestScenarios.neutral(
				Map.of("PAYMENT_HISTORY", new ProviderSettings(BigDecimal.TEN, 200, true, 0.0)));
		ScenarioCatalog catalog = catalog("test-scenario");
		assertThat(catalog.forSession("test-scenario", snapshot)).isSameAs(snapshot);
		assertThat(catalog.forSession("test-scenario", null)).isEqualTo(TestScenarios.neutral());
		assertThatThrownBy(() -> catalog.forSession("old-v0", null)).isInstanceOf(ScenarioException.class);
	}

	@Test
	void snapshotJsonRoundTrips() {
		ProviderScenario scenario = TestScenarios.neutral(
				Map.of("PAYMENT_HISTORY", new ProviderSettings(new BigDecimal("2.5"), 300, true, 0.25, 600L, 400)));
		assertThat(ProviderScenario.fromJson(scenario.toJson())).isEqualTo(scenario);
	}

}
