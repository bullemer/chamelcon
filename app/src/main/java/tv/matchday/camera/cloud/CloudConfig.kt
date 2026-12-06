package tv.matchday.camera.cloud

import android.content.Context
import tv.matchday.camera.SecretStore

/** Where recordings are uploaded: any S3-compatible bucket. */
data class CloudConfig(
    val provider: Provider,
    /** AWS/B2/Wasabi region, or the R2 account id / custom endpoint URL (see [Provider]). */
    val regionOrEndpoint: String,
    val bucket: String,
    val prefix: String,
    val accessKey: String,
    val secretKey: String,
    val enabled: Boolean,
    val uploadWhen: UploadWhen,
    val keepLocal: Boolean,
    val segmentMinutes: Int,
    /** Upload speed limit in kbit/s while a stream or recording runs; 0 = none. */
    val limitKbps: Int = 0,
) {
    enum class Provider(val key: String, val label: String, val fieldHint: String, val help: String) {
        AWS("aws", "Amazon S3", "Region, e.g. eu-central-1",
            "IAM user with s3:PutObject (+ s3:AbortMultipartUpload) on the bucket; access key + secret."),
        GCS("gcs", "Google Cloud Storage", "",
            "Cloud Storage → Settings → Interoperability → create an HMAC key (service account with Storage Object Creator)."),
        R2("r2", "Cloudflare R2", "Account id (from the R2 dashboard)",
            "R2 → Manage API tokens → Object Read & Write for the bucket; use the S3 access key + secret."),
        B2("b2", "Backblaze B2", "Region, e.g. eu-central-003",
            "Application key with write access; the region is in the bucket's S3 endpoint (s3.<region>.backblazeb2.com)."),
        WASABI("wasabi", "Wasabi", "Region, e.g. eu-central-1", "Access key with write access to the bucket."),
        CUSTOM("custom", "Other S3 (MinIO, Garage …)", "Endpoint URL, e.g. https://s3.example.com (region after a space if not us-east-1)",
            "Any S3-compatible server; path-style addressing. Example: https://s3.example.com:3900 garage");

        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: AWS }
    }

    enum class UploadWhen(val key: String, val label: String) {
        LIVE("live", "During the stream (pieces as they are done)"),
        WIFI("wifi", "Only on Wi-Fi (not mobile data)"),
        AFTER("after", "After the stream ends");

        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: LIVE }
    }

    /** Endpoint (scheme + host [+ port]), path-style flag and signing region. */
    data class Endpoint(val base: String, val pathStyle: Boolean, val region: String)

    fun endpoint(): Endpoint {
        val r = regionOrEndpoint.trim()
        return when (provider) {
            // Bucket names with dots break the TLS certificate of virtual-hosted addresses.
            Provider.AWS -> if ('.' in bucket) Endpoint("https://s3.$r.amazonaws.com", true, r)
                else Endpoint("https://$bucket.s3.$r.amazonaws.com", false, r)
            Provider.GCS -> Endpoint("https://storage.googleapis.com", true, "auto")
            Provider.R2 -> Endpoint("https://$r.r2.cloudflarestorage.com", true, "auto")
            Provider.B2 -> Endpoint("https://s3.$r.backblazeb2.com", true, r)
            Provider.WASABI -> Endpoint("https://s3.$r.wasabisys.com", true, r)
            Provider.CUSTOM -> r.split(Regex("\\s+")).let { Endpoint(it[0].trimEnd('/'), true, it.getOrNull(1) ?: "us-east-1") }
        }
    }

    /** What is missing, or null when uploads can run. */
    fun problem(): String? = when {
        bucket.isBlank() -> "Enter the bucket name"
        !Regex("[a-z0-9][a-z0-9.\\-_]{1,62}").matches(bucket) -> "Bucket names use lower-case letters, digits, '-', '.' or '_'"
        provider.fieldHint.isNotEmpty() && regionOrEndpoint.isBlank() -> provider.fieldHint
        provider == Provider.CUSTOM && !regionOrEndpoint.trim().matches(Regex("https?://[^/\\s]+/?(\\s+[a-z0-9-]+)?")) -> "Endpoint must look like https://host[:port] [region]"
        provider != Provider.CUSTOM && regionOrEndpoint.any { it.isWhitespace() || it in "/:" } -> "Enter only the ${provider.fieldHint.substringBefore(',').lowercase()}"
        accessKey.isBlank() || secretKey.isBlank() -> "Enter access key and secret"
        else -> null
    }

    /** Recording wanted and possible. */
    val ready get() = enabled && problem() == null
    /** Bucket settings complete: pieces already on the phone can be uploaded even with recording off. */
    val canUpload get() = problem() == null

    /** Object name for a recording piece: <prefix>/<yyyy-MM-dd>/<session>/<file>. */
    fun objectKey(session: String, file: String): String {
        val p = prefix.trim().trim('/')
        if (session.isEmpty()) return listOf(p, file).filter { it.isNotEmpty() }.joinToString("/")
        val day = session.substringBefore('_').let { if (it.length == 8) "${it.take(4)}-${it.substring(4, 6)}-${it.substring(6)}" else "recordings" }
        return listOf(p, day, session, file).filter { it.isNotEmpty() }.joinToString("/")
    }

    companion object {
        private const val PREFS = "settings"

        /**
         * Loaded once: reading decrypts two secrets (Keystore), too slow for every status refresh.
         * Not cached while a saved secret cannot be decrypted (Keystore briefly unavailable, e.g.
         * a worker started right after boot): that blank key would switch uploading off until restart.
         */
        @Volatile private var cached: CloudConfig? = null

        fun load(ctx: Context): CloudConfig = cached ?: read(ctx).also { c ->
            val s = SecretStore(ctx)
            if (!(c.accessKey.isEmpty() && s.unreadable("cloudAccessKey")) && !(c.secretKey.isEmpty() && s.unreadable("cloudSecretKey"))) cached = c
        }

        /** The "record to the cloud" switch on the streaming screens. */
        fun setEnabled(ctx: Context, on: Boolean): CloudConfig {
            val c = load(ctx).copy(enabled = on)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("cloudEnabled", on).apply()
            cached = c
            return c
        }

        private fun read(ctx: Context): CloudConfig {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val s = SecretStore(ctx)
            return CloudConfig(
                provider = Provider.of(p.getString("cloudProvider", null)),
                regionOrEndpoint = p.getString("cloudRegion", "") ?: "",
                bucket = p.getString("cloudBucket", "") ?: "",
                prefix = p.getString("cloudPrefix", "matchday") ?: "matchday",
                accessKey = s.get("cloudAccessKey"),
                secretKey = s.get("cloudSecretKey"),
                enabled = p.getBoolean("cloudEnabled", false),
                uploadWhen = UploadWhen.of(p.getString("cloudWhen", null)),
                keepLocal = p.getBoolean("cloudKeepLocal", false),
                segmentMinutes = p.getInt("cloudSegmentMin", 5),
                limitKbps = p.getInt("cloudLimitKbps", 0),
            )
        }

        fun save(ctx: Context, c: CloudConfig) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("cloudProvider", c.provider.key)
                .putString("cloudRegion", c.regionOrEndpoint.trim())
                .putString("cloudBucket", c.bucket.trim())
                .putString("cloudPrefix", c.prefix.trim())
                .putBoolean("cloudEnabled", c.enabled)
                .putString("cloudWhen", c.uploadWhen.key)
                .putBoolean("cloudKeepLocal", c.keepLocal)
                .putInt("cloudSegmentMin", c.segmentMinutes)
                .putInt("cloudLimitKbps", c.limitKbps)
                .apply()
            SecretStore(ctx).apply { put("cloudAccessKey", c.accessKey); put("cloudSecretKey", c.secretKey) }
            cached = c.copy(regionOrEndpoint = c.regionOrEndpoint.trim(), bucket = c.bucket.trim(), prefix = c.prefix.trim())
        }
    }
}
