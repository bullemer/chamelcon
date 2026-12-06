package tv.matchday.camera.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs only with a real S3-compatible server, e.g. a local Garage or MinIO:
 *   S3_TEST_ENDPOINT="http://127.0.0.1:9100 garage" S3_TEST_BUCKET=matchday S3_TEST_KEY=… S3_TEST_SECRET=… ./gradlew testDebugUnitTest
 */
class S3ClientIntegrationTest {
    private val env = System.getenv()
    private fun cfg() = CloudConfig(CloudConfig.Provider.CUSTOM, env["S3_TEST_ENDPOINT"] ?: "", env["S3_TEST_BUCKET"] ?: "",
        "it-test", env["S3_TEST_KEY"] ?: "", env["S3_TEST_SECRET"] ?: "", true, CloudConfig.UploadWhen.LIVE, false, 5)

    @Test fun uploads() {
        assumeTrue(env["S3_TEST_ENDPOINT"] != null)
        val c = cfg()
        assertNull(c.problem())
        val s3 = S3Client(c)
        assertNull(s3.test())
        s3.put(c.objectKey("20261203_120000_test", "small file.mp4"), ByteArray(1000) { it.toByte() }, "video/mp4")

        val key = c.objectKey("20261203_120000_test", "part-001.mp4")
        val id = s3.createMultipart(key, "video/mp4")
        val part = 5 * 1024 * 1024
        val buf = ByteArray(part) { (it % 251).toByte() }
        val e1 = s3.uploadPart(key, id, 1, buf, part)
        val e2 = s3.uploadPart(key, id, 2, buf, part)
        val e3 = s3.uploadPart(key, id, 3, buf, 1234)
        s3.complete(key, id, listOf(e1, e2, e3))

        val wrong = S3Client(c.copy(secretKey = "wrong-secret"))
        val msg = wrong.test(); println("wrong secret -> $msg"); assertEquals(true, msg != null)
    }

    /** 1 MB at 2 Mbit/s must take about 4 s; without a limit it is done at once. */
    @Test fun uploadSpeedLimit() {
        assumeTrue(env["S3_TEST_ENDPOINT"] != null)
        val c = cfg()
        val data = ByteArray(1_000_000) { it.toByte() }
        val key = c.objectKey("20261203_120000_test", "limited.mp4")
        var t = System.nanoTime()
        S3Client(c).put(key, data, "video/mp4")
        val free = (System.nanoTime() - t) / 1e9
        t = System.nanoTime()
        S3Client(c, limitKbps = { 2000 }).put(key, data, "video/mp4")
        val limited = (System.nanoTime() - t) / 1e9
        println("upload of 1 MB: unlimited %.2f s, limited to 2 Mbit/s %.2f s".format(free, limited))
        assertEquals(true, limited in 3.5..5.5)
        assertEquals(true, free < 2.0)
    }
}
