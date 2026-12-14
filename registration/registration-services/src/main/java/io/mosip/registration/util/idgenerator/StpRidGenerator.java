package io.mosip.registration.util.idgenerator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.mosip.kernel.core.dataaccess.exception.DataAccessLayerException;
import io.mosip.kernel.core.idgenerator.spi.RidGenerator;
import io.mosip.kernel.core.logger.spi.Logger;
import io.mosip.kernel.core.util.ChecksumUtils;
import io.mosip.kernel.idgenerator.rid.entity.Rid;
import io.mosip.kernel.idgenerator.rid.impl.RidGeneratorImpl;
import io.mosip.kernel.idgenerator.rid.repository.RidRepository;
import io.mosip.registration.config.AppConfig;
import io.mosip.registration.context.ApplicationContext;
import io.mosip.registration.exception.RegBaseUncheckedException;

/**
 * Generates 14 digit STP registration ids:
 * <pre>
 * prefix (1) + machine id (5) + S (7) + check digit (1)
 * </pre>
 * T is the number of minutes since 2025-01-01T00:00Z. S scrambles T one-to-one
 * into 7 digits, and the check digit is the Verhoeff checksum of the first 13
 * digits.
 *
 * Each machine issues at most one RID per value of T. The last T issued is kept
 * in REG.RID_SEQ. If several registrations start in the same minute, T moves
 * ahead of the clock by up to {@value #MAX_MINUTES_AHEAD} minutes. A fresh
 * install, or a wiped RID_SEQ, starts {@value #FRESH_START_MINUTES_AHEAD}
 * minutes ahead of the clock. So it can never reuse a T that an earlier install
 * on the same machine issued, as long as the clock was right.
 */
@Component
@Primary
public class StpRidGenerator implements RidGenerator<String> {

	private static final Logger LOGGER = AppConfig.getLogger(StpRidGenerator.class);

	// DO NOT CHANGE the next three constants after go-live. Changing any of them
	// changes the RIDs every machine generates and can reissue RIDs already in use.
	private static final Instant EPOCH = Instant.parse("2025-01-01T00:00:00Z");
	private static final long SCRAMBLE_MULTIPLIER = 7393913L;
	private static final long SCRAMBLE_OFFSET = 1234567L;

	private static final long SEQUENCE_MODULUS = 10_000_000L;
	private static final int SEQUENCE_LENGTH = 7;
	private static final int MAX_MINUTES_AHEAD = 30;
	private static final int FRESH_START_MINUTES_AHEAD = MAX_MINUTES_AHEAD + 1;

	static final int RID_LENGTH = 14;
	static final int MACHINE_ID_LENGTH = 5;

	private static final String ENABLED_KEY = "mosip.registration.rid.stp.enabled";
	private static final String PREFIX_KEY = "mosip.registration.rid.stp.prefix";
	private static final String PRID_NOT_START_WITH_KEY = "mosip.kernel.prid.not-start-with";

	private static final String DEFAULT_ENABLED = "true";
	private static final String DEFAULT_PREFIX = "1";
	private static final String CREATED_BY = "SYSTEM";

	@Autowired
	private RidRepository ridRepository;

	@Autowired
	private RidGeneratorImpl kernelRidGenerator;

	private Clock clock = Clock.systemUTC();

	@Override
	@Transactional
	public synchronized String generateId(String centreId, String machineId) {
		if (!isEnabled()) {
			return kernelRidGenerator.generateId(centreId, machineId);
		}

		String prefix = getPrefix();
		validatePrefix(prefix);
		if (machineId == null || !machineId.matches("\\d{" + MACHINE_ID_LENGTH + "}")) {
			throw error(StpRidErrorCode.INVALID_MACHINE_ID,
					"machine id must be " + MACHINE_ID_LENGTH + " digits but was '" + machineId + "'");
		}

		int t = nextMinute();
		String withoutCheckDigit = prefix + machineId + scramble(t);
		String rid = withoutCheckDigit + ChecksumUtils.generateChecksumDigit(withoutCheckDigit);
		LOGGER.info("Generated STP RID : {}", rid);
		return rid;
	}

	@Override
	public String generateId(String centreId, String machineId, int centerIdLength, int machineIdLength,
			int sequenceLength, int timestampLength) {
		return kernelRidGenerator.generateId(centreId, machineId, centerIdLength, machineIdLength, sequenceLength,
				timestampLength);
	}

