package org.koitharu.kotatsu.core.parser.bundle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ParsersUpdaterPolicyTest {

	@Test
	fun `detects direct and nested SecurityException`() {
		assertTrue(SecurityException("DCL via storage").isHostBlockedDynamicCodeLoading())
		assertTrue(IOException("wrap", SecurityException("DCL via storage")).isHostBlockedDynamicCodeLoading())
	}

	@Test
	fun `returns false for non SecurityException causes and deep chains`() {
		assertFalse(IllegalStateException("bad bundle").isHostBlockedDynamicCodeLoading())
		assertFalse(VerifyError("bad bytecode").isHostBlockedDynamicCodeLoading())
		assertFalse(NoClassDefFoundError("missing class").isHostBlockedDynamicCodeLoading())

		var chain: Throwable = IllegalStateException("root")
		repeat(20) { i ->
			chain = RuntimeException("level $i", chain)
		}
		assertFalse(chain.isHostBlockedDynamicCodeLoading())
	}
}
