package com.immensly.signing

import com.android.apksig.ApkSigner
import java.io.File

/** Signs an (unsigned, already content-final) APK with v1+v2+v3 signature schemes. */
object ApkSigningHelper {
    fun sign(inputApk: File, outputApk: File, identity: SigningIdentity) {
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "immensly",
            identity.privateKey,
            listOf(identity.certificate),
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }
}
