package edu.auk.acquisition;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;

/**
 * Sessions stored before policy configurations were kept (V7) used the preset of their policy ID.
 * V11 gives them the configuration they actually ran with, so changing the preset defaults (the
 * adaptive defaults after decision 004) does not change how an old session is read or continued.
 * The migration runs on a database at V10 that holds such sessions.
 */
class LegacyPolicyConfigurationMigrationTest {

	private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
			DockerImageName.parse(TestcontainersConfiguration.POSTGRES_IMAGE));

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final PolicyCatalog CATALOG = TestPolicies.catalog();

	private static final UUID LEGACY_ADAPTIVE = UUID.randomUUID();

	private static final UUID LEGACY_FULL = UUID.randomUUID();

	private static final UUID LEGACY_FIXED = UUID.randomUUID();

	private static final UUID LEGACY_FIXED_OTHER_FEATURES = UUID.randomUUID();

	private static final UUID MODERN_ADAPTIVE = UUID.randomUUID();

	private static JdbcTemplate jdbc;

	@BeforeAll
	static void migrateADatabaseWithLegacySessions() {
		POSTGRES.start();
		DriverManagerDataSource dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword());
		jdbc = new JdbcTemplate(dataSource);
		Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("10").load().migrate();
		insert(LEGACY_ADAPTIVE, "ADAPTIVE", "fg-2", "ACTIVE", null);
		insert(LEGACY_FULL, "FULL_ACQUISITION", "fg-2", "COMPLETED", null);
		insert(LEGACY_FIXED, "FIXED_ORDER", "fg-2", "COMPLETED", null);
		insert(LEGACY_FIXED_OTHER_FEATURES, "FIXED_ORDER", "fg-1", "COMPLETED", null);
		insert(MODERN_ADAPTIVE, "ADAPTIVE", "fg-2", "COMPLETED",
				JSON.writeValueAsString(CATALOG.configure("ADAPTIVE", Map.of("sampleSize", 25), null)));
		Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
	}

	@AfterAll
	static void stopDatabase() {
		POSTGRES.stop();
	}

	private static void insert(UUID id, String policyId, String featureConfig, String status, String policyConfig) {
		boolean finished = !status.equals("ACTIVE");
		jdbc.update("""
				INSERT INTO acquisition_session (id, record_id, dataset_split, access_mode, policy_id, scenario_version,
				    feature_config_version, model_version, status, stop_reason, stop_explanation, observed_features,
				    created_at, updated_at, policy_config)
				VALUES (?, '101', 'validation', 'DEVELOPMENT', ?, 'default-v1', ?, 'mask-hgb-test', ?, ?, ?, '{}'::jsonb,
				    now(), now(), CAST(? AS jsonb))
				""", id, policyId, featureConfig, status, finished ? "NO_FEASIBLE_PROVIDER" : null,
				finished ? "stopped" : null, policyConfig);
	}

	private static PolicyConfiguration stored(UUID id) {
		String json = jdbc.queryForObject("SELECT policy_config::text FROM acquisition_session WHERE id = ?",
				String.class, id);
		return json == null ? null : JSON.readValue(json, PolicyConfiguration.class);
	}

	@Test
	void legacySessionsGetTheConfigurationTheyRanWith() {
		assertThat(stored(LEGACY_ADAPTIVE).key()).isEqualTo(
				"ADAPTIVE@adaptive-v1[costWeightBitsPerUnit=0.01,latencyWeightBitsPerSecond=0.005,sampleSize=100]");
		assertThat(stored(LEGACY_ADAPTIVE).presetId()).isEqualTo("ADAPTIVE");
		assertThat(stored(LEGACY_FULL).key()).isEqualTo(CATALOG.configure("FULL_ACQUISITION", null, null).key());
		assertThat(stored(LEGACY_FIXED).key()).isEqualTo(CATALOG.configure("FIXED_ORDER", null, null).key());
	}

	@Test
	void aLegacyAdaptiveSessionContinuesWithItsOriginalParametersAfterThePresetChanged() {
		PolicyConfiguration preset = CATALOG.preset("ADAPTIVE").orElseThrow().configuration();
		assertThat(preset.parameters()).containsEntry("sampleSize", 200).containsEntry("costWeightBitsPerUnit", 0.005);

		// The orchestrator builds the policy of an advance from forSession(policyId, stored config).
		PolicyConfiguration effective = CATALOG.forSession("ADAPTIVE", stored(LEGACY_ADAPTIVE));
		assertThat(effective.parameters()).containsEntry("sampleSize", 100)
			.containsEntry("costWeightBitsPerUnit", 0.01)
			.containsEntry("latencyWeightBitsPerSecond", 0.005);
		assertThat(CATALOG.policy(effective).valueSampleSize()).hasValue(100);
		assertThat(CATALOG.policy(effective).parameters()).containsEntry("costWeightBitsPerUnit", 0.01);
	}

	@Test
	void sessionsWithAStoredConfigurationOrAnotherFeatureConfigurationAreNotChanged() {
		assertThat(stored(MODERN_ADAPTIVE).parameters()).containsEntry("sampleSize", 25);
		assertThat(stored(LEGACY_FIXED_OTHER_FEATURES)).isNull();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM acquisition_session WHERE policy_config IS NULL",
				Integer.class)).isEqualTo(1);
	}

}
