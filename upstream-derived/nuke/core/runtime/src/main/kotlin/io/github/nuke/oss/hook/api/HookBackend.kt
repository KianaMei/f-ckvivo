package io.github.nuke.oss.hook.api

import java.lang.reflect.Executable

// Adapter-only mutable frame; no framework object is exposed by this type.
class BackendFrame private constructor(
    val target: Executable,
    var receiver: Any?,
    arguments: Array<Any?>,
    copyArguments: Boolean,
) {
    constructor(target: Executable, receiver: Any?, arguments: Array<Any?>) :
        this(target, receiver, arguments, copyArguments = true)

    var arguments: Array<Any?> = when {
        arguments.isEmpty() -> EMPTY_ARGUMENTS
        copyArguments -> arguments.copyOf()
        else -> arguments
    }
    var state: CallState = CallState.Pending

    companion object {
        val EMPTY_ARGUMENTS: Array<Any?> = emptyArray()

        fun fromList(target: Executable, receiver: Any?, arguments: List<Any?>): BackendFrame {
            val array = if (arguments.isEmpty()) EMPTY_ARGUMENTS else arguments.toTypedArray()
            return BackendFrame(target, receiver, array, copyArguments = false)
        }
    }
}

interface InvocationToken

interface BackendCallbacks {
    fun enter(frame: BackendFrame): InvocationToken
    fun exit(frame: BackendFrame, token: InvocationToken)
}

interface BackendBinding {
    // Only call during backend shutdown. Logical subscriptions are managed separately.
    fun retire()
}

interface HookBackend {
    val id: String
    fun support(target: Executable, capability: HookCapability): CapabilitySupport
    fun attach(target: Executable, callbacks: BackendCallbacks): BackendBinding
}

class BackendUnavailableException(val backendId: String, reason: String) :
    UnsupportedOperationException("$backendId: $reason")

// Reserved backends fail explicitly; they never simulate successful installation.
abstract class ReservedHookBackend(final override val id: String, private val reason: String) : HookBackend {
    final override fun support(target: Executable, capability: HookCapability) =
        CapabilitySupport(SupportLevel.UNAVAILABLE, reason)

    final override fun attach(target: Executable, callbacks: BackendCallbacks): BackendBinding =
        throw BackendUnavailableException(id, reason)
}
