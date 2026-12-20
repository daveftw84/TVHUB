package com.example.tvhub

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.InputDevice
import org.json.JSONArray
import org.json.JSONObject

/** For the assistant: controllers, graphics and emulator setup, so it can recommend and change the right settings. */
object GameSetup {
    fun describe(ctx: Context): String {
        val o = JSONObject()
        o.put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})")
        o.put("power_tier_detected", BuiltinCores.tier(ctx))
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        o.put("ram_gb", "%.1f".format(mem.totalMem / 1e9))
        o.put("opengl_es", am.deviceConfigurationInfo.glEsVersion)
        val pm = ctx.packageManager
        o.put("vulkan", when {
            android.os.Build.VERSION.SDK_INT < 24 -> "no"
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000) -> "1.1+"
            pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION) -> "1.0"
            else -> "no"
        })
        o.put("gpu_driver_note", "Android's GPU driver comes with the system (Shield/Fire TV updates). Custom Turnip drivers only exist for Adreno (Snapdragon) phones and only for standalone emulators, not TV Hub's built-in cores.")
        val pads = JSONArray()
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            val src = d.sources
            val pad = src and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || src and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
            if (pad || d.name.contains("remote", true)) pads.put(JSONObject().put("name", d.name).put("gamepad", pad).put("vendor", d.vendorId).put("product", d.productId))
        }
        o.put("controllers", pads)
        o.put("custom_button_map", Buttons.game.entries.joinToString { Buttons.keyName(it.key) + " → " + it.value.name })
        o.put("settings", JSONObject()
            .put("game_tier (Device power for games: auto/high/mid/low)", Opt.str("game_tier", "auto"))
            .put("game_upscale (render 3D games above native resolution)", Opt.bool("game_upscale", true))
            .put("player_picture (Game picture: Auto/Upscale/Sharp/Default/CRT/LCD)", Opt.str("player_picture", "Auto")))
        o.put("cores_installed", BuiltinCores.coresDir(ctx).list()?.joinToString().orEmpty())
        o.put("upscaling_note", "Upscale = an FSR-style edge-aware upscaler for games. DLSS and FSR 4 can't run on Android TV devices (they need NVIDIA RTX / AMD RDNA 4 PC graphics). On a Shield, Settings > Display & Sound > AI-enhanced upscaling also sharpens everything.")
        return o.toString()
    }
}
