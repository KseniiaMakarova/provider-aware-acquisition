package edu.auk.acquisition.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestScenarios;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.scenario.ScenarioKind;

/** The catalog in PostgreSQL: preserved presets, round trips and the database's immutability rules. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
class JdbcScenarioRepositoryTest {

	static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);

	@Autowired
	JdbcScenarioRepository repository;

	@Autowired
	JdbcTemplate jdbc;

	static List<ProviderScenario> archivedFiles() throws IOException {
		try (Stream<Path> files = Files.list(TestScenarios.ARCHIVED_DIR)) {
			return files.filter(f -> f.toString().endsWith(".json"))
				.sorted()
				.map(f -> ProviderScenario.load(f, SharedFeatureConfig.CONFIG))
				.toList();
		}
	}

	@Test
	void thePresetsAreExactlyTheOriginalScenarioFiles() throws IOException {
		List<ProviderScenario> files = archivedFiles();
		assertThat(files).extracting(ProviderScenario::version)
			.containsExactlyInAnyOrder("default-v1", "costly-repayment-v1", "repayment-unavailable-v1", "unreliable-v1");
		for (ProviderScenario file : files) {
			CatalogScenario stored = repository.find(file.version()).orElseThrow();
			assertThat(stored.scenario()).as(file.version()).isEqualTo(file);
			// The same JSON as before, so snapshots of new sessions look like those of old ones.
			assertThat(stored.scenario().toJson()).isEqualTo(file.toJson());
			assertThat(stored.kind()).isEqualTo(ScenarioKind.PRESET);
			assertThat(stored.archivedAt()).isNull();
		}
		assertThat(repository.findAll()).filteredOn(s -> files.stream().anyMatch(f -> f.version().equals(s.id())))
			.extracting(CatalogScenario::displayName)
			.containsExactly("Expensive Repayment History", "Neutral providers", "Repayment History unavailable",
					"Unreliable providers");
	}

	@Test
	void customScenariosRoundTripAndCanBeArchivedOnce() {
		ProviderScenario scenario = TestScenarios.neutral("custom-roundtrip", Map.of("PAYMENT_HISTORY",
				new ProviderSettings(new BigDecimal("2.5"), 300, true, 0.25, 600L, 400)));
		repository.insert(new CatalogScenario(scenario, "Round trip", ScenarioKind.CUSTOM, NOW, null));

		CatalogScenario stored = repository.find("custom-roundtrip").orElseThrow();
		assertThat(stored.scenario()).isEqualTo(scenario);
		assertThat(stored.displayName()).isEqualTo("Round trip");
		assertThat(stored.createdAt()).isEqualTo(NOW);

		assertThat(repository.archive("custom-roundtrip", NOW.plusSeconds(5))).isTrue();
		assertThat(repository.archive("custom-roundtrip", NOW.plusSeconds(9))).isFalse();
		assertThat(repository.find("custom-roundtrip").orElseThrow().archivedAt()).isEqualTo(NOW.plusSeconds(5));
		assertThat(repository.archive("default-v1", NOW)).isFalse();
		assertThat(repository.find("default-v1").orElseThrow().archivedAt()).isNull();
	}

	@Test
	void theDatabaseRefusesToChangeOrDeleteStoredScenarios() {
		assertThatThrownBy(() -> jdbc.update(
				"UPDATE provider_scenario_setting SET cost = 99 WHERE scenario_id = 'default-v1'"))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("immutable");
		assertThatThrownBy(() -> jdbc.update("DELETE FROM provider_scenario_setting WHERE scenario_id = 'default-v1'"))
			.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.update("DELETE FROM provider_scenario WHERE id = 'default-v1'"))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("cannot be deleted");
		assertThatThrownBy(() -> jdbc.update("UPDATE provider_scenario SET seed = 7 WHERE id = 'default-v1'"))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("immutable");
		assertThatThrownBy(() -> jdbc.update("UPDATE provider_scenario SET archived_at = now() WHERE id = 'default-v1'"))
			.isInstanceOf(DataAccessException.class);
		assertThat(repository.find("default-v1").orElseThrow().scenario().settings("REPAYMENT_HISTORY").cost())
			.isEqualByComparingTo("1");
	}

	@Test
	void invalidValuesAreRefusedByTheDatabaseToo() {
		jdbc.update("INSERT INTO provider_scenario (id, display_name, kind, seed, created_at) "
				+ "VALUES ('custom-checks', 'Checks', 'CUSTOM', 42, now())");
		assertThatThrownBy(() -> jdbc.update("INSERT INTO provider_scenario_setting (scenario_id, provider_id, cost, "
				+ "latency_ms, failure_rate, available) VALUES ('custom-checks', 'BILLING_HISTORY', -1, 0, 0, true)"))
			.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.update("INSERT INTO provider_scenario_setting (scenario_id, provider_id, cost, "
				+ "latency_ms, failure_rate, available) VALUES ('custom-checks', 'BILLING_HISTORY', 1, 0, 1.5, true)"))
			.isInstanceOf(DataAccessException.class);
		assertThatThrownBy(() -> jdbc.update("INSERT INTO provider_scenario (id, display_name, kind, seed, created_at) "
				+ "VALUES ('Bad ID', 'x', 'CUSTOM', 42, now())"))
			.isInstanceOf(DataAccessException.class);
	}

}