	void setClock(Clock clock) {
		this.clock = clock;
	}

	/**
	 * Reserves the T for this RID in RID_SEQ and returns it.
	 */
	private int nextMinute() {
		long now = Duration.between(EPOCH, clock.instant()).toMinutes();
		if (now < 0) {
			throw error(StpRidErrorCode.CLOCK_BEHIND, "machine clock is before " + EPOCH);
		}

		try {
			Rid last = ridRepository.findLastRid();
			long t;
			if (last == null) {
				t = now + FRESH_START_MINUTES_AHEAD;
			} else {
				long lastT = last.getCurrentSequenceNo();
				if (lastT > now + MAX_MINUTES_AHEAD) {
					throw error(StpRidErrorCode.CLOCK_BEHIND,
							"last issued minute " + lastT + ", current minute " + now);
				}
				t = Math.max(now, lastT + 1);
				if (t > now + MAX_MINUTES_AHEAD) {
					throw error(StpRidErrorCode.RATE_LIMITED,
							"next minute " + t + " is more than " + MAX_MINUTES_AHEAD + " minutes ahead of " + now);
				}
			}

			if (t >= SEQUENCE_MODULUS) {
				throw error(StpRidErrorCode.FORMAT_EXHAUSTED, "minute " + t + " does not fit in "
						+ SEQUENCE_LENGTH + " digits");
			}

			storeMinute(last, (int) t);
			return (int) t;
		} catch (DataAccessException | DataAccessLayerException e) {
			throw new RegBaseUncheckedException(StpRidErrorCode.SEQUENCE_UPDATE_FAILED.getErrorCode(),
					StpRidErrorCode.SEQUENCE_UPDATE_FAILED.getErrorMessage(), e);
		}
	}

	private void storeMinute(Rid last, int t) {
		if (last == null) {
			Rid rid = new Rid();
			rid.setCurrentSequenceNo(t);
			rid.setCreatedBy(CREATED_BY);
			rid.setCreatedDateTime(LocalDateTime.now(ZoneId.of("UTC")));
			ridRepository.save(rid);
			return;
		}

		int updatedRows = ridRepository.updateRid(t, last.getCurrentSequenceNo());
		if (updatedRows != 1) {
			throw error(StpRidErrorCode.SEQUENCE_UPDATE_FAILED, "expected to update 1 row but updated " + updatedRows);
		}
	}

	/**
	 * One-to-one, because the multiplier is coprime with 10, so distinct minutes
	 * always give distinct values.
	 */
	private static String scramble(int t) {
		long s = (t * SCRAMBLE_MULTIPLIER + SCRAMBLE_OFFSET) % SEQUENCE_MODULUS;
		return String.format("%0" + SEQUENCE_LENGTH + "d", s);
	}

	/**
	 * The prefix must be a digit that a PRID never starts with, because a PRID is
	 * also used as a registration id and has the same length.
	 */
	private static void validatePrefix(String prefix) {
		if (!prefix.matches("\\d")) {
			throw error(StpRidErrorCode.INVALID_CONFIG, PREFIX_KEY + " must be a single digit but was '" + prefix + "'");
		}

		Object pridNotStartWith = ApplicationContext.map().get(PRID_NOT_START_WITH_KEY);
		if (pridNotStartWith != null && Arrays.stream(pridNotStartWith.toString().split(","))
				.map(String::trim)
				.noneMatch(prefix::equals)) {
			throw error(StpRidErrorCode.INVALID_CONFIG, PREFIX_KEY + " '" + prefix + "' can collide with a PRID, "
					+ PRID_NOT_START_WITH_KEY + " is '" + pridNotStartWith + "'");
		}
	}

	static boolean isEnabled() {
		return Boolean.parseBoolean(getConfig(ENABLED_KEY, DEFAULT_ENABLED));
	}

	static String getPrefix() {
		return getConfig(PREFIX_KEY, DEFAULT_PREFIX);
	}

	private static String getConfig(String key, String defaultValue) {
		Object value = ApplicationContext.map().get(key);
		return value == null || value.toString().trim().isEmpty() ? defaultValue : value.toString().trim();
	}

	private static RegBaseUncheckedException error(StpRidErrorCode errorCode, String detail) {
		return new RegBaseUncheckedException(errorCode.getErrorCode(), errorCode.getErrorMessage() + " : " + detail);
	}
}
