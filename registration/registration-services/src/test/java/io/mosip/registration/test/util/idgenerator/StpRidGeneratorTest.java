package io.mosip.registration.test.util.idgenerator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.springframework.test.util.ReflectionTestUtils;

import io.mosip.kernel.core.util.ChecksumUtils;
import io.mosip.kernel.idgenerator.rid.entity.Rid;
import io.mosip.kernel.idgenerator.rid.impl.RidGeneratorImpl;
import io.mosip.kernel.idgenerator.rid.repository.RidRepository;
import io.mosip.registration.context.ApplicationContext;
import io.mosip.registration.exception.RegBaseUncheckedException;
import io.mosip.registration.util.idgenerator.StpRidErrorCode;
import io.mosip.registration.util.idgenerator.StpRidGenerator;

public class StpRidGeneratorTest {

	private static final String ENABLED = "mosip.registration.rid.stp.enabled";
	private static final String PREFIX = "mosip.registration.rid.stp.prefix";
	private static final String PRID_NOT_START_WITH = "mosip.kernel.prid.not-start-with";

	private static final String CENTER_ID = "10001";
	private static final String MACHINE_ID = "10011";
	/** Minutes from 2025-01-01T00:00Z to the fixed clock time below. */
	private static final int NOW = 1025610;

	@Rule
	public MockitoRule mockitoRule = MockitoJUnit.rule();

	@InjectMocks
	private StpRidGenerator stpRidGenerator;

	@Mock
	private RidRepository ridRepository;

	@Mock
	private RidGeneratorImpl kernelRidGenerator;

	@Before
	public void setUp() {
		ApplicationContext.getInstance();
		clearConfig();
		ApplicationContext.map().put(ENABLED, "true");
		ApplicationContext.map().put(PREFIX, "1");
		ApplicationContext.map().put(PRID_NOT_START_WITH, "0,1");
		setClock("2026-12-14T05:30:00Z");
		when(ridRepository.updateRid(anyInt(), anyInt())).thenReturn(1);
	}

	@After
	public void clearConfig() {
		ApplicationContext.map().remove(ENABLED);
		ApplicationContext.map().remove(PREFIX);
		ApplicationContext.map().remove(PRID_NOT_START_WITH);
	}

	@Test
	public void usesCurrentMinute() {
		setLastMinute(NOW - 1);

		assertEquals("11001123464978", generate());

		verify(ridRepository).updateRid(NOW, NOW - 1);
	}

	@Test
	public void secondRidInSameMinuteUsesNextMinute() {
		setLastMinute(NOW);

		assertEquals("11001197404106", generate());

		verify(ridRepository).updateRid(NOW + 1, NOW);
	}

	@Test
	public void freshInstallStartsAheadOfClock() {
		assertEquals("11001115578000", generate());

		ArgumentCaptor<Rid> captor = ArgumentCaptor.forClass(Rid.class);
		verify(ridRepository).save(captor.capture());
		assertEquals(NOW + 31, captor.getValue().getCurrentSequenceNo());
		verify(ridRepository, never()).updateRid(anyInt(), anyInt());
	}

	@Test
	public void leftoverKernelCounterIsReplacedByCurrentMinute() {
		setLastMinute(4522);

		assertEquals("11001123464978", generate());

		verify(ridRepository).updateRid(NOW, 4522);
	}

	@Test
	public void tooManyRegistrationsInShortTimeThrows() {
		setLastMinute(NOW + 30);

		assertGenerateFails(MACHINE_ID, StpRidErrorCode.RATE_LIMITED);
	}

	@Test
	public void clockSetBackThrows() {
		setLastMinute(NOW + 40);

		assertGenerateFails(MACHINE_ID, StpRidErrorCode.CLOCK_BEHIND);
	}

	@Test
	public void exhaustedFormatThrows() {
		// 2045-01-01 is past minute 10,000,000 from 2025-01-01.
		setClock("2045-01-01T00:00:00Z");

		assertGenerateFails(MACHINE_ID, StpRidErrorCode.FORMAT_EXHAUSTED);

		verify(ridRepository, never()).save(any(Rid.class));
	}

	@Test
	public void prefixAllowedForPridIsRejected() {
		ApplicationContext.map().put(PREFIX, "2");

		assertGenerateFails(MACHINE_ID, StpRidErrorCode.INVALID_CONFIG);
	}

	@Test
	public void nonNumericMachineIdThrows() {
		assertGenerateFails("M0011", StpRidErrorCode.INVALID_MACHINE_ID);
	}

	@Test
	public void shortMachineIdThrows() {
		assertGenerateFails("1001", StpRidErrorCode.INVALID_MACHINE_ID);
	}

	@Test
	public void failedSequenceUpdateThrows() {
		setLastMinute(NOW - 1);
		when(ridRepository.updateRid(NOW, NOW - 1)).thenReturn(0);

		assertGenerateFails(MACHINE_ID, StpRidErrorCode.SEQUENCE_UPDATE_FAILED);
	}

	@Test
	public void disabledUsesKernelGenerator() {
		ApplicationContext.map().put(ENABLED, "false");
		String kernelRid = "10001100110000120261214053000";
		when(kernelRidGenerator.generateId(CENTER_ID, MACHINE_ID)).thenReturn(kernelRid);

		assertEquals(kernelRid, generate());

		verifyZeroInteractions(ridRepository);
	}

	@Test
	public void checksumDetectsEverySingleDigitChange() {
		setLastMinute(NOW - 1);
		String rid = generate();

		assertTrue(ChecksumUtils.validateChecksum(rid));
		for (int i = 0; i < rid.length(); i++) {
			for (char digit = '0'; digit <= '9'; digit++) {
				if (digit != rid.charAt(i)) {
					String changed = rid.substring(0, i) + digit + rid.substring(i + 1);
					assertFalse(changed, ChecksumUtils.validateChecksum(changed));
				}
			}
		}
	}

	private String generate() {
		return stpRidGenerator.generateId(CENTER_ID, MACHINE_ID);
	}

	private void setClock(String instant) {
		ReflectionTestUtils.setField(stpRidGenerator, "clock", Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
	}

	private void setLastMinute(int minute) {
		Rid rid = new Rid();
		rid.setCurrentSequenceNo(minute);
		when(ridRepository.findLastRid()).thenReturn(rid);
	}

	private void assertGenerateFails(String machineId, StpRidErrorCode expected) {
		try {
			stpRidGenerator.generateId(CENTER_ID, machineId);
		} catch (RegBaseUncheckedException e) {
			assertEquals(expected.getErrorCode(), e.getErrorCode());
			return;
		}
		fail("Expected " + expected.getErrorCode());
	}
}
