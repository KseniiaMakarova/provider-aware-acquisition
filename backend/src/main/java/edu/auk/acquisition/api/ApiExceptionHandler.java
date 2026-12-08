package edu.auk.acquisition.api;

import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import edu.auk.acquisition.experiment.ExperimentExceptions.EvaluationNotFoundException;
import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentInProgressException;
import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentNotFoundException;
import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentStateException;
import edu.auk.acquisition.experiment.ExperimentExceptions.InvalidExperimentException;
import edu.auk.acquisition.policy.PolicyExceptions.InvalidPolicyException;
import edu.auk.acquisition.policy.PolicyExceptions.UnknownPolicyException;
import edu.auk.acquisition.prediction.PredictionRejectedException;
import edu.auk.acquisition.prediction.PredictionUnavailableException;
import edu.auk.acquisition.provider.ProviderContractException;
import edu.auk.acquisition.scenario.ScenarioExceptions.InvalidScenarioException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioNotFoundException;
import edu.auk.acquisition.scenario.ScenarioExceptions.ScenarioProtectedException;
import edu.auk.acquisition.session.SessionExceptions.AdvanceInProgressException;
import edu.auk.acquisition.session.SessionExceptions.ClaimLostException;
import edu.auk.acquisition.session.SessionExceptions.SessionNotActiveException;
import edu.auk.acquisition.session.SessionExceptions.SessionNotFoundException;
import edu.auk.acquisition.session.SessionExceptions.UnknownRecordException;
import edu.auk.acquisition.session.SessionExceptions.UnsupportedScenarioException;

