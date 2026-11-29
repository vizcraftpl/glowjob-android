package pl.vizcraft.glowjob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TermsTest {
    private val assets = File("src/main/assets/licenses")

    @Test fun restrictionsAreTheWholeAttachmentA() {
        val r = Terms.restrictionsFrom(File(assets, "CreativeML-OpenRAIL-M.txt").readText())
        assertTrue(r.startsWith("You agree not to use the Model or Derivatives of the Model:"))
        assertEquals(11, r.lines().count { it.startsWith("- ") })
        assertTrue(r.trimEnd().endsWith("indiscriminate and arbitrarily-targeted use)."))
    }

    @Test fun everyLicenceNamedInTheNoticesIsBundled() {
        val named = Regex("""[A-Za-z0-9.-]+_[A-Za-z0-9.-]+\.txt|CreativeML-OpenRAIL-M\.txt|Apache-2\.0\.txt""")
            .findAll(File(assets, "MODEL_NOTICES.txt").readText() + File(assets, "APP_NOTICES.txt").readText())
            .map { it.value }.toSet()
        assertTrue(named.isNotEmpty())
        for (n in named) assertTrue("$n missing", File(assets, n).isFile)
    }
}
