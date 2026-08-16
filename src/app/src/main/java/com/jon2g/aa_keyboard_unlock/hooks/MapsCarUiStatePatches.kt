package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.xposed.Reflect
import java.lang.reflect.Constructor
import java.lang.reflect.Modifier

/**
 * Clear isMicRestricted / isKeyboardRestricted on Maps car search UiState.
 *
 * Identity is the custom `UiState(… isMicRestricted= … isKeyboardRestricted= …)` toString
 * (stable across R8). Field letters are never used as the source of truth.
 */
object MapsCarUiStatePatches {
    private val QUERY_RE = Regex("""searchQuery=(.*?), searchBoxCursorPosition=""")
    private val CURSOR_RE = Regex("""searchBoxCursorPosition=(-?\d+), hintString=""")
    private val HINT_RE = Regex("""hintString=(.*?), isMicRestricted=""")

    fun looksLikeCarSearchUiState(value: Any): Boolean {
        val text = value.toString()
        return text.contains("isMicRestricted=") && text.contains("isKeyboardRestricted=")
    }

    /** Patch restriction flags on any UiState-like args; returns number of args patched. */
    fun patchArgs(args: Array<Any?>): Int {
        var patched = 0
        for (index in args.indices) {
            val arg = args[index] ?: continue
            val updated = clearRestrictions(arg) ?: continue
            if (updated !== arg) {
                args[index] = updated
            }
            patched++
        }
        return patched
    }

    /**
     * Force mic/keyboard restriction flags false and normalize voice-only hint text.
     * Rebuilds via constructor when fields are final.
     */
    fun clearRestrictions(state: Any): Any? {
        if (!looksLikeCarSearchUiState(state)) return null
        val text = state.toString()
        val micRestricted = text.contains("isMicRestricted=true")
        val keyboardRestricted = text.contains("isKeyboardRestricted=true")
        val voiceHint = hintNeedsKeyboardReplacement(parseHintFromToString(text))
        if (!micRestricted && !keyboardRestricted && !voiceHint) return null
        return rebuildWithRestrictionsCleared(state, text, forceSearchHint = voiceHint)
    }

