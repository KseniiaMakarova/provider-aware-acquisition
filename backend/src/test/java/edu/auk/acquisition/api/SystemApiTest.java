package edu.auk.acquisition.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.prediction.ModelServiceStatus;
import edu.auk.acquisition.prediction.ModelServiceStatus.ModelInfo;

/** The served split, record count and versions, with and without a reachable ML service. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
@AutoConfigureMockMvc
class SystemApiTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean
	ModelServiceStatus modelService;

	@Test
	void showsTheServedSplitAndTheLoadedVersions() throws Exception {
		when(modelService.current()).thenReturn(Optional.of(new ModelInfo("mask-hgb-test", "fg-2", "ref-test")));

		mvc.perform(get("/api/v1/system"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.split").value("validation"))
			.andExpect(jsonPath("$.records").value(2))
			.andExpect(jsonPath("$.featureConfigVersion").value(SharedFeatureConfig.CONFIG.version()))
			.andExpect(jsonPath("$.modelService.available").value(true))
			.andExpect(jsonPath("$.modelService.modelVersion").value("mask-hgb-test"))
			.andExpect(jsonPath("$.modelService.valueReferenceVersion").value("ref-test"));
	}

	@Test
	void saysSoWhenTheModelServiceIsUnavailable() throws Exception {
		when(modelService.current()).thenReturn(Optional.empty());

		mvc.perform(get("/api/v1/system"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.split").value("validation"))
			.andExpect(jsonPath("$.modelService.available").value(false))
			.andExpect(jsonPath("$.modelService.modelVersion").doesNotExist());
	}

}