/** Maps failures to HTTP statuses with a consistent {@code {error, message}} body. */
@RestControllerAdvice
class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler(MethodArgumentNotValidException.class)
	ResponseEntity<ApiError> invalidBody(MethodArgumentNotValidException e) {
		String message = e.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(f -> f.getField() + " " + f.getDefaultMessage())
			.sorted()
			.collect(Collectors.joining("; "));
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<ApiError> unreadableBody(HttpMessageNotReadableException e) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
				"Request body is not valid JSON for this endpoint or contains unknown fields");
	}

	@ExceptionHandler(HttpMediaTypeNotSupportedException.class)
	ResponseEntity<ApiError> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
		return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "INVALID_REQUEST", "Use Content-Type: application/json");
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	ResponseEntity<ApiError> badPathValue(MethodArgumentTypeMismatchException e) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getName() + " has an invalid format");
	}

	@ExceptionHandler(UnknownPolicyException.class)
	ResponseEntity<ApiError> unsupportedPolicy(UnknownPolicyException e) {
		return error(HttpStatus.BAD_REQUEST, "UNSUPPORTED_POLICY", e.getMessage());
	}

	@ExceptionHandler(InvalidExperimentException.class)
	ResponseEntity<ApiError> invalidExperiment(InvalidExperimentException e) {
		return ResponseEntity.badRequest()
			.body(new ApiError("INVALID_EXPERIMENT", "The experiment has invalid or missing values", e.problems()));
	}

	@ExceptionHandler(ExperimentNotFoundException.class)
	ResponseEntity<ApiError> experimentNotFound(ExperimentNotFoundException e) {
		return error(HttpStatus.NOT_FOUND, "EXPERIMENT_NOT_FOUND", e.getMessage());
	}

	@ExceptionHandler(EvaluationNotFoundException.class)
	ResponseEntity<ApiError> evaluationNotFound(EvaluationNotFoundException e) {
		return error(HttpStatus.NOT_FOUND, "EVALUATION_NOT_FOUND", e.getMessage());
	}

	@ExceptionHandler(ExperimentInProgressException.class)
	ResponseEntity<ApiError> experimentInProgress(ExperimentInProgressException e) {
		return error(HttpStatus.CONFLICT, "EXPERIMENT_IN_PROGRESS", e.getMessage());
	}

	@ExceptionHandler(ExperimentStateException.class)
	ResponseEntity<ApiError> experimentState(ExperimentStateException e) {
		return error(HttpStatus.CONFLICT, "EXPERIMENT_STATE", e.getMessage());
	}

	@ExceptionHandler(Paging.InvalidPagingException.class)
	ResponseEntity<ApiError> invalidPaging(Paging.InvalidPagingException e) {
		return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
	}

	@ExceptionHandler(InvalidPolicyException.class)
	ResponseEntity<ApiError> invalidPolicy(InvalidPolicyException e) {
		return ResponseEntity.badRequest()
			.body(new ApiError("INVALID_POLICY", "The policy parameters or budget are invalid", e.problems()));
	}

	@ExceptionHandler(UnsupportedScenarioException.class)
	ResponseEntity<ApiError> unsupportedScenario(UnsupportedScenarioException e) {
		return error(HttpStatus.BAD_REQUEST, "UNSUPPORTED_SCENARIO", e.getMessage());
	}

	@ExceptionHandler(InvalidScenarioException.class)
	ResponseEntity<ApiError> invalidScenario(InvalidScenarioException e) {
		return ResponseEntity.badRequest()
			.body(new ApiError("INVALID_SCENARIO", "The scenario has invalid or missing values", e.problems()));
	}

	@ExceptionHandler(ScenarioNotFoundException.class)
	ResponseEntity<ApiError> scenarioNotFound(ScenarioNotFoundException e) {
		return error(HttpStatus.NOT_FOUND, "SCENARIO_NOT_FOUND", e.getMessage());
	}

	@ExceptionHandler(ScenarioProtectedException.class)
	ResponseEntity<ApiError> scenarioProtected(ScenarioProtectedException e) {
		return error(HttpStatus.CONFLICT, "SCENARIO_PROTECTED", e.getMessage());
	}

	@ExceptionHandler(UnknownRecordException.class)
	ResponseEntity<ApiError> unknownRecord(UnknownRecordException e) {
		return error(HttpStatus.NOT_FOUND, "RECORD_NOT_AVAILABLE", e.getMessage());
	}

	@ExceptionHandler(SessionNotFoundException.class)
	ResponseEntity<ApiError> sessionNotFound(SessionNotFoundException e) {
		return error(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", e.getMessage());
	}

	@ExceptionHandler(SessionNotActiveException.class)
	ResponseEntity<ApiError> sessionNotActive(SessionNotActiveException e) {
		return error(HttpStatus.CONFLICT, "SESSION_NOT_ACTIVE", e.getMessage());
	}

	@ExceptionHandler(AdvanceInProgressException.class)
	ResponseEntity<ApiError> advanceInProgress(AdvanceInProgressException e) {
		return error(HttpStatus.CONFLICT, "ADVANCE_IN_PROGRESS", e.getMessage());
	}

	@ExceptionHandler(ClaimLostException.class)
	ResponseEntity<ApiError> claimLost(ClaimLostException e) {
		log.warn(e.getMessage());
		return error(HttpStatus.CONFLICT, "ADVANCE_DISCARDED", e.getMessage());
	}

	@ExceptionHandler(PredictionUnavailableException.class)
	ResponseEntity<ApiError> mlUnavailable(PredictionUnavailableException e) {
		log.warn("ML service unavailable: {}", e.getMessage());
		return error(HttpStatus.SERVICE_UNAVAILABLE, "ML_SERVICE_UNAVAILABLE",
				"The prediction service is unavailable; nothing was created or changed");
	}

	@ExceptionHandler(ProviderContractException.class)
	ResponseEntity<ApiError> providerContract(ProviderContractException e) {
		log.error("Provider contract violated: {}", e.getMessage());
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", e.getMessage());
	}

	@ExceptionHandler(PredictionRejectedException.class)
	ResponseEntity<ApiError> mlRejected(PredictionRejectedException e) {
		log.error("ML service rejected a request from the backend: {}", e.getMessage());
		return error(HttpStatus.BAD_GATEWAY, "ML_SERVICE_REJECTED", e.getMessage());
	}

	/**
	 * Everything else: Spring's own request errors (unknown path, wrong method, ...) keep their
	 * status; any other exception is an internal error, logged with its stack trace.
	 */
	@ExceptionHandler(Exception.class)
	ResponseEntity<ApiError> other(Exception e) {
		if (e instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
			HttpStatusCode status = response.getStatusCode();
			String code = switch (status.value()) {
				case 404 -> "NOT_FOUND";
				case 405 -> "METHOD_NOT_ALLOWED";
				default -> "INVALID_REQUEST";
			};
			String detail = response.getBody().getDetail();
			return ResponseEntity.status(status).body(new ApiError(code, detail != null ? detail : e.getMessage()));
		}
		log.error("Unexpected error", e);
		return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error; see the backend log");
	}

	private static ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
		return ResponseEntity.status(status).body(new ApiError(code, message));
	}

}
