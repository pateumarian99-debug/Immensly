package com.immensly.apk

import com.android.tools.smali.dexlib2.ReferenceType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction22c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

/**
 * Pre-clone compatibility scan: flags things in an app's own bytecode that commonly break,
 * or meaningfully change the behavior of, a cloned/re-signed/sideloaded copy - so the user
 * finds out *before* building a clone that's likely to misbehave, not after.
 *
 * This is a static best-effort heuristic over known API class names, exactly like
 * [PermissionUsageAnalyzer]; it cannot see reflection, native/JNI code, or dynamically
 * loaded code, so an app with no findings isn't guaranteed trouble-free, only that none of
 * the known risky APIs were found referenced.
 *
 * Deliberately excludes anything that would help a clone defeat an integrity check - it
 * only ever reports that a check exists, never a way around it.
 */
object HealthCheckAnalyzer {

    enum class Severity { INFO, WARNING }

    data class Finding(val severity: Severity, val title: String, val detail: String)

    private data class Signal(val prefixes: List<String>, val severity: Severity, val title: String, val detail: String)

    private val SIGNALS: List<Signal> = listOf(
        Signal(
            prefixes = listOf("Lcom/google/android/play/core/integrity/", "Lcom/google/android/gms/safetynet/"),
            severity = Severity.WARNING,
            title = "App integrity/attestation API detected",
            detail = "This app calls Play Integrity or SafetyNet to check whether it's running an unmodified " +
                "build signed by the original developer. A clone (always re-signed with a different key) is " +
                "very likely to fail this check and may refuse to run, or disable features that depend on it. " +
                "Immensly does not attempt to bypass these checks.",
        ),
        Signal(
            prefixes = listOf("Lcom/google/android/play/core/splitinstall/", "Lcom/google/android/play/core/ktx/"),
            severity = Severity.WARNING,
            title = "On-demand feature delivery (Play Core) detected",
            detail = "This app downloads some of its own code or assets on demand through the Google Play " +
                "Store. Anything delivered that way may be missing or fail to download in a sideloaded clone.",
        ),
        Signal(
            prefixes = listOf("Lcom/android/vending/billing/", "Lcom/android/billingclient/api/"),
            severity = Severity.WARNING,
            title = "Google Play Billing detected",
            detail = "This app sells in-app purchases or subscriptions via Google Play. Purchases made inside " +
                "the clone belong to the clone's own package name and will not share entitlements or history " +
                "with the original app.",
        ),
        Signal(
            prefixes = listOf("Landroid/content/pm/Signature;", "Landroid/content/pm/SigningInfo;"),
            severity = Severity.WARNING,
            title = "APK signature read at runtime",
            detail = "This app reads its own signing certificate, commonly to verify it hasn't been modified or " +
                "re-signed. Since every clone is re-signed with Immensly's own key, this app may be able to " +
                "detect the clone and refuse to run or disable features.",
        ),
        Signal(
            prefixes = listOf("Lcom/scottyab/rootbeer/", "Leu/chainfire/libsuperuser/", "Lcom/noshufou/android/su/"),
            severity = Severity.INFO,
            title = "Root-detection library referenced",
            detail = "This app bundles a known root-detection library. This doesn't affect cloning directly, " +
                "but the app may behave differently (or refuse to run) on a rooted device, clone or not.",
        ),
        Signal(
            prefixes = listOf("Lcom/google/firebase/appcheck/"),
            severity = Severity.INFO,
            title = "Firebase App Check referenced",
            detail = "This app uses Firebase App Check to verify requests come from an unmodified, genuine " +
                "install. A clone may be rejected by the app's backend even if the app itself runs fine.",
        ),
    )

    /** Finds which [SIGNALS] are referenced anywhere in the app's own dex, plus general dex-structure info. */
    fun analyze(dexFiles: List<ByteArray>): List<Finding> {
        val referencedClasses: Set<String> = HashSet<String>().apply {
            for (bytes in dexFiles) {
                val dexFile = DexBackedDexFile(null, bytes)
                for (classDef in dexFile.classes) {
                    for (method in classDef.methods) {
                        val instructions = method.implementation?.instructions ?: continue
                        for (instruction in instructions) {
                            collectDefiningClass(instruction)?.let { add(it) }
                        }
                    }
                }
            }
        }

        val findings = mutableListOf<Finding>()
        for (signal in SIGNALS) {
            if (referencedClasses.any { ref -> signal.prefixes.any { prefix -> ref.startsWith(prefix) } }) {
                findings += Finding(signal.severity, signal.title, signal.detail)
            }
        }

        if (dexFiles.size > 1) {
            findings += Finding(
                Severity.INFO,
                "Multidex app (${dexFiles.size} dex files)",
                "This app is split across multiple dex files. Immensly adds its own hook code as one more " +
                    "dex file alongside these, which Android loads automatically - no multidex library needed.",
            )
        }

        return findings
    }

    private fun collectDefiningClass(instruction: Instruction): String? = when {
        instruction is Instruction35c && instruction.referenceType == ReferenceType.METHOD ->
            (instruction.reference as MethodReference).definingClass
        instruction is Instruction3rc && instruction.referenceType == ReferenceType.METHOD ->
            (instruction.reference as MethodReference).definingClass
        instruction is Instruction22c && instruction.referenceType == ReferenceType.FIELD ->
            (instruction.reference as FieldReference).definingClass
        instruction is Instruction21c && instruction.referenceType == ReferenceType.FIELD ->
            (instruction.reference as FieldReference).definingClass
        instruction is Instruction21c && instruction.referenceType == ReferenceType.TYPE ->
            (instruction.reference as TypeReference).type
        else -> null
    }
}
