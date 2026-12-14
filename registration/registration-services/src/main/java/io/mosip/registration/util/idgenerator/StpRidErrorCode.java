package io.mosip.registration.util.idgenerator;

/**
 * Error codes raised while generating or validating STP registration ids.
 */
public enum StpRidErrorCode {

	INVALID_CONFIG("REG-STP-RID-001", "Invalid STP RID configuration"),
	INVALID_MACHINE_ID("REG-STP-RID-002", "Invalid machine id for STP RID generation"),
	FORMAT_EXHAUSTED("REG-STP-RID-003", "STP RID format is exhausted, no more RIDs can be generated"),
	SEQUENCE_UPDATE_FAILED("REG-STP-RID-004", "Failed to update the RID sequence"),
	CLOCK_BEHIND("REG-STP-RID-005", "Machine clock is behind the last issued RID, correct the system time"),
	RATE_LIMITED("REG-STP-RID-006",
			"Too many registrations started in a short time, please wait a minute and try again");

	private final String errorCode;
	private final String errorMessage;

	StpRidErrorCode(String errorCode, String errorMessage) {
		this.errorCode = errorCode;
		this.errorMessage = errorMessage;
	}

	public String getErrorCode() {
		return errorCode;
	}

	public String getErrorMessage() {
		return errorMessage;
	}
}
