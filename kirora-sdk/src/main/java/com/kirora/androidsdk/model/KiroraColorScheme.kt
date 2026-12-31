package com.kirora.androidsdk.model

/**
 * How in-app messages and the inbox are drawn. Give it as [KiroraOptions.colorScheme], or later
 * with `Kirora.setColorScheme`.
 */
public enum class KiroraColorScheme {
    /**
     * As the device is set, or as the app forces it with Android's own night-mode setting, such as
     * `AppCompatDelegate.setDefaultNightMode`.
     */
    SYSTEM,
    LIGHT,
    DARK
}
