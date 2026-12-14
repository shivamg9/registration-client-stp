package io.mosip.registration.test.util.idgenerator;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

import io.mosip.kernel.core.idvalidator.exception.InvalidIDException;
import io.mosip.kernel.idvalidator.rid.impl.RidValidatorImpl;
import io.mosip.registration.context.ApplicationContext;
import io.mosip.registration.util.idgenerator.StpRidValidator;

public class StpRidValidatorTest {

	private static final String ENABLED = "mosip.registration.rid.stp.enabled";
	private static final String PREFIX = "mosip.registration.rid.stp.prefix";

	private static final String STP_RID = "11001123464978";
	private static final String BAD_CHECKSUM_RID = "11001123464979";
	private static final String LEGACY_RID = "10001100110000120261214053000";

	@Rule
	public MockitoRule mockitoRule = MockitoJUnit.rule();

	@InjectMocks
	private StpRidValidator stpRidValidator;

	@Mock
	private RidValidatorImpl kernelRidValidator;

	@Before
	public void setUp() {
		ApplicationContext.getInstance();
		ApplicationContext.map().put(ENABLED, "true");
		ApplicationContext.map().put(PREFIX, "1");
	}

	@After
	public void clearConfig() {
		ApplicationContext.map().remove(ENABLED);
		ApplicationContext.map().remove(PREFIX);
	}

	@Test
	public void acceptsStpRid() {
		assertTrue(stpRidValidator.validateId(STP_RID));

		verify(kernelRidValidator, never()).validateId(anyString());
	}

	@Test(expected = InvalidIDException.class)
	public void rejectsBadChecksumWithoutAskingKernel() {
		try {
			stpRidValidator.validateId(BAD_CHECKSUM_RID);
		} finally {
			verify(kernelRidValidator, never()).validateId(anyString());
		}
	}

	@Test
	public void acceptsLegacyRidThroughKernel() {
		when(kernelRidValidator.validateId(LEGACY_RID)).thenReturn(true);

		assertTrue(stpRidValidator.validateId(LEGACY_RID));

		verify(kernelRidValidator).validateId(LEGACY_RID);
	}

	@Test
	public void machineCheckPassesForOwnMachine() {
		assertTrue(stpRidValidator.validateId(STP_RID, "10001", "10011"));
	}

	@Test(expected = InvalidIDException.class)
	public void machineCheckFailsForOtherMachine() {
		stpRidValidator.validateId(STP_RID, "10001", "10012");
	}
}
