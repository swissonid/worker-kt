package dev.gwunderlabs.workerkt

import kotlinx.coroutines.flow.Flow

public enum class DigestAlgorithm(internal val value: String) {
    MD5("MD5"), SHA1("SHA-1"), SHA256("SHA-256"), SHA384("SHA-384"), SHA512("SHA-512")
}

/** Hashes data as it arrives, without holding it in memory. */
public class DigestStream(algorithm: DigestAlgorithm) {
    private val raw: dynamic = JsCrypto.DigestStream(algorithm.value)
    private val writer: dynamic = raw.getWriter()

    public suspend fun write(bytes: ByteArray) { awaitJs<Unit>(writer.write(bytes.toUint8Array())) }

    /** The hash of everything written. Nothing can be written after this. */
    public suspend fun finish(): ByteArray {
        awaitJs<Unit>(writer.close())
        return jsToByteArray(awaitJs<dynamic>(raw.digest))
    }
}

/** Reads the stream to its end and returns its hash. */
public suspend fun ReadableStream.digest(algorithm: DigestAlgorithm): ByteArray {
    val digest: dynamic = JsCrypto.DigestStream(algorithm.value)
    awaitJs<Unit>(asDynamic().pipeTo(digest))
    return jsToByteArray(awaitJs<dynamic>(digest.digest))
}

/** Collects the flow and returns the hash of its chunks. */
public suspend fun Flow<ByteArray>.digest(algorithm: DigestAlgorithm): ByteArray {
    val stream = DigestStream(algorithm)
    collect { stream.write(it) }
    return stream.finish()
}

@JsName("crypto")
private external object JsCrypto {
    class DigestStream(algorithm: String)
}
