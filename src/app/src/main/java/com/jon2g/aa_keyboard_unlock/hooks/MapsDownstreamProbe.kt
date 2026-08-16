package com.jon2g.aa_keyboard_unlock.hooks

import com.jon2g.aa_keyboard_unlock.ModuleLog
import com.jon2g.aa_keyboard_unlock.xposed.HookContext
import com.jon2g.aa_keyboard_unlock.xposed.HookParam
import com.jon2g.aa_keyboard_unlock.xposed.HookChains
import com.jon2g.aa_keyboard_unlock.xposed.MethodHook
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier

/**
 * Log-only probes for gearhead-only proof mode ([ModulePrefs.isMapsBehavioralHooksEnabled] false).
 * Records stock Maps downstream gate values without patching them.
 */
object MapsDownstreamProbe {
    fun install(ctx: HookContext, xposed: XposedInterface) {
        val targets = MapsSignatureDiscovery.discover(ctx, allowScan = false)
        if (targets.isEffectivelyEmpty()) {
            ModuleLog.maps(
                "MAPS-PROOF-001",
                "probe skipped — no cached Maps targets (open Maps once with hooks enabled, or wait for scan)",
                always = true,
            )
            return
        }
        var hooked = 0
        hooked += hookHintResolver(xposed, targets)
        hooked += hookHeaderConstructors(xposed, targets)
        hooked += hookKeyboardRestrictedMethods(xposed, targets)
        hooked += hookSearchTap(xposed, targets)
        hooked += hookRekBind(xposed, targets)
        ModuleLog.maps(
            "MAPS-PROOF-001",
            "downstream probe installed x$hooked " +
                "hint=${targets.hintMethods.size} header=${targets.headerRestrictionConstructors.size} " +
                "trt=${targets.keyboardRestrictedMethods.size} tap=${targets.searchHeaderTaps.size} " +
                "rek=${targets.rekBindings.size}",
            always = true,
        )
    }

    private fun hookHintResolver(
        xposed: XposedInterface,
        targets: MapsSignatureDiscovery.DiscoveredTargets,
    ): Int {
        var hooked = 0
        for (method in targets.hintMethods) {
            if (method.parameterCount < 5) continue
            if (method.parameterTypes.getOrNull(1) != Boolean::class.javaPrimitiveType) continue
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        val driving = param.args.getOrNull(1)
                        val micRestricted = param.args.getOrNull(4)
                        ModuleLog.maps(
                            "MAPS-PROOF-002",
                            "stock kur.${method.name}() driving=$driving micRestricted=$micRestricted",
                            always = true,
                        )
                    }

                    override fun afterHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        val hint = param.result as? String ?: return
                        val voiceOnly = hint.contains("voice only", ignoreCase = true)
                        ModuleLog.maps(
                            "MAPS-PROOF-003",
                            "stock kur.${method.name}() hint=\"${hint.take(72)}\" voiceOnly=$voiceOnly",
                            always = true,
                        )
                    }
                })
                hooked++
            }
        }
        return hooked
    }

    private fun hookHeaderConstructors(
        xposed: XposedInterface,
        targets: MapsSignatureDiscovery.DiscoveredTargets,
    ): Int {
        val booleanPrimitive = Boolean::class.javaPrimitiveType ?: return 0
        var hooked = 0
        for (ctor in targets.headerRestrictionConstructors) {
            val params = ctor.parameterTypes
            val isQhaLike = params.size >= 5 &&
                params[3] == booleanPrimitive &&
                params[4] == booleanPrimitive
            if (!isQhaLike) continue
            runCatching {
                HookChains.hookExecutable(xposed, ctor, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        ModuleLog.maps(
                            "MAPS-PROOF-002",
                            "stock ${ctor.declaringClass.simpleName} ctor " +
                                "isMicRestricted=${param.args.getOrNull(3)} " +
                                "isKeyboardRestricted=${param.args.getOrNull(4)}",
                            always = true,
                        )
                    }
                })
                hooked++
            }
        }
        return hooked
    }

    private fun hookKeyboardRestrictedMethods(
        xposed: XposedInterface,
        targets: MapsSignatureDiscovery.DiscoveredTargets,
    ): Int {
        var hooked = 0
        for (method in targets.keyboardRestrictedMethods) {
            if (method.returnType != Boolean::class.javaPrimitiveType) continue
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun afterHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        ModuleLog.maps(
                            "MAPS-PROOF-002",
                            "stock ${method.declaringClass.simpleName}.${method.name}() " +
                                "keyboardRestricted=${param.result}",
                            always = true,
                        )
                    }
                })
                hooked++
            }
        }
        return hooked
    }

    private fun hookSearchTap(
        xposed: XposedInterface,
        targets: MapsSignatureDiscovery.DiscoveredTargets,
    ): Int {
        var hooked = 0
        for (tap in targets.searchHeaderTaps) {
            val method = tap.tapMethod
            if (Modifier.isAbstract(method.modifiers)) continue
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        ModuleLog.maps(
                            "MAPS-PROOF-004",
                            "stock search tap ${tap.headerClass.simpleName}.${method.name}()",
                            always = true,
                        )
                    }
                })
                hooked++
            }
        }
        return hooked
    }

    private fun hookRekBind(
        xposed: XposedInterface,
        targets: MapsSignatureDiscovery.DiscoveredTargets,
    ): Int {
        var hooked = 0
        for (binding in targets.rekBindings) {
            val method = binding.bindMethod
            runCatching {
                HookChains.hookMethod(xposed, method, object : MethodHook() {
                    override fun beforeHookedMethod(param: HookParam) {
                        if (!MapsCarContext.shouldApplyBehavioralHooks()) return
                        ModuleLog.maps(
                            "MAPS-PROOF-004",
                            "stock rek bind ${binding.overlayClass.simpleName}.${method.name}()",
                            always = true,
                        )
                    }
                })
                hooked++
            }
        }
        return hooked
    }
}
