package edts.apm.android.sdk.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A56 — the app's packages for `is_app` and `app_packages` (`01` §4.3.1). */
class AppPackagesTest {

    @Test fun `klikidm - the Application's package comes first, then the applicationId, then the host's extras`() {
        assertEquals(
            listOf("edts.klikidm.android", "edts.klikidm.dev.android", "edts.poinkusdk"),
            AppPackages.resolve("edts.klikidm.android.App", "edts.klikidm.dev.android", listOf(" edts.poinkusdk. ", "", "  "))
        )
    }

    @Test fun `a package already listed is not repeated`() {
        assertEquals(
            listOf("edts.apm.android.verifier"),
            AppPackages.resolve("edts.apm.android.verifier.VerifierApplication", "edts.apm.android.verifier", listOf("edts.apm.android.verifier."))
        )
    }

    @Test fun `no Application subclass, or a framework one, leaves the applicationId`() {
        for (cls in listOf(null, "android.app.Application", "androidx.multidex.MultiDexApplication", "com.google.android.play.core.SplitCompatApplication")) {
            assertEquals(cls.toString(), listOf("com.merchant.app"), AppPackages.resolve(cls, "com.merchant.app", emptyList()))
        }
    }

    @Test fun `an Application in the default package adds nothing`() {
        assertEquals(listOf("com.merchant.app"), AppPackages.resolve("App", "com.merchant.app", emptyList()))
    }

    @Test fun `is_app needs a package boundary, as apm-backend's IsAppClass`() {
        val pkgs = listOf("edts.klikidm.android", "edts.poinkusdk")
        for (c in listOf(
            "edts.klikidm.android.App", "edts.klikidm.android.App\$\$ExternalSyntheticLambda1",
            "edts.klikidm.android.feature_splash.ui.SplashActivity\$1", "edts.poinkusdk.android.core.data.PostfixInitializer",
            "edts.klikidm.android"
        )) assertTrue(c, AppPackages.isApp(c, pkgs))
        for (c in listOf(
            "edts.klikidm.androidx.Foo", "edts.klikidm.dev.android.App", "edts.apm.android.sdk.crash.JvmCrashHandler",
            "java.lang.Thread", "w0.a", ""
        )) assertFalse(c, AppPackages.isApp(c, pkgs))
        assertFalse(AppPackages.isApp("edts.klikidm.android.App", emptyList()))
    }
}
