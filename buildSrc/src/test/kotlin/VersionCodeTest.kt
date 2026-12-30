import org.junit.Assert.assertEquals
import org.junit.Test

class VersionCodeTest {
    @Test
    fun validVersionsComputeExpectedCodes() {
        assertEquals(199, computeAndValidateVersionCode("0.0.1"))
        assertEquals(100_002, computeAndValidateVersionCode("0.1.0-beta02"))
        assertEquals(100_000_099, computeAndValidateVersionCode("1.0.0"))
        assertEquals(2_099_999_999, computeAndValidateVersionCode("20.999.999"))
        assertEquals(1, computeAndValidateVersionCode("0.0.0-beta01"))
        assertEquals(98, computeAndValidateVersionCode("0.0.0-beta98"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBeta00() {
        computeAndValidateVersionCode("0.0.1-beta00")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBeta99() {
        computeAndValidateVersionCode("0.0.1-beta99")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSingleDigitBeta() {
        computeAndValidateVersionCode("0.1.0-beta2")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRcSuffix() {
        computeAndValidateVersionCode("0.1.0-rc01")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsVPrefix() {
        computeAndValidateVersionCode("v0.0.1")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMajor21() {
        computeAndValidateVersionCode("21.0.0")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMinor1000() {
        computeAndValidateVersionCode("0.1000.0")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPatch1000() {
        computeAndValidateVersionCode("0.0.1000")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsLeadingOrTrailingWhitespace() {
        computeAndValidateVersionCode(" 0.0.1 ")
    }
}
