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
 * Best-effort static analyzer that flags manifest-declared permissions the app's own
 * `classes*.dex` never seems to actually exercise, so a clone can safely strip them to
 * shrink its attack surface / reduce what the Play Store install prompt shows.
 *
 * Works by scanning every method/field/type reference in the app's own bytecode (call
 * targets, field accesses, `const-class`/`new-instance`/`check-cast`/`instance-of`) and
 * checking whether any referenced class is one known to require the permission. This is
 * deliberately conservative: a permission with no known API signature mapped below is
 * reported [UsageStatus.NOT_ANALYZED] rather than guessed at, and reflection-based API
 * access, native (JNI) code, and dynamically loaded dex/code are invisible to it - a
 * [UsageStatus.LIKELY_UNUSED] result is a strong hint to double-check, not a guarantee.
 */
object PermissionUsageAnalyzer {

    enum class UsageStatus { USED, LIKELY_UNUSED, NOT_ANALYZED }

    data class PermissionUsage(val permission: String, val status: UsageStatus)

    /**
     * Permissions with no entry here (near-universal ones like INTERNET/VIBRATE/WAKE_LOCK,
     * manifest-only ones like RECEIVE_BOOT_COMPLETED, or ones with no clean API signature)
     * are always reported [UsageStatus.NOT_ANALYZED], never guessed at.
     *
     * permission -> class-name prefixes (in `Lcom/pkg/Class;` dex form) whose presence anywhere signals real usage. */
    private val SIGNALS: Map<String, List<String>> = mapOf(
        "android.permission.CAMERA" to listOf("Landroid/hardware/Camera", "Landroid/hardware/camera2/"),
        "android.permission.RECORD_AUDIO" to listOf("Landroid/media/AudioRecord", "Landroid/media/MediaRecorder"),
        "android.permission.ACCESS_FINE_LOCATION" to listOf("Landroid/location/", "Lcom/google/android/gms/location/"),
        "android.permission.ACCESS_COARSE_LOCATION" to listOf("Landroid/location/", "Lcom/google/android/gms/location/"),
        "android.permission.ACCESS_BACKGROUND_LOCATION" to listOf("Landroid/location/", "Lcom/google/android/gms/location/"),
        "android.permission.READ_CONTACTS" to listOf("Landroid/provider/ContactsContract"),
        "android.permission.WRITE_CONTACTS" to listOf("Landroid/provider/ContactsContract"),
        "android.permission.GET_ACCOUNTS" to listOf("Landroid/accounts/AccountManager"),
        "android.permission.READ_SMS" to listOf("Landroid/telephony/SmsManager", "Landroid/provider/Telephony"),
        "android.permission.SEND_SMS" to listOf("Landroid/telephony/SmsManager"),
        "android.permission.RECEIVE_SMS" to listOf("Landroid/telephony/SmsManager", "Landroid/provider/Telephony"),
        "android.permission.READ_CALL_LOG" to listOf("Landroid/provider/CallLog"),
        "android.permission.WRITE_CALL_LOG" to listOf("Landroid/provider/CallLog"),
        "android.permission.CALL_PHONE" to listOf("Landroid/telephony/TelephonyManager", "Landroid/content/Intent"),
        "android.permission.READ_PHONE_STATE" to listOf("Landroid/telephony/TelephonyManager"),
        "android.permission.READ_PHONE_NUMBERS" to listOf("Landroid/telephony/TelephonyManager"),
        "android.permission.BLUETOOTH" to listOf("Landroid/bluetooth/"),
        "android.permission.BLUETOOTH_ADMIN" to listOf("Landroid/bluetooth/"),
        "android.permission.BLUETOOTH_CONNECT" to listOf("Landroid/bluetooth/"),
        "android.permission.BLUETOOTH_SCAN" to listOf("Landroid/bluetooth/"),
        "android.permission.NFC" to listOf("Landroid/nfc/"),
        "android.permission.READ_EXTERNAL_STORAGE" to listOf("Landroid/provider/MediaStore", "Landroid/os/Environment"),
        "android.permission.WRITE_EXTERNAL_STORAGE" to listOf("Landroid/provider/MediaStore", "Landroid/os/Environment"),
        "android.permission.READ_MEDIA_IMAGES" to listOf("Landroid/provider/MediaStore"),
        "android.permission.READ_MEDIA_VIDEO" to listOf("Landroid/provider/MediaStore"),
        "android.permission.READ_MEDIA_AUDIO" to listOf("Landroid/provider/MediaStore"),
        "android.permission.ACCESS_WIFI_STATE" to listOf("Landroid/net/wifi/"),
        "android.permission.CHANGE_WIFI_STATE" to listOf("Landroid/net/wifi/"),
        "android.permission.BODY_SENSORS" to listOf("Landroid/hardware/Sensor", "Landroid/hardware/SensorManager"),
        "android.permission.ACTIVITY_RECOGNITION" to listOf("Landroid/hardware/SensorManager", "Lcom/google/android/gms/location/ActivityRecognitionClient"),
        "android.permission.READ_CALENDAR" to listOf("Landroid/provider/CalendarContract"),
        "android.permission.WRITE_CALENDAR" to listOf("Landroid/provider/CalendarContract"),
        "android.permission.USE_BIOMETRIC" to listOf("Landroidx/biometric/", "Landroid/hardware/biometrics/"),
        "android.permission.USE_FINGERPRINT" to listOf("Landroidx/biometric/", "Landroid/hardware/fingerprint/"),
    )

    /** Analyzes the given dex files for usage signals of each declared permission. */
    fun analyze(declaredPermissions: Collection<String>, dexFiles: List<ByteArray>): List<PermissionUsage> {
        val hasAnalyzableCandidate = declaredPermissions.any { it in SIGNALS }
        if (!hasAnalyzableCandidate) return declaredPermissions.map { PermissionUsage(it, UsageStatus.NOT_ANALYZED) }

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

        return declaredPermissions.map { permission ->
            val signal = SIGNALS[permission]
            when {
                signal == null -> PermissionUsage(permission, UsageStatus.NOT_ANALYZED)
                referencedClasses.any { ref -> signal.any { prefix -> ref.startsWith(prefix) } } ->
                    PermissionUsage(permission, UsageStatus.USED)
                else -> PermissionUsage(permission, UsageStatus.LIKELY_UNUSED)
            }
        }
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
