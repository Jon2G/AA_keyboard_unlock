package com.jon2g.aa_keyboard_unlock.hooks

import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Shape-based binding discovery for Maps car keyboard paths.
 * No pinned obfuscated short names — only arity, types, and structural heuristics.
 */
object MapsBindingDiscovery {

    data class RekOverlayBinding(
        val overlayClass: Class<*>,
        val bindMethod: Method,
        val anchorMethod: Method?,
        val multiArgMethod: Method?,
    )

    data class CarImeBinding(
        val controllerClass: Class<*>,
        val bindMethod: Method,
        val showMethod: Method,
    )

    data class CarParamsPatch(
        val paramsClass: Class<*>,
        val forceTrueField: String,
        val forceFalseField: String,
    )

    data class RehShowBinding(
        val overlayClass: Class<*>,
        val controllerFieldName: String,
        val showMethod: Method,
    )

    fun walkMethods(clazz: Class<*>): Sequence<Method> = sequence {
        var type: Class<*>? = clazz
        while (type != null && type != Any::class.java) {
            for (method in type.declaredMethods) {
                yield(method)
            }
            type = type.superclass
        }
    }

    private fun isMapsObfuscatedOwner(clazz: Class<*>): Boolean {
        val name = clazz.name
        if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("kotlin.")) {
            return false
        }
        if (name.startsWith("android.") || name.startsWith("androidx.")) return false
        return true
    }

    private fun isPlausibleHookMethod(method: Method, owner: Class<*>): Boolean {
        if (method.declaringClass != owner) return false
        if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) return false
        if (method.name in EXCLUDED_OBJECT_METHODS) return false
        if (method.name in EXCLUDED_TAP_METHOD_NAMES) return false
        return isMapsObfuscatedOwner(owner)
    }

    private fun isPlausibleTapReturn(method: Method): Boolean {
        if (method.returnType == Class::class.java) return false
        if (method.returnType == Void.TYPE) return true
        if (method.returnType.isPrimitive) return false
        val simple = method.returnType.simpleName
        return simple.length in 2..5 && simple.all { it in 'a'..'z' }
    }

    fun isKeyboardOpenerInterface(type: Class<*>): Boolean {
        if (!type.isInterface) return false
        val methods = type.declaredMethods
        val hasZeroVoid = methods.any {
            it.parameterCount == 0 && it.returnType == Void.TYPE
        }
        val hasMultiVoid = methods.any {
            it.parameterCount >= 1 && it.returnType == Void.TYPE
        }
        return hasZeroVoid && hasMultiVoid
    }

    fun hasViewAnchorField(clazz: Class<*>): Boolean =
        clazz.declaredFields.any {
            !Modifier.isStatic(it.modifiers) && View::class.java.isAssignableFrom(it.type)
        }

    fun findViewAnchorMethod(clazz: Class<*>): Method? =
        walkMethods(clazz).firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
                method.parameterCount == 0 &&
                View::class.java.isAssignableFrom(method.returnType)
        }

    fun findBindMethod(clazz: Class<*>): Method? =
        clazz.declaredMethods.firstOrNull { method ->
            isPlausibleHookMethod(method, clazz) &&
                method.parameterCount == 0 &&
                method.returnType == Void.TYPE
        }

    fun findMultiArgVoidMethod(clazz: Class<*>): Method? {
        val bind = findBindMethod(clazz)
        return clazz.declaredMethods.firstOrNull { method ->
            isPlausibleHookMethod(method, clazz) &&
                method.parameterCount >= 1 &&
                method.returnType == Void.TYPE &&
                method !== bind
        }
    }

    fun isRekOverlayShapeLoose(clazz: Class<*>): Boolean {
        if (MapsSignatureDiscovery.isCoroutineLike(clazz)) return false
        return findBindMethod(clazz) != null && findMultiArgVoidMethod(clazz) != null
    }

    fun isRekOverlayShapeStrict(clazz: Class<*>): Boolean {
        if (!isRekOverlayShapeLoose(clazz)) return false
        return hasViewAnchorField(clazz) || findViewAnchorMethod(clazz) != null
    }

    fun isCarImeControllerShape(clazz: Class<*>): Boolean {
        if (MapsSignatureDiscovery.isCoroutineLike(clazz)) return false
        return discoverCarImeBinding(clazz) != null
    }

    fun discoverCarImeBinding(clazz: Class<*>): CarImeBinding? {
        if (!isMapsObfuscatedOwner(clazz)) return null
        val bind = clazz.declaredMethods.firstOrNull { method ->
            isPlausibleHookMethod(method, clazz) &&
                method.parameterCount == 1 &&
                method.returnType == Void.TYPE
        } ?: return null
        val show = clazz.declaredMethods.firstOrNull { method ->
            isPlausibleHookMethod(method, clazz) &&
                method.parameterCount == 0 &&
                method.returnType == Void.TYPE &&
                method !== bind
        } ?: return null
        return CarImeBinding(clazz, bind, show)
    }

    fun discoverRekOverlayBinding(clazz: Class<*>): RekOverlayBinding? {
        val bind = findBindMethod(clazz) ?: return null
        return RekOverlayBinding(
            overlayClass = clazz,
            bindMethod = bind,
            anchorMethod = findViewAnchorMethod(clazz),
            multiArgMethod = findMultiArgVoidMethod(clazz),
        )
    }

    fun discoverRehShowBinding(overlayClass: Class<*>): RehShowBinding? {
        for (field in overlayClass.declaredFields) {
            if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
            val show = walkMethods(field.type).firstOrNull { method ->
                !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers) &&
                    method.parameterCount == 0 &&
                    method.returnType == Void.TYPE
            } ?: continue
            return RehShowBinding(overlayClass, field.name, show)
        }
        return null
    }

    fun isCarParamsShape(type: Class<*>): Boolean {
        val name = type.name
        if (name.startsWith("android.") || name.startsWith("androidx.") ||
            name.startsWith("java.") || name.startsWith("kotlin.")
        ) {
            return false
        }
        if (type.isPrimitive || type == String::class.java) return false
        val boolFields = boolInstanceFields(type)
        return boolFields.size in 2..12
    }

    fun discoverCarParamsPatch(type: Class<*>, getter: Method? = null): CarParamsPatch? {
        if (!isCarParamsShape(type)) return null
        val boolFields = boolInstanceFields(type)
        if (boolFields.size < 2) return null
        val byName = boolFields.associateBy { it.name }
        if ("A" in byName && "c" in byName) {
            return CarParamsPatch(type, "A", "c")
        }
        // Keyboard car-params types use a single upper + lower bool field pair; R8 may
        // rename letters away from A/c while keeping the shape on getCarParameters-like getters.
        if (getter != null) {
            val upper = boolFields.filter { it.name.length == 1 && it.name[0].isUpperCase() }
            val lower = boolFields.filter { it.name.length == 1 && it.name[0].isLowerCase() }
            if (upper.isNotEmpty() && lower.isNotEmpty()) {
                return CarParamsPatch(type, upper.first().name, lower.first().name)
            }
        }
        return null
    }

    fun findKeyboardOpenerField(headerClass: Class<*>): Field? {
        return headerClass.declaredFields
            .filter { field ->
                !Modifier.isStatic(field.modifiers) && isPlausibleOpenerFieldType(field.type)
            }
            .maxByOrNull { scoreOpenerField(it) }
    }

    private fun isPlausibleOpenerFieldType(type: Class<*>): Boolean {
        if (type.isPrimitive) return false
        if (type == String::class.java || type == Integer::class.java || type == Int::class.java) {
            return false
        }
        if (Number::class.java.isAssignableFrom(type)) return false
        return isKeyboardOpenerFieldType(type)
    }

    private fun scoreOpenerField(field: Field): Int {
        var score = 0
        val type = field.type
        when {
            isKeyboardOpenerInterface(type) -> score += 100
            isRekOverlayShapeStrict(type) -> score += 80
            isRekOverlayShapeLoose(type) -> score += 60
            MapsInstallProbe.isRekLikeType(type) -> score += 40
        }
        if (type.isInterface) score += 20
        return score
    }

    fun isKeyboardOpenerFieldType(type: Class<*>): Boolean =
        isRekOverlayShapeLoose(type) ||
            isRekOverlayShapeStrict(type) ||
            MapsInstallProbe.isRekLikeType(type) ||
            isKeyboardOpenerInterface(type)

    fun findSearchHeaderTapMethod(headerClass: Class<*>): Method? {
        val candidates = headerClass.declaredMethods.filter { method ->
            isPlausibleHookMethod(method, headerClass) &&
                method.parameterCount == 0 &&
                isPlausibleTapReturn(method)
        }
        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { scoreTapMethod(it) }
    }

    fun findSearchHeaderTap(headerClass: Class<*>): MapsSignatureDiscovery.SearchHeaderTap? {
        if (MapsSignatureDiscovery.isCoroutineLike(headerClass)) return null
        if (View::class.java.isAssignableFrom(headerClass)) return null
        val openerField = findKeyboardOpenerField(headerClass) ?: return null
        val tapMethod = findSearchHeaderTapMethod(headerClass) ?: return null
        if (scoreTapMethod(tapMethod) < 4) return null
        return MapsSignatureDiscovery.SearchHeaderTap(
            headerClass = headerClass,
            tapMethod = tapMethod,
            rekFieldName = openerField.name,
        )
    }

    fun isZeroArgBooleanRestricted(method: Method, clazz: Class<*>): Boolean {
        if (Modifier.isStatic(method.modifiers)) return false
        if (method.parameterCount != 0) return false
        if (method.returnType != Boolean::class.javaPrimitiveType &&
            method.returnType != Boolean::class.java
        ) {
            return false
        }
        val simple = clazz.simpleName
        if (simple.length !in 2..5 || !simple.all { it in 'a'..'z' }) return false
        if (clazz.name.startsWith("android.") || clazz.name.startsWith("androidx.")) return false
        if (clazz.declaredMethods.size > 60) return false
        return true
    }

    fun isVoiceBypassShape(method: Method, clazz: Class<*>): Boolean {
        if (Modifier.isStatic(method.modifiers)) return false
        if (method.parameterCount != 1) return false
        if (method.parameterTypes[0] != Int::class.javaPrimitiveType) return false
        if (method.returnType != Void.TYPE) return false
        return clazz.declaredFields.any { !Modifier.isStatic(it.modifiers) && isKeyboardOpenerFieldType(it.type) }
    }

    fun discoverRekOverlayBindingForType(clazz: Class<*>): RekOverlayBinding? {
        discoverRekOverlayBinding(clazz)?.let { return it }
        if (!isKeyboardOpenerInterface(clazz)) return null
        val bind = findBindMethod(clazz) ?: return null
        return RekOverlayBinding(clazz, bind, null, findMultiArgVoidMethod(clazz))
    }

    fun bindingForOverlayType(type: Class<*>): RekOverlayBinding? = discoverRekOverlayBindingForType(type)

    fun bindingForOverlay(instance: Any): RekOverlayBinding? =
        bindingForOverlayType(instance.javaClass)

    fun invokeBind(overlay: Any, binding: RekOverlayBinding?) {
        val clazz = overlay.javaClass
        if (binding == null &&
            !isKeyboardOpenerFieldType(clazz) &&
            !isRekOverlayShapeLoose(clazz)
        ) {
            return
        }
        val method = binding?.bindMethod ?: findBindMethod(clazz) ?: return
        if (!isPlausibleHookMethod(method, clazz)) return
        method.isAccessible = true
        method.invoke(overlay)
    }

    fun viewAnchor(overlay: Any, binding: RekOverlayBinding?): View? {
        binding?.anchorMethod?.let { method ->
            method.isAccessible = true
            return method.invoke(overlay) as? View
        }
        findViewAnchorMethod(overlay.javaClass)?.let { method ->
            method.isAccessible = true
            return method.invoke(overlay) as? View
        }
        return overlay.javaClass.declaredFields.firstOrNull {
            !Modifier.isStatic(it.modifiers) && View::class.java.isAssignableFrom(it.type)
        }?.let { field ->
            field.isAccessible = true
            field.get(overlay) as? View
        }
    }

    fun invokeRehShow(overlay: Any, rehBinding: RehShowBinding?): Boolean {
        val resolved = rehBinding ?: discoverRehShowBinding(overlay.javaClass) ?: return false
        return runCatching {
            val field = overlay.javaClass.getDeclaredField(resolved.controllerFieldName)
            field.isAccessible = true
            val controller = field.get(overlay) ?: return false
            resolved.showMethod.isAccessible = true
            resolved.showMethod.invoke(controller)
            true
        }.getOrDefault(false)
    }

    private fun boolInstanceFields(type: Class<*>): List<Field> =
        type.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) &&
                (it.type == Boolean::class.javaPrimitiveType || it.type == Boolean::class.java)
        }

    fun findMicPassthroughMethods(
        headerClass: Class<*>,
        tapMethod: Method,
        excludedMethodNames: Set<String> = setOf(tapMethod.name),
    ): List<Method> =
        walkMethods(headerClass).filter { method ->
            !Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
                method.parameterCount == 0 &&
                method.returnType == Void.TYPE &&
                method !== tapMethod &&
                method.name !in excludedMethodNames &&
                method.name !in EXCLUDED_OBJECT_METHODS &&
                method.name !in EXCLUDED_TAP_METHOD_NAMES
        }.sortedBy { it.name.length }.take(2).toList()

    private fun scoreTapMethod(method: Method): Int {
        var score = 0
        if (method.returnType == Void.TYPE) score += 5
        when (method.name.length) {
            1 -> score += 8
            in 2..3 -> score += 4
            else -> score -= method.name.length
        }
        return score
    }

    private val EXCLUDED_OBJECT_METHODS = setOf(
        "hashCode", "toString", "clone", "finalize", "notify", "notifyAll", "wait",
    )

    private val EXCLUDED_TAP_METHOD_NAMES = setOf(
        "getClass",
        "equals",
        "registerNativeAllocation",
        "registerNativeAllocation$",
        "onAttachedToWindow",
        "onDetachedFromWindow",
        "onCreate",
        "onDestroy",
        "onStart",
        "onStop",
        "onResume",
        "onPause",
        "onBackInvoked",
        "onScreenCaptured",
        "requestLayout",
        "invalidate",
        "layout",
        "draw",
        "measure",
    )
}
