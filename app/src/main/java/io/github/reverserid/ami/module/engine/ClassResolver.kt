package io.github.reverserid.ami.module.engine

import io.github.reverserid.ami.proto.DxProto
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Executable

/**
 * Class / executable resolution and JSON-literal coercion for hook specs (PROTOCOL.md §3).
 * Resolution order: app classloader -> system (default) classloader -> module classloader.
 */
object ClassResolver {

    /** Primitive name <-> boxed type aliases accepted in spec.params. */
    private val PRIMITIVE_ALIASES: Map<String, List<String>> = mapOf(
        "boolean" to listOf("boolean", "java.lang.Boolean"),
        "byte" to listOf("byte", "java.lang.Byte"),
        "char" to listOf("char", "java.lang.Character"),
        "short" to listOf("short", "java.lang.Short"),
        "int" to listOf("int", "java.lang.Integer"),
        "long" to listOf("long", "java.lang.Long"),
        "float" to listOf("float", "java.lang.Float"),
        "double" to listOf("double", "java.lang.Double"),
    )

    fun resolveClass(name: String, appClassLoader: ClassLoader?): Class<*> {
        val attempts = LinkedHashMap<String, ClassLoader?>()
        if (appClassLoader != null) attempts["app classloader"] = appClassLoader
        val systemClassLoader = ClassLoader.getSystemClassLoader()
        if (systemClassLoader != null && systemClassLoader !== appClassLoader) {
            attempts["system classloader"] = systemClassLoader
        }
        attempts["module classloader"] = ClassResolver::class.java.classLoader
        val failures = ArrayList<String>()
        for ((label, loader) in attempts) {
            try {
                return Class.forName(name, false, loader)
            } catch (t: Throwable) {
                failures += "$label: ${t.javaClass.simpleName}"
            }
        }
        throw CommandException("class not found: $name (${failures.joinToString("; ")})")
    }

    /**
     * Declared constructors (kind=ctor) or declared methods matching the spec. `spec.params`
     * null selects every overload; otherwise the parameter type names must match exactly
     * (FQCN, primitive names, boxed/primitive aliases, or simple names as a convenience).
     */
    fun findExecutables(cls: Class<*>, spec: HookSpec): List<Executable> {
        val candidates: List<Executable> = if (spec.kind == DxProto.KIND_CTOR) {
            cls.declaredConstructors.toList()
        } else {
            cls.declaredMethods.filter { it.name == spec.methodName }
        }
        val wanted = spec.params ?: return candidates
        return candidates.filter { matchesParams(it.parameterTypes, wanted) }
    }

    private fun matchesParams(types: Array<Class<*>>, names: List<String>): Boolean {
        if (types.size != names.size) return false
        for (i in types.indices) {
            if (!typeMatches(types[i], names[i])) return false
        }
        return true
    }

    private fun typeMatches(type: Class<*>, rawName: String): Boolean {
        val name = rawName.trim()
        if (name.isEmpty()) return false
        if (type.name == name) return true
        val aliases = PRIMITIVE_ALIASES[name]
        if (aliases != null && type.name in aliases) return true
        // Simple-name convenience, e.g. "String" for java.lang.String.
        return type.simpleName == name
    }

    /**
     * Coerces a JSON literal (null / boolean / number / string) to the declared type of a
     * return value or argument (PROTOCOL.md §3). Null coerces to null for non-primitive
     * targets only; anything else that cannot be represented throws [IllegalArgumentException].
     */
    fun coerceLiteral(literal: String?, targetType: Class<*>): Any? {
        val text = literal?.trim()
        if (text == null || text.isEmpty() || text == "null") {
            if (targetType.isPrimitive) {
                throw IllegalArgumentException("cannot coerce null to primitive ${targetType.name}")
            }
            return null
        }
        val parsed: Any? = parseJsonLiteral(text)
        val normalized: Any? = if (parsed === JSONObject.NULL) null else parsed

        if (targetType == Any::class.java) return normalized ?: text

        if (targetType == String::class.java) {
            return if (normalized is String) normalized else text
        }

        if (targetType == java.lang.Boolean.TYPE || targetType == java.lang.Boolean::class.java) {
            return when {
                normalized is Boolean -> normalized
                text.equals("true", ignoreCase = true) -> true
                text.equals("false", ignoreCase = true) -> false
                else -> throw IllegalArgumentException("cannot coerce '$text' to boolean")
            }
        }

        if (targetType == Character.TYPE || targetType == java.lang.Character::class.java) {
            return when (normalized) {
                is String -> if (normalized.length == 1) normalized[0] else throw IllegalArgumentException("cannot coerce '$text' to char")
                is Number -> normalized.toInt().toChar()
                else -> if (text.length == 1) text[0] else throw IllegalArgumentException("cannot coerce '$text' to char")
            }
        }

        val numericTarget = targetType.isPrimitive || Number::class.java.isAssignableFrom(targetType)
        if (numericTarget) {
            return convertNumber(normalized, text, targetType)
        }

        throw IllegalArgumentException("cannot coerce '$text' to ${targetType.name}")
    }

    /** Parses one JSON literal via org.json (correct unquoting / escapes); null on failure. */
    private fun parseJsonLiteral(text: String): Any? = try {
        val arr = JSONArray("[$text]")
        if (arr.length() == 1) arr.opt(0) else null
    } catch (t: Throwable) {
        null
    }

    private fun convertNumber(parsed: Any?, text: String, targetType: Class<*>): Any {
        // Exact integral parse first to preserve long precision.
        val exactLong: Long? = when (parsed) {
            is Long -> parsed
            is Int -> parsed.toLong()
            else -> text.toLongOrNull()
        }
        val asDouble: Double = when {
            exactLong != null -> exactLong.toDouble()
            parsed is Number -> parsed.toDouble()
            parsed is String -> parsed.toDoubleOrNull()
                ?: throw IllegalArgumentException("cannot coerce '$text' to ${targetType.name}")
            else -> text.toDoubleOrNull()
                ?: throw IllegalArgumentException("cannot coerce '$text' to ${targetType.name}")
        }
        return when (targetType) {
            java.lang.Integer.TYPE, java.lang.Integer::class.java -> asDouble.toInt()
            java.lang.Long.TYPE, java.lang.Long::class.java -> exactLong ?: asDouble.toLong()
            java.lang.Short.TYPE, java.lang.Short::class.java -> asDouble.toInt().toShort()
            java.lang.Byte.TYPE, java.lang.Byte::class.java -> asDouble.toInt().toByte()
            java.lang.Float.TYPE, java.lang.Float::class.java -> asDouble.toFloat()
            java.lang.Double.TYPE, java.lang.Double::class.java -> asDouble
            else -> throw IllegalArgumentException("cannot coerce '$text' to ${targetType.name}")
        }
    }
}
