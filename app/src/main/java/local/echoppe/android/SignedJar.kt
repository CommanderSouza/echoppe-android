package local.echoppe.android

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.jar.JarFile

/** Reads the index of an F-Droid repository, which comes in a JAR signed by its owner. After JarIndexVerifier of F-Droid's index library. */
internal object SignedJar {
    class Read(val text: String, val fingerprint: String)

    /** Signed by nobody, by somebody else, or not in the way that F-Droid does. */
    class BadSignatureException(message: String) : IOException(message)

    /** Reads no more than [limit]. [strong] refuses the weak hashes that Java let pass for long. The old index of small repositories may still have them. */
    fun read(file: File, entry: String, expected: String?, limit: Long = 1L shl 20, strong: Boolean = true): Read = try {
        JarFile(file, true).use { jar ->
            val one = jar.getJarEntry(entry) ?: throw BadSignatureException("No $entry")
            if (strong) {
                val names = one.attributes?.keys.orEmpty().map { it.toString().uppercase() }
                if (names.none { it.startsWith("SHA-256-DIGEST") || it.startsWith("SHA-384-DIGEST") || it.startsWith("SHA-512-DIGEST") }) throw BadSignatureException("Weak hash")
            }
            // The signature is checked while reading, and known at the end.
            val text = jar.getInputStream(one).use { it.readNBytes(limit.toInt() + 1) }.also { if (it.size > limit) throw WrongFileException("Too long an index") }.decodeToString()
            val certificate = one.codeSigners?.singleOrNull()?.signerCertPath?.certificates?.singleOrNull() ?: throw BadSignatureException("Not signed by one")
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.encoded).hex()
            if (expected != null && fingerprint != expected) throw BadSignatureException("Signed by $fingerprint")
            Read(text, fingerprint)
        }
    } catch (e: SecurityException) {
        throw BadSignatureException(e.message.orEmpty())
    }
}
