package com.hermes.chat.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Il feed OTA è accettato solo se la firma corrisponde: il formato firmato dal
 * workflow e quello verificato dal client devono essere LO STESSO byte. Il workflow
 * firma con:
 *
 *   printf 'hermeschat-update-v1\n%s\n%s\n%s\n%s\n%s' CODE NAME URL SIZE SHA \
 *     | openssl dgst -sha256 -sign key | base64 -w0
 *
 * (release.yml, step "Write and sign the same-repo update feed"). Qui si blocca
 * quel contratto: se uno dei due cambia formato, le release smettono di arrivare
 * agli aggiornamenti e nessuno se ne accorge finché l'utente non aggiorna.
 */
class UpdateReleaseSignerTest {

    private val release = AppUpdateRelease(
        versionCode = 154L,
        versionName = "0.1.0-gh154",
        tagName = "hermeschat-154",
        apkUrl = "https://github.com/kleaghub/HermesChat/releases/download/hermeschat-154/HermesChat-154.apk",
        assetSize = 9_876_543L,
        sha256 = "3f2a9c0d4e5b6a778899aabbccddeeff00112233445566778899aabbccddeeff",
    )

    /** Il byte-per-byte che `printf` del workflow passa a openssl. */
    private fun workflowCanonical(): String =
        listOf(
            "hermeschat-update-v1",
            "154",
            "0.1.0-gh154",
            release.apkUrl,
            "9876543",
            release.sha256,
        ).joinToString("\n")

    private fun keyPair() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    /** La chiave pubblica del client in formato SPKI/base64 (come RELEASE_SIGNING_PUBLIC_KEY_SPKI_B64). */
    private fun spkiB64(key: java.security.PublicKey) = Base64.getEncoder().encodeToString(key.encoded)

    private fun sign(privateKey: java.security.PrivateKey, payload: String): String {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(privateKey)
        s.update(payload.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(s.sign())
    }

    @Test
    fun `canonical manifest is exactly what the release workflow printf's`() {
        val canonical = UpdateReleaseSigner.canonicalManifest(release)
        assertEquals(workflowCanonical(), canonical)
        // printf non emette un newline finale: un \n in più = firma diversa.
        assertFalse(canonical.endsWith("\n"))
        assertEquals(5, canonical.count { it == '\n' })
    }

    @Test
    fun `a manifest signed by the private key verifies in the client`() {
        val kp = keyPair()
        val signed = release.copy(signature = sign(kp.private, workflowCanonical()))
        assertNull(UpdateReleaseSigner.verifyRelease(signed, spkiB64(kp.public)))
    }

    @Test
    fun `a wrong key or a tampered field is refused`() {
        val signer = keyPair()
        val other = keyPair()
        val signed = release.copy(signature = sign(signer.private, workflowCanonical()))
        assertNotNull(UpdateReleaseSigner.verifyRelease(signed, spkiB64(other.public)))
        val tampered = signed.copy(apkUrl = signed.apkUrl.replace("-154.apk", "-155.apk"))
        assertNotNull(UpdateReleaseSigner.verifyRelease(tampered, spkiB64(signer.public)))
        val wrongSize = signed.copy(assetSize = signed.assetSize + 1)
        assertNotNull(UpdateReleaseSigner.verifyRelease(wrongSize, spkiB64(signer.public)))
    }

    @Test
    fun `sha256 case does not change the signed bytes`() = run {
        // sha256sum produce minuscolo; se un feed arrivasse maiiuscole il client
        // normalizza: la stessa release non deve risultare "firma non valida".
        val upper = release.copy(sha256 = release.sha256.uppercase())
        assertEquals(workflowCanonical(), UpdateReleaseSigner.canonicalManifest(upper))
    }

    @Test
    fun `unsigned or incomplete releases are refused before any download`() {
        assertNotNull(UpdateReleaseSigner.verifyRelease(release.copy(signature = "")))
        assertNotNull(UpdateReleaseSigner.verifyRelease(release.copy(signature = "not-base64!!")))
        assertNotNull(UpdateReleaseSigner.verifyRelease(release.copy(sha256 = "")))
        assertNotNull(UpdateReleaseSigner.verifyRelease(release.copy(assetSize = 0L)))
        assertTrue(UpdateReleaseSigner.RELEASE_SIGNING_PUBLIC_KEY_SPKI_B64.isNotBlank())
    }
}
