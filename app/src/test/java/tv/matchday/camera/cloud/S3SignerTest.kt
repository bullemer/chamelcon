package tv.matchday.camera.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Examples from the AWS S3 documentation "Signature Calculations for the Authorization Header". */
class S3SignerTest {
    private val ak = "AKIAIOSFODNN7EXAMPLE"
    private val sk = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"

    @Test fun getObjectExample() {
        val h = S3Signer.sign("GET", "examplebucket.s3.amazonaws.com", "/test.txt", emptyMap(),
            mapOf("Range" to "bytes=0-9"), S3Signer.EMPTY_SHA256, ak, sk, "us-east-1", "20130524T000000Z")
        assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
            "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
            "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", h["Authorization"])
    }

    @Test fun putObjectExample() {
        val body = "Welcome to Amazon S3.".toByteArray()
        val sha = S3Signer.hex(S3Signer.sha256(body))
        assertEquals("44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072", sha)
        val h = S3Signer.sign("PUT", "examplebucket.s3.amazonaws.com", S3Signer.encodePath("/test\$file.text"), emptyMap(),
            mapOf("Date" to "Fri, 24 May 2013 00:00:00 GMT", "x-amz-storage-class" to "REDUCED_REDUNDANCY"),
            sha, ak, sk, "us-east-1", "20130524T000000Z")
        assertTrue(h["Authorization"]!!.endsWith("Signature=98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd"))
    }

    /** Expected values from botocore 1.40 (S3SigV4Auth), path-style as used for GCS/R2. */
    @Test fun multipartQueriesMatchBotocore() {
        val sha = S3Signer.hex(S3Signer.sha256("hello".toByteArray()))
        val part = S3Signer.sign("PUT", "storage.googleapis.com", S3Signer.encodePath("/my-bucket/rec/a b.mp4"),
            mapOf("partNumber" to "2", "uploadId" to "AB+c/d="), emptyMap(), sha, ak, sk, "auto", "20261203T120000Z")
        assertTrue(part["Authorization"]!!.endsWith("Signature=88278849e9d65f8dacb2477dfea2f0279ee2f39d4a287b10f9c81e328f4b52cc"))
        val create = S3Signer.sign("POST", "storage.googleapis.com", "/my-bucket/rec/x.mp4",
            mapOf("uploads" to ""), emptyMap(), sha, ak, sk, "auto", "20261203T120000Z")
        assertTrue(create["Authorization"]!!.endsWith("Signature=cc3f1edbc0751cb01eb626bb8cf171a46f4055bdb07992e8788e30ec9cf70ac0"))
    }

    @Test fun encoding() {
        assertEquals("/rec/2026-12-03/a%20b%2Bc.mp4", S3Signer.encodePath("/rec/2026-12-03/a b+c.mp4"))
        assertEquals("uploadId%3Dx%2Fy", S3Signer.encode("uploadId=x/y", true))
    }
}
