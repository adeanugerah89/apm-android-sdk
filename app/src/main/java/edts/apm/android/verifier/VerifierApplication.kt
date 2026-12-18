package edts.apm.android.verifier

import android.app.Application
import edts.apm.android.sdk.APM
import edts.apm.android.sdk.ApmConfig
import okhttp3.OkHttpClient

/**
 * Integration step 1 of 2 (MOB-25): call [APM.start] from `Application.onCreate()`.
 *
 * This class is also the honest test of the integration documentation — if adopting the SDK needs
 * more than what is written here, the documentation is wrong.
 */
class VerifierApplication : Application() {

    /**
     * Integration step 2 of 2: the host app's own client, with the SDK's listener attached.
     * The SDK does not own this client and cannot attach itself to it (MOB-01/02), which is why
     * this step exists at all. Lazy so it is built after [APM.start] has run.
     */
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .apply { APM.networkEventListener()?.let { eventListener(it) } }
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        APM.start(
            context = this,
            config = ApmConfig(
                appId = BuildConfig.APPLICATION_ID,
                appVersion = BuildConfig.VERSION_NAME,
                appBuild = BuildConfig.VERSION_CODE.toString(),
                // A59: set per machine in the gitignored local.properties (`apm.ingestUrl`,
                // `apm.appKey`; see app/build.gradle.kts). Without them: the local HTTPS ingest
                // server of TESTING-ON-DEVICE.md, whose certificate the debug build trusts
                // (src/debug/res/xml/network_security_config.xml). For the staging backend
                // (https://mapm.sg-edts.com, office VPN only) set both, from the keyctl app key.
                ingestUrl = BuildConfig.APM_INGEST_URL,
                appKey = BuildConfig.APM_APP_KEY,
                // MOB-26. Takes effect only in a debuggable build — the release APK below ignores
                // it, which is the point of the requirement.
                debugLogging = true
            )
        )
    }
}
