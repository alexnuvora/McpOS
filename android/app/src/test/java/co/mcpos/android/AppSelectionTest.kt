package co.mcpos.android

import org.junit.Assert.*
import org.junit.Test

class AppSelectionTest {
    private val companion = "co.mcpos.android"

    @Test fun selectsMoreThanFiveWithoutGrantingUncheckedApps() {
        val packages = (1..30).map { "org.example.app$it" }
        val checked = BooleanArray(packages.size) { it % 3 != 0 }
        val selected = AppSelection.selected(packages, checked, companion)
        assertEquals(20, selected.size)
        for ((index, pkg) in packages.withIndex()) {
            assertEquals(checked[index], AppSelection.allowed(pkg, selected, true, companion))
            assertFalse(AppSelection.allowed(pkg, selected, false, companion))
        }
    }

    @Test fun deduplicatesAndExcludesProtectedSystemAppsEvenWhenChecked() {
        val allowed = "org.example.browser"
        val packages = listOf(allowed, allowed, companion, "android", "com.android.settings",
            "com.google.android.permissioncontroller", "com.samsung.android.packageinstaller",
            "org.example.Launcher", "org.example.PermissionController", "com.azure.authenticator", "com.mobiauth")
        val selected = AppSelection.selected(packages, BooleanArray(packages.size) { true }, companion)
        assertEquals(setOf(allowed), selected)
        for (pkg in packages.drop(2)) assertFalse(AppSelection.allowed(pkg, packages.toSet(), true, companion))
        assertFalse(AppSelection.allowed("org.example.unselected", selected, true, companion))
    }

    @Test fun noImplicitSelection() {
        assertTrue(AppSelection.selected(listOf("org.example.app"), booleanArrayOf(false), companion).isEmpty())
    }
}
