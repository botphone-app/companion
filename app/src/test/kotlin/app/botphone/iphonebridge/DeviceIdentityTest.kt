package app.botphone.iphonebridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class DeviceIdentityTest {
    private class JvmKey : IdentityKey {
        private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        override fun publicKeyB64(): String = Base64.getEncoder().encodeToString(kp.public.encoded)
        override fun sign(message: ByteArray): String = Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").apply { initSign(kp.private); update(message) }.sign())
    }

    private fun verifies(keyB64: String, proofB64: String, msg: ByteArray): Boolean {
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(keyB64)))
        return Signature.getInstance("SHA256withECDSA").apply { initVerify(pub); update(msg) }.verify(Base64.getDecoder().decode(proofB64))
    }

    @Test fun theLinkRequestCarriesThePublicKeyAndTheClaimASignatureOverTheRequestId() {
        val k = JvmKey()
        val start = JSONObject(LinkSignIn.startBody("c".repeat(43), "Pixel", k))
        assertEquals(k.publicKeyB64(), start.getString("device_key"))
        val claim = JSONObject(LinkSignIn.claimBody("v".repeat(50), "lr_abc123", k))
        assertTrue(verifies(start.getString("device_key"), claim.getString("key_proof"), "botphone-link-v1:lr_abc123".toByteArray()))
        assertFalse(verifies(start.getString("device_key"), claim.getString("key_proof"), "botphone-link-v1:lr_other".toByteArray()))
        assertFalse(claim.toString().contains("private"))
    }

    @Test fun withoutAKeyNothingIdentifyingIsSent() {
        assertFalse(JSONObject(LinkSignIn.startBody("c".repeat(43), "x")).has("device_key"))
        assertFalse(JSONObject(LinkSignIn.claimBody("v".repeat(50), "lr_abc", null)).has("key_proof"))
        assertFalse(JSONObject(Pairing.pairBody("ABCD2345", "x")).has("device_key"))
    }

    @Test fun thePairingProofIsOverTheCodeTheControlPlaneNormalises() {
        val k = JvmKey()
        val j = JSONObject(Pairing.pairBody(" abcd-2345 ", "Pixel", k))
        assertTrue(verifies(j.getString("device_key"), j.getString("key_proof"), "botphone-pair-v1:ABCD2345".toByteArray()))
    }

    @Test fun theUnlinkConfirmationSaysWhatItDoesAndTheLinkIsFarFromTheUnlockLink() {
        assertTrue(UnlinkConfirm.MESSAGE.contains("bots lose access") && UnlinkConfirm.MESSAGE.contains("7 days"))
        assertTrue(UnlinkConfirm.GAP_DP >= 200)
        val src = java.io.File("src/main/kotlin/app/botphone/iphonebridge/UseThisPhoneActivity.kt").readText()
        val ready = src.substringAfter("private fun renderReady()").substringBefore("private fun chooseAutofill")
        assertTrue(ready.indexOf("Unlock after a remote wake") < ready.indexOf("UnlinkConfirm.GAP_DP"))
        assertTrue(ready.indexOf("UnlinkConfirm.GAP_DP") < ready.indexOf("Unlink this phone"))
        assertTrue(ready.contains("confirmUnlink()") && !ready.contains("{ unlink() }"))
        assertTrue(src.contains("setPositiveButton(UnlinkConfirm.YES) { _, _ -> unlink() }"))
    }
}