    /**
     * Walk live activity/service object graphs and patch UiState fields holding voice-only hints
     * or restriction flags. Covers UiState built before hooks installed.
     */
    fun sweepLiveUiStates(): Int {
        var patched = 0
        val roots = mutableListOf<Any>()
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = Reflect.callStaticMethod(atClass, "currentActivityThread")
            (Reflect.getObjectField(thread, "mActivities") as? Map<*, *>)?.values?.forEach { record ->
                runCatching {
                    Reflect.getObjectField(record, "activity")?.let { roots.add(it) }
                }
            }
            (Reflect.getObjectField(thread, "mServices") as? Map<*, *>)?.values?.forEach { record ->
                runCatching {
                    Reflect.getObjectField(record, "service")?.let { roots.add(it) }
                }
            }
        }.onFailure {
            ModuleLog.maps(
                "MAPS-DRIVE-012",
                "runtime UiState sweep root collect failed: ${it.message}",
                always = true,
            )
        }
        val seen = mutableSetOf<Int>()
        for (root in roots) {
            runCatching {
                patched += sweepUiStateInObjectGraph(root, seen, depth = 0, maxDepth = 9)
            }.onFailure {
                ModuleLog.maps(
                    "MAPS-DRIVE-012",
                    "runtime UiState sweep skipped ${root.javaClass.name}: ${it.message}",
                    always = true,
                )
            }
        }
        if (patched > 0) {
            ModuleLog.maps(
                "MAPS-DRIVE-012",
                "runtime UiState sweep patched x$patched",
                always = true,
            )
        }
        return patched
    }

    private fun sweepUiStateInObjectGraph(
        obj: Any,
        seen: MutableSet<Int>,
        depth: Int,
        maxDepth: Int,
    ): Int {
        val id = System.identityHashCode(obj)
        if (!seen.add(id)) return 0
        if (depth > maxDepth) return 0

        var patched = 0
        val clazz = obj.javaClass
        if (clazz.name.startsWith("java.") || clazz.name.startsWith("android.view.")) return 0

        for (field in clazz.declaredFields) {
            if (Modifier.isStatic(field.modifiers)) continue
            runCatching {
                field.isAccessible = true
                val value = field.get(obj) ?: return@runCatching
                when {
                    looksLikeCarSearchUiState(value) -> {
                        val updated = clearRestrictions(value)
                        if (updated != null && updated !== value) {
                            field.set(obj, updated)
                            patched++
                            ModuleLog.maps(
                                "MAPS-DRIVE-012",
                                "runtime UiState sweep ${clazz.simpleName}.${field.name} " +
                                    "hint=${parseHintFromToString(updated.toString()).take(40)}",
                                always = true,
                            )
                        }
                    }
                    shouldDescend(value) ->
                        patched += sweepUiStateInObjectGraph(value, seen, depth + 1, maxDepth)
                }
            }
        }
        return patched
    }

    private fun shouldDescend(value: Any): Boolean {
        val name = value.javaClass.name
        if (value is String || value.javaClass.isPrimitive) return false
        if (name.startsWith("java.") || name.startsWith("android.view.")) return false
        return true
    }

    private fun parseHintFromToString(text: String): String =
        HINT_RE.find(text)?.groupValues?.getOrNull(1) ?: ""

    private fun hintNeedsKeyboardReplacement(hint: String): Boolean =
        hint.contains("voice only", ignoreCase = true) ||
            hint.contains("can't use keyboard", ignoreCase = true) ||
            hint.contains("cant use keyboard", ignoreCase = true)

    private fun preferredSearchHint(): String {
        val searchId = MapsInstallProbe.searchHintResId
        if (searchId == 0) return "Search"
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val app = Reflect.callStaticMethod(atClass, "currentApplication")
            val res = Reflect.callMethod(app, "getResources")
            Reflect.callMethod(res, "getString", searchId) as? String
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Search"
    }

    private fun rebuildWithRestrictionsCleared(
        state: Any,
        text: String,
        forceSearchHint: Boolean,
    ): Any? {
        val clazz = state.javaClass
        val ctor = clazz.declaredConstructors.firstOrNull { ctor ->
            isCarSearchUiStateConstructor(ctor.parameterTypes)
        } ?: return null

        val query = QUERY_RE.find(text)?.groupValues?.getOrNull(1) ?: ""
        val cursor = CURSOR_RE.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
        var hint = parseHintFromToString(text)
        if (forceSearchHint || hintNeedsKeyboardReplacement(hint)) {
            hint = preferredSearchHint()
        }
        ctor.isAccessible = true
        val params = ctor.parameterTypes
        val iconParamType = if (params.size > 5) params[5] else null
        val icon = readEmbeddedField(state, iconParamType)
        val gemini = text.contains("isGeminiAnimationMicEnabled=true")

        val args = arrayOfNulls<Any?>(params.size)
        args[0] = query
        args[1] = cursor
        args[2] = hint
        args[3] = false // isMicRestricted
        args[4] = false // isKeyboardRestricted
        if (params.size > 5) args[5] = icon
        if (params.size > 6) {
            args[6] = when {
                params[6] == Boolean::class.javaPrimitiveType || params[6] == Boolean::class.java -> gemini
                else -> null
            }
        }
        val rebuilt = runCatching { ctor.newInstance(*args) }.getOrNull() ?: return null
        ModuleLog.maps(
            "MAPS-DRIVE-012",
            "UiState rebuild: cleared restrictions on ${clazz.simpleName} hint=\"${hint.take(40)}\"",
            always = true,
        )
        return rebuilt
    }

    private fun readEmbeddedField(state: Any, expectedType: Class<*>?): Any? {
        if (expectedType == null) return null
        return state.javaClass.declaredFields.firstOrNull { field ->
            !Modifier.isStatic(field.modifiers) && field.type == expectedType
        }?.let { field ->
            field.isAccessible = true
            runCatching { field.get(state) }.getOrNull()
        }
    }

    /** Safe for types whose ctor params reference optional platform stubs (e.g. XR Node). */
    fun matchesCarSearchUiStateConstructor(ctor: Constructor<*>): Boolean =
        runCatching { isCarSearchUiStateConstructor(ctor.parameterTypes) }.getOrDefault(false)

    /** UiState ctor: String, int, String, bool mic, bool keyboard, … */
    fun isCarSearchUiStateConstructor(parameterTypes: Array<Class<*>>): Boolean {
        if (parameterTypes.size < 5) return false
        val booleanPrimitive = Boolean::class.javaPrimitiveType!!
        if (parameterTypes[3] != booleanPrimitive && parameterTypes[3] != Boolean::class.java) return false
        if (parameterTypes[4] != booleanPrimitive && parameterTypes[4] != Boolean::class.java) return false
        return parameterTypes[0] == String::class.java &&
            (parameterTypes[1] == Int::class.javaPrimitiveType || parameterTypes[1] == Int::class.java) &&
            parameterTypes[2] == String::class.java
    }

    fun forceCarSearchUiStateConstructorBools(args: Array<Any?>): Int {
        var forced = 0
        if (args.size >= 5 && args[3] == true) {
            args[3] = false
            forced++
        }
        if (args.size >= 5 && args[4] == true) {
            args[4] = false
            forced++
        }
        if (args.size >= 3 && args[2] is String) {
            val hint = args[2] as String
            if (hintNeedsKeyboardReplacement(hint)) {
                args[2] = preferredSearchHint()
                forced++
            }
        }
        return forced
    }
}
