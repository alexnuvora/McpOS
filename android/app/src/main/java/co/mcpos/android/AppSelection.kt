package co.mcpos.android

/** Local ownership boundary: app selections are explicit, never granted implicitly. */
internal object AppSelection {
    fun eligible(pkg: String, companion: String): Boolean {
        if (pkg.isBlank() || pkg == companion || pkg == "android" || pkg.startsWith("com.android.")) return false
        // Authentication apps are never suitable automation targets; do not expose codes.
        if (pkg.equals("com.mobiauth", ignoreCase = true) || pkg.contains("authenticator", ignoreCase = true)) return false
        return listOf("launcher", "permissioncontroller", "packageinstaller").none { pkg.contains(it, ignoreCase = true) }
    }

    fun selected(available: List<String>, checked: BooleanArray, companion: String): Set<String> {
        require(available.size == checked.size)
        return available.indices.asSequence()
            .filter { checked[it] }
            .map { available[it] }
            .filter { eligible(it, companion) }
            .toCollection(linkedSetOf())
    }

    fun allowed(pkg: String, chosen: Set<String>, controls: Boolean, companion: String): Boolean =
        controls && pkg in chosen && eligible(pkg, companion)
}
