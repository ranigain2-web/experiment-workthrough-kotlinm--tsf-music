package com.tsf.music

import android.content.ComponentName
import androidx.activity.ComponentActivity
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowPackageManager

/**
 * F30: the release local-test APK packages the release main manifest, which
 * intentionally does not declare Compose's test-only ComponentActivity.
 * Register that host activity in Robolectric's package manager for the test
 * run so Compose UI tests execute in both the debug and release variants
 * without leaking any test component into the shipped release APK.
 */
class ComposeHostRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val app = RuntimeEnvironment.getApplication()
                val packageManager = Shadows.shadowOf(app.packageManager) as ShadowPackageManager
                val info = packageManager.addActivityIfNotPresent(
                    ComponentName(app.packageName, ComponentActivity::class.java.name),
                )
                info.exported = true
                info.theme = android.R.style.Theme_Material_Light_NoActionBar
                base.evaluate()
            }
        }
}
