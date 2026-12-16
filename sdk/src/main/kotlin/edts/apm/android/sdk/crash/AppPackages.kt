package edts.apm.android.sdk.crash

/**
 * A56 — which Java packages are the host app's own code, for a JVM frame's `is_app` (MOB-17) and the
 * `app_packages` attribute of `crash` events (`01` §4.3.1, "Frame JVM Android dan `app_packages`").
 *
 * The `applicationId` alone is not it: a flavour suffix makes it differ from the code's package
 * (klikidm: applicationId `edts.klikidm.dev.android`, code in `edts.klikidm.android.*`, so 0 of
 * 14 100 frames were marked the app's on the dev backend). The default list is therefore
 *  1. the package of the app's `Application` subclass, as the manifest names it — R8 never renames a
 *     class the manifest declares, so this is the code's real package in a release build too;
 *  2. the `applicationId`;
 *  3. whatever the host adds in `ApmConfig.extraAppPackages` (an in-house library, a second root package).
 *
 * The backend applies [isApp] to a release frame's *retraced* class with this same list, because R8
 * renames most app classes and the SDK cannot judge those at capture time (apm-backend feat-043).
 */
internal object AppPackages {

    /** A framework or support `Application` says nothing about where the app's code lives. */
    private val frameworkPrefixes = listOf("android.", "androidx.", "com.android.", "com.google.android.")

    fun resolve(applicationClassName: String?, applicationId: String, extra: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        applicationClassName
            ?.takeIf { name -> frameworkPrefixes.none { name.startsWith(it) } }
            ?.substringBeforeLast('.', missingDelimiterValue = "")
            ?.let(::normalize)
            ?.let(out::add)
        normalize(applicationId)?.let(out::add)
        extra.mapNotNullTo(out, ::normalize)
        return out.toList()
    }

    /**
     * The class is in one of [packages] or under it. A package boundary is required:
     * `edts.klikidm.androidx.Foo` is not in `edts.klikidm.android`. apm-backend's
     * `symbolication.IsAppClass` is the same rule.
     */
    fun isApp(className: String, packages: List<String>): Boolean =
        packages.any { p -> className == p || (className.startsWith(p) && className.getOrNull(p.length) == '.') }

    private fun normalize(p: String): String? = p.trim().removeSuffix(".").takeIf { it.isNotEmpty() }
}
