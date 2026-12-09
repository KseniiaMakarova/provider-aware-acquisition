package edu.auk.acquisition.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;

/** The account list (initial information only) and the list of stored sessions. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
@AutoConfigureMockMvc
class RecordAndSessionListApiTest extends AdvanceTestSupport {

	@Test
	void recordsShowOnlyTheInitialInformation() throws Exception {
		String body = mvc.perform(get("/api/v1/records"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.split").value("validation"))
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.records[0].recordId").value("101"))
			.andExpect(jsonPath("$.records[1].recordId").value("102"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		List<Map<String, Object>> records = JsonPath.read(body, "$.records");
		assertThat(records).allSatisfy(r -> assertThat(((Map<String, Object>) r.get("initialFeatures")).keySet())
			.containsExactlyInAnyOrderElementsOf(config.initialFeatures()));
		hiddenFeatures(List.of()).forEach(name -> assertThat(body).doesNotContain("\"" + name + "\""));
		assertThat(body).doesNotContain(config.targetColumn());
		assertThat(body).doesNotContain("probability");

		mvc.perform(get("/api/v1/records").param("search", "02"))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.records[0].recordId").value("102"));
		mvc.perform(get("/api/v1/records").param("page", "1").param("size", "1"))
			.andExpect(jsonPath("$.records[0].recordId").value("102"));
		mvc.perform(get("/api/v1/records").param("size", "0")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
		mvc.perform(get("/api/v1/records").param("page", "-1")).andExpect(status().isBadRequest());
	}

	@Test
	void sessionsAreListedNewestFirstWithTheirOutcome() throws Exception {
		String first = createSession("101", "FULL_ACQUISITION");
		advanceBody(first);
		String second = createSession("102", "REPAYMENT_FIRST");

		String body = mvc.perform(get("/api/v1/sessions").param("size", "200"))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		List<String> ids = JsonPath.read(body, "$.sessions[*].id");
		assertThat(ids.indexOf(second)).isLessThan(ids.indexOf(first));
		Map<String, Object> summary = JsonPath.read(body, "$.sessions[" + ids.indexOf(first) + "]");
		assertThat(summary).containsEntry("recordId", "101")
			.containsEntry("policyId", "FULL_ACQUISITION")
			.containsEntry("scenarioVersion", "default-v1")
			.containsEntry("status", "ACTIVE")
			.containsEntry("steps", 1)
			.containsEntry("acquiredProviders", 1);
		assertThat(((Number) summary.get("initialProbability")).doubleValue()).isCloseTo(0.05, within(1e-12));
		assertThat(((Number) summary.get("latestProbability")).doubleValue()).isCloseTo(0.15, within(1e-12));
		assertThat((String) summary.get("policyKey")).startsWith("FULL_ACQUISITION@full-acquisition-v1");
		config.modelFeatures().forEach(f -> assertThat(body).doesNotContain(f));

		mvc.perform(get("/api/v1/sessions").param("policyId", "REPAYMENT_FIRST").param("recordId", "102"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.sessions[0].id").value(second))
			.andExpect(jsonPath("$.sessions[0].policyId").value("REPAYMENT_FIRST"));
		// recordId matches exactly; search keeps IDs that contain the text, like the record list.
		mvc.perform(get("/api/v1/sessions").param("recordId", "10")).andExpect(jsonPath("$.total").value(0));
		String found = mvc.perform(get("/api/v1/sessions").param("search", "02").param("size", "200"))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		List<String> foundIds = JsonPath.read(found, "$.sessions[*].id");
		List<String> foundRecords = JsonPath.read(found, "$.sessions[*].recordId");
		assertThat(foundIds).contains(second).doesNotContain(first);
		assertThat(foundRecords).allSatisfy(id -> assertThat(id).contains("02"));
		mvc.perform(get("/api/v1/sessions").param("size", "500")).andExpect(status().isBadRequest());
	}

}
