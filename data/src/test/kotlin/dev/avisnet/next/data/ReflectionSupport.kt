package dev.avisnet.next.data

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.coroutines.Continuation

// Support for the reflection guards (plain Java reflection: there is no kotlin-reflect in the build).
//
// What this technique can and cannot see (see the plan, "Guardie per reflection"):
// - `KClass.sealedSubclasses` throws KotlinReflectionNotSupportedError without kotlin-reflect, so the
//   subtypes of a sealed interface are read from `Class.permittedSubclasses` (JDK 17, class-file
//   target 17).
// - Kotlin properties are private fields behind getters: the fields are inspected through
//   `declaredFields` (names and types), not "the public fields".
// - `internal` members are public in the bytecode with a mangled name (`name$module`) and the
//   compiler generates `$default` helpers: "public API" here means public, not synthetic, and no `$`
//   in the name.
// - A `suspend fun` returns `Object` at the JVM level: the real result type is the type argument of
//   the last parameter, `Continuation<? super T>`.
// - The lists of classes to inspect are always explicit: there is no classpath scan.

/** The declared methods that form the public API of [cls]: public, not synthetic, no `$` in the name. Sorted by name. */
internal fun publicApiMethods(cls: Class<*>): List<Method> =
    cls.declaredMethods
        .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }
        .sortedBy { it.name }

/** Whether [method] is a `suspend fun` (its last parameter is a `Continuation`). */
internal fun isSuspend(method: Method): Boolean {
    val last = method.parameterTypes.lastOrNull() ?: return false
    return last == Continuation::class.java
}

/**
 * The type a `suspend fun` really returns: the type argument of its last parameter, `Continuation<? super T>`
 * (the lower bound of the wildcard).
 */
internal fun suspendResultType(method: Method): Type {
    require(isSuspend(method)) { "${method.name} is not a suspend function" }
    val continuation = method.genericParameterTypes.last() as ParameterizedType
    val argument = continuation.actualTypeArguments.single()
    return if (argument is WildcardType) argument.lowerBounds.single() else argument
}

/** The class behind a plain or parameterized type. */
internal fun rawClass(type: Type): Class<*> = when (type) {
    is Class<*> -> type
    is ParameterizedType -> type.rawType as Class<*>
    else -> error("no raw class for a ${type::class.java.simpleName}")
}

/**
 * The direct subtypes of the sealed type [root]. Fails if [root] is not sealed (so a guard cannot
 * silently check nothing). The caller must still assert that the list is not shorter than expected.
 */
internal fun sealedSubtypes(root: Class<*>): List<Class<*>> {
    check(root.isSealed) { "${root.simpleName} is not sealed" }
    return root.permittedSubclasses.toList()
}

/** The instance fields declared by [cls] (Kotlin properties; not the static `INSTANCE` of an object). */
internal fun instanceFields(cls: Class<*>): List<Field> =
    cls.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }

/**
 * The instance fields of [classes] that are a `Throwable` (a cause or a stack would leak text) or whose
 * type is not in [allowed]. Each entry reads `Class.field: Type`. Empty means "all fine".
 */
internal fun fieldViolations(classes: List<Class<*>>, allowed: Set<Class<*>>): List<String> =
    classes.flatMap { cls ->
        instanceFields(cls)
            .filter { Throwable::class.java.isAssignableFrom(it.type) || it.type !in allowed }
            .map { "${cls.simpleName}.${it.name}: ${it.type.simpleName}" }
    }

/**
 * The classes in [classes] that print the text they were built with. Each class is instantiated through its
 * constructor with a single `String` parameter, built with the [trap] text, and its `toString()` must not
 * contain it. This checks the OUTPUT, not the presence of a `toString` method: a `data class` always has a
 * generated one that prints every property. A class without such a constructor is reported too (the guard
 * would otherwise check nothing).
 */
internal fun textLeaks(classes: List<Class<*>>, trap: String): List<String> = classes.mapNotNull { cls ->
    val constructor = cls.declaredConstructors.singleOrNull { it.parameterTypes.contentEquals(arrayOf<Class<*>>(String::class.java)) }
        ?: return@mapNotNull "${cls.simpleName}: no constructor taking a single String"
    constructor.isAccessible = true
    if (trap in constructor.newInstance(trap).toString()) "${cls.simpleName}: toString prints its text" else null
}

/**
 * Every instance field reachable from [root] by following the fields whose type belongs to the project
 * ([ownPrefix]); each entry reads `Class.field`. Fields of JDK/library types are listed but not entered.
 * It lets a guard say "this type, and everything it holds, has exactly these fields": a PIN, a contact
 * or a name added to a nested type shows up too.
 */
internal fun reachableFieldNames(root: Class<*>, ownPrefix: String = "dev.avisnet.next."): Set<String> {
    val seen = mutableSetOf<Class<*>>()
    val names = sortedSetOf<String>()

    fun walk(cls: Class<*>) {
        if (!seen.add(cls)) return
        for (field in instanceFields(cls)) {
            names += "${cls.simpleName}.${field.name}"
            if (field.type.name.startsWith(ownPrefix)) walk(field.type)
        }
    }
    walk(root)
    return names
}
