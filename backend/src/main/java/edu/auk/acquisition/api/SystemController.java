package edu.auk.acquisition.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.prediction.ModelServiceStatus;
import edu.auk.acquisition.prediction.ModelServiceStatus.ModelInfo;
import edu.auk.acquisition.session.InitialInformationLoader;

/** What the system serves: the data split, the number of records and the versions in use. No data values. */
@RestController
@RequestMapping("/api/v1/system")
class SystemController {

	private final InitialInformationLoader records;

	private final FeatureConfiguration features;

	private final ModelServiceStatus modelService;

	SystemController(InitialInformationLoader records, FeatureConfiguration features,
			ModelServiceStatus modelService) {
		this.records = records;
		this.features = features;
		this.modelService = modelService;
	}

	@GetMapping
	SystemView get() {
		ModelInfo model = modelService.current().orElse(null);
		return new SystemView(records.split(), records.recordIds().size(), features.version(),
				new ModelServiceView(model != null, model == null ? null : model.modelVersion(),
						model == null ? null : model.featureConfigVersion(),
						model == null ? null : model.valueReferenceVersion()));
	}

	/**
	 * @param split                the served dataset split ({@code validation} during development, {@code test} only
	 *                             in final evaluation)
	 * @param records              records sessions can be started for
	 * @param featureConfigVersion the feature configuration of the backend
	 */
	record SystemView(String split, int records, String featureConfigVersion, ModelServiceView modelService) {
	}

	/** @param available whether the ML service answered; the versions are {@code null} if it did not */
	record ModelServiceView(boolean available, String modelVersion, String featureConfigVersion,
			String valueReferenceVersion) {
	}

}
