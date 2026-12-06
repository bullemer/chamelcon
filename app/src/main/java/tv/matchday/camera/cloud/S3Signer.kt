package tv.matchday.camera.cloud

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * AWS Signature Version 4 for S3 requests (header auth). Works for every S3-compatible store:
 * AWS S3, Google Cloud Storage (HMAC keys), Cloudflare R2, Backblaze B2, Wasabi, MinIO.
 * Pure code, unit-tested against the example in the AWS S3 documentation.
 */
object S3Signer {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    /**
     * Returns the headers to send: the given [headers] plus `x-amz-date`, `x-amz-content-sha256`
     * and `Authorization`. [path] is already URI-encoded (see [encodePath]); [query] holds the
     * raw (unencoded) parameters. [amzDate] is `yyyyMMdd'T'HHmmss'Z'` in UTC.
     */
    fun sign(
        method: String, host: String, path: String, query: Map<String, String>, headers: Map<String, String>,
        payloadSha256: String, accessKey: String, secretKey: String, region: String, amzDate: String,
    ): Map<String, String> {
        val date = amzDate.substring(0, 8)
        val all = sortedMapOf<String, String>()
        headers.forEach { (k, v) -> all[k.lowercase()] = v.trim().replace(Regex("\\s+"), " ") }
        all["host"] = host
        all["x-amz-date"] = amzDate
        all["x-amz-content-sha256"] = payloadSha256
        val signedHeaders = all.keys.joinToString(";")
        val canonicalQuery = query.entries
            .map { (k, v) -> encode(k, true) to encode(v, true) }
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }
        val canonicalRequest = listOf(
            method, path.ifEmpty { "/" }, canonicalQuery,
            all.entries.joinToString("") { "${it.key}:${it.value}\n" },
            signedHeaders, payloadSha256,
        ).joinToString("\n")
        val scope = "$date/$region/s3/aws4_request"
        val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(sha256(canonicalRequest.toByteArray()))}"
        var k = hmac("AWS4$secretKey".toByteArray(), date)
        k = hmac(k, region); k = hmac(k, "s3"); k = hmac(k, "aws4_request")
        val signature = hex(hmac(k, stringToSign))
        val out = LinkedHashMap<String, String>()
        headers.forEach { (key, v) -> out[key] = v }
        out["x-amz-date"] = amzDate
        out["x-amz-content-sha256"] = payloadSha256
        out["Authorization"] = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signedHeaders, Signature=$signature"
        return out
    }

    /** URI-encodes each segment of an object path ("/" kept). */
    fun encodePath(path: String) = path.split('/').joinToString("/") { encode(it, true) }

    /** RFC 3986 encoding as S3 expects it (unreserved characters stay). */
    fun encode(s: String, encodeSlash: Boolean): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-_.~" -> sb.append(ch)
                ch == '/' && !encodeSlash -> sb.append(ch)
                else -> sb.append('%').append("%02X".format(c))
            }
        }
        return sb.toString()
    }

    fun sha256(b: ByteArray, off: Int = 0, len: Int = b.size): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(b, off, len) }.digest()

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun hmac(key: ByteArray, data: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray(Charsets.UTF_8))
}
