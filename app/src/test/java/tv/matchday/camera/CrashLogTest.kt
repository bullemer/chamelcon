package tv.matchday.camera

import org.junit.Assert.assertTrue
import org.junit.Test

class CrashLogTest {
    @Test fun reportHasExceptionAndThread() {
        val r = CrashLog.report("main", IllegalStateException("boom"))
        assertTrue(r.contains("Thread: main"))
        assertTrue(r.contains("java.lang.IllegalStateException: boom"))
        // the issue title takes the first line after the 5 header lines: the exception
        assertTrue(r.lines()[5].startsWith("java.lang.IllegalStateException"))
    }
}
