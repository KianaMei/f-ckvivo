package io.github.nuke.oss.hook.runtime

import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.Method

internal object CallValidation {
    fun boxedType(type: Class<*>): Class<*> = when (type) {
        Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
        Byte::class.javaPrimitiveType -> Byte::class.javaObjectType
        Char::class.javaPrimitiveType -> Char::class.javaObjectType
        Short::class.javaPrimitiveType -> Short::class.javaObjectType
        Int::class.javaPrimitiveType -> Int::class.javaObjectType
        Long::class.javaPrimitiveType -> Long::class.javaObjectType
        Float::class.javaPrimitiveType -> Float::class.javaObjectType
        Double::class.javaPrimitiveType -> Double::class.javaObjectType
        else -> type
    }

    fun arguments(target: Executable, arguments: Array<Any?>) {
        val types = target.parameterTypes
        require(arguments.size == types.size) { "Argument count does not match $target" }
        for (index in types.indices) value(types[index], boxedType(types[index]), arguments[index])
    }

    fun arguments(
        target: Executable,
        parameterTypes: Array<Class<*>>,
        boxedTypes: Array<Class<*>>,
        arguments: Array<Any?>,
    ) {
        require(arguments.size == parameterTypes.size) { "Argument count does not match $target" }
        for (index in parameterTypes.indices) {
            value(parameterTypes[index], boxedTypes[index], arguments[index])
        }
    }

    fun returned(target: Executable, result: Any?) {
        require(target is Method) { "Constructors are observe-only" }
        val ret = target.returnType
        if (ret == Void.TYPE) require(result == null) { "void must return null" }
        else value(ret, boxedType(ret), result)
    }

    fun returned(isConstructor: Boolean, returnType: Class<*>?, boxedReturnType: Class<*>?, result: Any?) {
        require(!isConstructor && returnType != null && boxedReturnType != null) { "Constructors are observe-only" }
        if (returnType == Void.TYPE) require(result == null) { "void must return null" }
        else value(returnType, boxedReturnType, result)
    }

    fun argument(target: Executable, index: Int, argument: Any?) {
        require(target !is Constructor<*>) { "Constructors are observe-only" }
        val type = target.parameterTypes[index]
        value(type, boxedType(type), argument)
    }

    fun argument(
        isConstructor: Boolean,
        parameterTypes: Array<Class<*>>,
        boxedTypes: Array<Class<*>>,
        index: Int,
        argument: Any?,
    ) {
        require(!isConstructor) { "Constructors are observe-only" }
        value(parameterTypes[index], boxedTypes[index], argument)
    }

    private fun value(type: Class<*>, boxed: Class<*>, value: Any?) {
        val valid = if (value == null) !type.isPrimitive else boxed.isInstance(value)
        if (!valid) throw IllegalArgumentException("Value is incompatible with ${type.name}")
    }
}

@Suppress("DEPRECATION")
internal fun Throwable.rethrowIfFatal() {
    if (this is VirtualMachineError || this is ThreadDeath || this is LinkageError) throw this
}
