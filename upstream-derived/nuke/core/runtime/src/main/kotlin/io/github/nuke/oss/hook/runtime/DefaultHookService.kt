package io.github.nuke.oss.hook.runtime

import io.github.nuke.oss.common.closeAll
import io.github.nuke.oss.hook.api.*
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class TargetSnapshot(val target: String, val subscriptions: Int, val inFlight: Int)

// One backend attachment per target; callbacks run against immutable subscription snapshots.
class DefaultHookService(
    private val backend: HookBackend,
    private val failureSink: HookFailureSink = HookFailureSink {},
) : HookService, AutoCloseable {
    private val lock = Any()
    private val targets = LinkedHashMap<Executable, TargetEntry>()
    private var closed = false
    private val sinkFailures = AtomicInteger()

    val diagnosticSinkFailures: Int get() = sinkFailures.get()

    override fun install(owner: HookOwner, target: Executable, spec: HookSpec): HookHandle = synchronized(lock) {
        check(!closed) { "Hook service is closed" }
        require(!Modifier.isAbstract(target.modifiers)) { "Abstract targets have no implementation" }
        if (target is Constructor<*>) {
            require(spec.before == null) { "Constructors only support successful after observation" }
            requireAvailable(target, HookCapability.CONSTRUCTOR_OBSERVE_AFTER)
        } else {
            requireAvailable(target, HookCapability.METHOD_BEFORE_AFTER)
        }
        spec.requiredCapabilities.forEach { requireAvailable(target, it) }
        val key = SubscriptionKey(owner, spec.id)
        val entry = targets[target] ?: TargetEntry(target).also {
            // Do not publish a successful registration if backend installation fails.
            it.binding = backend.attach(target, it)
            targets[target] = it
        }
        require(entry.subscriptions.none { it.key == key }) { "Duplicate Hook subscription: $key" }
        entry.subscriptions = (entry.subscriptions + Subscription(key, spec)).sortedWith(
            compareByDescending<Subscription> { it.spec.priority }
                .thenBy { it.key.owner.featureId }
                .thenBy { it.key.owner.generationId }
                .thenBy { it.key.id },
        )
        object : HookHandle {
            override val id = spec.id
            override val owner = owner
            private val released = AtomicBoolean()
            override fun close() {
                if (!released.compareAndSet(false, true)) return
                synchronized(lock) {
                    entry.subscriptions = entry.subscriptions.filterNot { it.key == key }
                }
            }
        }
    }

    fun snapshot(): List<TargetSnapshot> = synchronized(lock) {
        targets.values.map { TargetSnapshot(it.target.toString(), it.subscriptions.size, it.calls.get()) }
    }

    override fun close() {
        val bindings = synchronized(lock) {
            if (closed) return
            closed = true
            targets.values.forEach { it.subscriptions = emptyList() }
            targets.values.map { entry -> AutoCloseable { entry.binding.retire() } }
        }
        bindings.asReversed().closeAll()
    }

    private fun requireAvailable(target: Executable, capability: HookCapability) {
        val support = backend.support(target, capability)
        require(support.level == SupportLevel.AVAILABLE) {
            "${backend.id}: $capability is ${support.level}: ${support.reason.orEmpty()}"
        }
    }

    private data class SubscriptionKey(val owner: HookOwner, val id: String)
    private data class Subscription(val key: SubscriptionKey, val spec: HookSpec)

    private inner class TargetEntry(val target: Executable) : BackendCallbacks {
        lateinit var binding: BackendBinding
        @Volatile var subscriptions: List<Subscription> = emptyList()
        val calls = AtomicInteger()
        val isConstructor: Boolean = target is Constructor<*>
        val parameterTypes: Array<Class<*>> = target.parameterTypes
        val boxedParameterTypes: Array<Class<*>> = Array(parameterTypes.size) { CallValidation.boxedType(parameterTypes[it]) }
        val returnType: Class<*>? = (target as? java.lang.reflect.Method)?.returnType
        val boxedReturnType: Class<*>? = returnType?.let(CallValidation::boxedType)
        val capabilities = HookCapability.entries.associateWith { backend.support(target, it) }
        val canRewriteArgs = capabilities.getValue(HookCapability.ARGUMENT_REWRITE).level == SupportLevel.AVAILABLE
        val canEarlyReturn = capabilities.getValue(HookCapability.EARLY_RETURN).level == SupportLevel.AVAILABLE
        val canRewriteOutcome = capabilities.getValue(HookCapability.OUTCOME_REWRITE).level == SupportLevel.AVAILABLE

        override fun enter(frame: BackendFrame): InvocationToken {
            require(frame.target == target)
            check(frame.state == CallState.Pending) { "Backend entered a completed call" }
            CallValidation.arguments(target, parameterTypes, boxedParameterTypes, frame.arguments)
            val token = Token(this, frame)
            calls.incrementAndGet()
            try {
                val snapshot = subscriptions
                val size = snapshot.size
                if (size == 0) return token
                var hasAfter = false
                for (index in 0 until size) {
                    val subscription = snapshot[index]
                    token.recordEntered(subscription, size)
                    if (subscription.spec.after != null) hasAfter = true
                    val before = subscription.spec.before
                    if (before != null) {
                        val view = BeforeView(token)
                        protectedBefore(subscription, token, view, before)
                    }
                    if (frame.state is CallState.Completed) break
                }
                if (hasAfter && frame.arguments.isNotEmpty()) {
                    token.submittedArguments = frame.arguments.copyOf()
                }
                return token
            } catch (error: Throwable) {
                calls.decrementAndGet()
                throw error
            }
        }

        override fun exit(frame: BackendFrame, token: InvocationToken) {
            val invocation = token as? Token ?: error("Foreign invocation token")
            check(invocation.entry === this && invocation.frame === frame) { "Mismatched invocation token" }
            check(invocation.thread === Thread.currentThread()) { "Call crossed threads" }
            check(!invocation.finished) { "Call already finished" }
            invocation.finished = true
            try {
                check(frame.state is CallState.Completed) { "Backend exited without an outcome" }
                val failedConstructor = isConstructor &&
                    (frame.state as CallState.Completed).outcome is CallOutcome.Thrown
                if (!failedConstructor) {
                    val list = invocation.enteredList
                    if (list != null) {
                        for (index in list.size - 1 downTo 0) {
                            val subscription = list[index]
                            val after = subscription.spec.after ?: continue
                            val view = AfterView(invocation)
                            protectedAfter(subscription, invocation, view, after)
                        }
                    } else {
                        val single = invocation.enteredSingle
                        val after = single?.spec?.after
                        if (single != null && after != null) {
                            val view = AfterView(invocation)
                            protectedAfter(single, invocation, view, after)
                        }
                    }
                }
            } finally {
                calls.decrementAndGet()
            }
        }

        private fun protectedBefore(
            subscription: Subscription,
            token: Token,
            view: BeforeView,
            callback: (BeforeCall) -> Unit,
        ) {
            val savedState = token.frame.state
            try {
                callback(view)
            } catch (error: Throwable) {
                view.savedArguments?.let { token.frame.arguments = it }
                token.frame.state = savedState
                reportCallbackError(subscription, "before", error)
            } finally {
                view.invalidate()
            }
        }

        private fun protectedAfter(
            subscription: Subscription,
            token: Token,
            view: AfterView,
            callback: (AfterCall) -> Unit,
        ) {
            val savedState = token.frame.state
            try {
                callback(view)
            } catch (error: Throwable) {
                token.frame.state = savedState
                reportCallbackError(subscription, "after", error)
            } finally {
                view.invalidate()
            }
        }

        private fun reportCallbackError(subscription: Subscription, phase: String, error: Throwable) {
            error.rethrowIfFatal()
            val failure = HookFailure(subscription.key.owner, subscription.key.id, target, phase, error)
            try {
                failureSink.report(failure)
            } catch (sinkError: Throwable) {
                sinkError.rethrowIfFatal()
                sinkFailures.incrementAndGet()
            }
        }
    }

    private inner class Token(val entry: TargetEntry, val frame: BackendFrame) : InvocationToken {
        val thread: Thread = Thread.currentThread()
        var enteredSingle: Subscription? = null
        var enteredList: ArrayList<Subscription>? = null
        var submittedArguments: Array<Any?> = BackendFrame.EMPTY_ARGUMENTS
        var finished: Boolean = false

        fun recordEntered(subscription: Subscription, capacityHint: Int) {
            val list = enteredList
            if (list != null) {
                list.add(subscription)
                return
            }
            val single = enteredSingle
            if (single == null) {
                enteredSingle = subscription
            } else {
                val created = ArrayList<Subscription>(capacityHint)
                created.add(single)
                created.add(subscription)
                enteredSingle = null
                enteredList = created
            }
        }
    }

    private abstract inner class ViewGuard(val token: Token) {
        private var valid = true
        fun invalidate() { valid = false }
        fun checkValid() {
            if (!valid || token.thread !== Thread.currentThread()) {
                throw IllegalStateException("Hook frame is no longer valid on this thread")
            }
        }
        fun requireCapability(available: Boolean, capability: HookCapability) {
            checkValid()
            if (!available) throw IllegalStateException("${backend.id} does not provide $capability")
        }
    }

    private inner class BeforeView(token: Token) : ViewGuard(token), BeforeCall {
        var savedArguments: Array<Any?>? = null
        override val target: Executable get() { checkValid(); return token.frame.target }
        override val receiver: Any? get() { checkValid(); return token.frame.receiver }
        override val argumentCount: Int get() { checkValid(); return token.frame.arguments.size }
        override fun argument(index: Int): Any? { checkValid(); return token.frame.arguments[index] }
        override fun setArgument(index: Int, value: Any?) {
            val entry = token.entry
            requireCapability(entry.canRewriteArgs, HookCapability.ARGUMENT_REWRITE)
            CallValidation.argument(entry.isConstructor, entry.parameterTypes, entry.boxedParameterTypes, index, value)
            if (savedArguments == null) savedArguments = token.frame.arguments.copyOf()
            token.frame.arguments[index] = value
        }
        override fun returnEarly(value: Any?) {
            val entry = token.entry
            requireCapability(entry.canEarlyReturn, HookCapability.EARLY_RETURN)
            CallValidation.returned(entry.isConstructor, entry.returnType, entry.boxedReturnType, value)
            token.frame.state = CallState.Completed(CallOutcome.Returned(value))
        }
        override fun throwEarly(error: Throwable) {
            val entry = token.entry
            requireCapability(entry.canEarlyReturn, HookCapability.EARLY_RETURN)
            check(!entry.isConstructor) { "Constructors are observe-only" }
            token.frame.state = CallState.Completed(CallOutcome.Thrown(error))
        }
    }

    private inner class AfterView(token: Token) : ViewGuard(token), AfterCall {
        override val target: Executable get() { checkValid(); return token.frame.target }
        override val receiver: Any? get() { checkValid(); return token.frame.receiver }
        override val outcome: CallOutcome get() {
            checkValid()
            return (token.frame.state as CallState.Completed).outcome
        }
        override fun argument(index: Int): Any? { checkValid(); return token.submittedArguments[index] }
        override fun returnValue(value: Any?) {
            val entry = token.entry
            requireCapability(entry.canRewriteOutcome, HookCapability.OUTCOME_REWRITE)
            CallValidation.returned(entry.isConstructor, entry.returnType, entry.boxedReturnType, value)
            token.frame.state = CallState.Completed(CallOutcome.Returned(value))
        }
        override fun throwError(error: Throwable) {
            val entry = token.entry
            requireCapability(entry.canRewriteOutcome, HookCapability.OUTCOME_REWRITE)
            check(!entry.isConstructor) { "Constructors are observe-only" }
            token.frame.state = CallState.Completed(CallOutcome.Thrown(error))
        }
    }
}
