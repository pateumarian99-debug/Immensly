package com.immensly.dex

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.ReferenceType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction3rc
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool

/**
 * Generic engine for redirecting well-known method call-sites in an app's own classes*.dex
 * to a matching static wrapper method on an injected hook class, so the app observes
 * different behavior (a fake value, a no-op, a synthesized callback, ...) without any of
 * its own bytecode being otherwise touched.
 *
 * Built on dexlib2 (the library behind baksmali/smali/apktool), not a hand-written binary
 * dex editor: dex string/type/proto/method tables must stay sorted, and every reference
 * into them re-indexed consistently on any change (unlike AXML's append-only string pool).
 * dexlib2's pool writer already does this correctly; reimplementing it would just add risk.
 *
 * Only redirects calls whose register layout is unchanged by the substitution: an instance
 * call becomes a static call taking the same receiver as an explicit first argument (same
 * register list, only the opcode class and method reference change), or a static call
 * becomes another static call with an identical signature. No instruction is inserted or
 * removed, so branch offsets and try/catch ranges never need recomputing. This is why every
 * [Target]'s wrapper must have the exact same parameter/return shape as the call it replaces.
 *
 * Used by [com.immensly.dex.IdentitySpoofRedirector] (device-identifier spoofing) and
 * [com.immensly.dex.FakeLocationRedirector] (fake GPS); add a new redirector object with its
 * own target list for any future "replace this exact API call with a hook method" feature
 * instead of writing a new dexlib2 pipeline from scratch.
 */
object DexCallSiteRedirector {

    /** One method call-site to redirect, and the static hook method that replaces it. */
    data class Target(
        val definingClass: String,
        val name: String,
        val parameterTypes: List<String>,
        val returnType: String,
        /** Fully qualified, e.g. `Lcom/immensly/hook/IdentitySpoof;`. */
        val wrapperClass: String,
        val wrapperName: String,
        /** True if the original call was already static (so no implicit receiver argument is prepended). */
        val wrapperIsStaticAlready: Boolean,
    )

    /** Returns the patched dex bytes, or the original bytes unchanged if nothing in [targets] matched. */
    fun redirect(dexBytes: ByteArray, targets: List<Target>): ByteArray {
        if (targets.isEmpty()) return dexBytes
        val dexFile = DexBackedDexFile(null, dexBytes)

        fun matchTarget(ref: MethodReference): Target? = targets.firstOrNull { t ->
            t.definingClass == ref.definingClass && t.name == ref.name &&
                t.returnType == ref.returnType && t.parameterTypes == ref.parameterTypes
        }

        fun referenceOf(instruction: Instruction): MethodReference? = when {
            instruction is Instruction35c && instruction.referenceType == ReferenceType.METHOD -> instruction.reference as MethodReference
            instruction is Instruction3rc && instruction.referenceType == ReferenceType.METHOD -> instruction.reference as MethodReference
            else -> null
        }

        // DexRewriter wraps everything lazily - nothing is actually visited until the
        // result is consumed (e.g. by DexPool.writeTo). Scan eagerly first so we can
        // skip the full rewrite+re-serialize when this dex has no matching call-sites.
        val hasMatch = dexFile.classes.any { classDef ->
            classDef.methods.any { method ->
                method.implementation?.instructions?.any { instruction ->
                    referenceOf(instruction)?.let { matchTarget(it) != null } ?: false
                } ?: false
            }
        }
        if (!hasMatch) return dexBytes

        fun wrapperReference(target: Target): MethodReference {
            val params = if (target.wrapperIsStaticAlready) target.parameterTypes else listOf(target.definingClass) + target.parameterTypes
            return ImmutableMethodReference(target.wrapperClass, target.wrapperName, params, target.returnType)
        }

        val instructionRewriter = Rewriter<Instruction> { instruction ->
            val target = referenceOf(instruction)?.let { matchTarget(it) }
            when {
                target == null -> instruction
                instruction is Instruction35c -> ImmutableInstruction35c(
                    Opcode.INVOKE_STATIC,
                    instruction.registerCount,
                    instruction.registerC, instruction.registerD, instruction.registerE,
                    instruction.registerF, instruction.registerG,
                    wrapperReference(target),
                )
                instruction is Instruction3rc -> ImmutableInstruction3rc(
                    Opcode.INVOKE_STATIC_RANGE,
                    instruction.startRegister, instruction.registerCount,
                    wrapperReference(target),
                )
                else -> instruction
            }
        }

        val module = object : RewriterModule() {
            override fun getInstructionRewriter(rewriters: Rewriters): Rewriter<Instruction> = instructionRewriter
        }
        val rewritten: DexFile = DexRewriter(module).dexFileRewriter.rewrite(dexFile)

        val store = MemoryDataStore()
        DexPool.writeTo(store, rewritten)
        return store.getData()
    }
}
