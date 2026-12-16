package edts.apm.android.sdk.scrub

import edts.apm.android.sdk.core.Event
import edts.apm.android.sdk.core.EventContext
import edts.apm.android.sdk.core.EventType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/**
 * §6.1 SEC-01/03b/05/05b of docs/02-Mobile-SDK.md.
 */
class ScrubberTest {

    // ─── redact() — SEC-05 ──────────────────────────────────────────────────

    @Test fun `redacts 08xx Indonesian phone number`() {
        val out = Scrubber.redact("Gagal mengirim OTP ke 08123456789")
        assertEquals("Gagal mengirim OTP ke [REDACTED]", out)
    }

    @Test fun `redacts plus62 Indonesian phone number`() {
        val out = Scrubber.redact("contact +6281234567890 for help")
        assertEquals("contact [REDACTED] for help", out)
    }

    @Test fun `redacts email address`() {
        val out = Scrubber.redact("user robert.maramis@example.com failed login")
        assertEquals("user [REDACTED] failed login", out)
    }

    @Test fun `redacts JWT-like token`() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dQw4w9WgXcQrZ1a2b3c"
        val out = Scrubber.redact("token=$jwt")
        assertEquals("token=[REDACTED]", out)
    }

    @Test fun `redacts bare digit run of 10 or more`() {
        val out = Scrubber.redact("order id 9988776655 confirmed")
        assertEquals("order id [REDACTED] confirmed", out)
    }

    @Test fun `does not redact short digit runs`() {
        val out = Scrubber.redact("retry count 42 of 100")
        assertEquals("retry count 42 of 100", out)
    }

    @Test fun `leaves plain text untouched`() {
        val out = Scrubber.redact("network timeout while loading profile")
        assertEquals("network timeout while loading profile", out)
    }

    @Test fun `redacts multiple occurrences in one string`() {
        val out = Scrubber.redact("call 08123456789 or email a@b.com")
        assertEquals("call [REDACTED] or email [REDACTED]", out)
    }

    // ─── normalizePath() — SEC-03b ──────────────────────────────────────────

    @Test fun `normalizes long numeric path segment to id placeholder`() {
        assertEquals("/user/{id}/profile", Scrubber.normalizePath("/user/628123456789/profile"))
    }

    @Test fun `normalizes UUID path segment to id placeholder`() {
        assertEquals(
            "/orders/{id}",
            Scrubber.normalizePath("/orders/A1B2C3D4-E5F6-7890-ABCD-EF1234567890")
        )
    }

    @Test fun `normalizes a short numeric segment but keeps the version segment`() {
        // Was "preserves short numeric ..." under the old >=5-digit rule. SEC-03b (2026-10-12)
        // drops that threshold: any digit makes an id, and only the version segment is exempt.
        assertEquals("/api/v2/items/{id}", Scrubber.normalizePath("/api/v2/items/1"))
    }

    @Test fun `preserves non-identity segments`() {
        assertEquals("/api/v2/items", Scrubber.normalizePath("/api/v2/items"))
    }

    @Test fun `normalizes segment containing an email to id placeholder`() {
        assertEquals("/users/{id}/settings", Scrubber.normalizePath("/users/a@b.com/settings"))
    }

    // ─── scrubQueryParams() — SEC-03 ────────────────────────────────────────

    @Test fun `redacts query values by default keeping only names`() {
        assertEquals("msisdn=[redacted]&otp=[redacted]", Scrubber.scrubQueryParams("msisdn=0812xxxx&otp=1234"))
    }

    @Test fun `keeps allowlisted parameter values`() {
        val out = Scrubber.scrubQueryParams("page=2&msisdn=0812xxxx", valueAllowlist = setOf("page"))
        assertEquals("page=2&msisdn=[redacted]", out)
    }

    @Test fun `passes through flag-only parameters without a value`() {
        assertEquals("debug", Scrubber.scrubQueryParams("debug"))
    }

    @Test fun `returns null and empty query unchanged`() {
        assertNull(Scrubber.scrubQueryParams(null))
        assertEquals("", Scrubber.scrubQueryParams(""))
    }

    // ─── scrubEvent() — SEC-01/05/05b ───────────────────────────────────────

    private fun makeEvent(attrs: kotlinx.serialization.json.JsonObject, ctx: EventContext = EventContext()) = Event(
        eventId  = "evt-1",
        type     = EventType.ERROR,
        tsClient = "2026-09-07T00:00:00.000Z",
        seq      = 1L,
        attrs    = attrs,
        ctx      = ctx
    )

    @Test fun `scrubs string attrs values but leaves numbers and booleans intact`() {
        val event = makeEvent(buildJsonObject {
            put("message", "Gagal mengirim OTP ke 08123456789")
            put("status_code", 500)
            put("retriable", true)
        })

        val scrubbed = Scrubber.scrubEvent(event)

        assertEquals("Gagal mengirim OTP ke [REDACTED]", scrubbed.attrs.getValue("message").jsonPrimitive.content)
        assertEquals("500", scrubbed.attrs.getValue("status_code").jsonPrimitive.content)
        assertEquals("true", scrubbed.attrs.getValue("retriable").jsonPrimitive.content)
    }

    @Test fun `scrubs strings inside nested objects and arrays`() {
        val event = makeEvent(buildJsonObject {
            put("nested", buildJsonObject { put("phone", "08123456789") })
            put("list", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("user a@b.com"))
            })
        })

        val scrubbed = Scrubber.scrubEvent(event)

        val nested = scrubbed.attrs.getValue("nested") as kotlinx.serialization.json.JsonObject
        assertEquals("[REDACTED]", nested.getValue("phone").jsonPrimitive.content)
        val list = scrubbed.attrs.getValue("list") as kotlinx.serialization.json.JsonArray
        assertEquals("user [REDACTED]", list[0].jsonPrimitive.content)
    }

    @Test fun `scrubs developer-set screen name (leak vector called out in spec)`() {
        val event = makeEvent(
            attrs = buildJsonObject {},
            ctx = EventContext(screen = "OTPVerification-08123456789")
        )

        val scrubbed = Scrubber.scrubEvent(event)

        assertEquals("OTPVerification-[REDACTED]", scrubbed.ctx.screen)
    }

    @Test fun `scrubEvent is a no-op on attrs without PII`() {
        val event = makeEvent(buildJsonObject { put("host", "api.example.com") })
        val scrubbed = Scrubber.scrubEvent(event)
        assertEquals("api.example.com", scrubbed.attrs.getValue("host").jsonPrimitive.content)
    }

    // ─── A57 — code names in a crash are not PII ───────────────────────────

    private val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dBjftJeZ4CVPmB92K27uhbUJU1p1r_wW1gFWFOEjXk"

    private val nativeFile = "/data/app/~~kM3vQ9xA2bT8yR5wL1nE0g==/com.bankexample.mobilebanking_superapp.production_release-Zp4XcV7bN2mQ8sW1eR6tYu==/lib/arm64/libnative_crypto.so"

    private val nativeSymbol = "_ZN6crypto10RingBufferILm1099511627776EE4pushEv"

    /** Shaped like JvmCrashHandler's attrs, with the class names seen cut on the dev backend (feat-048). */
    private fun crashEvent(type: EventType = EventType.CRASH) = Event(
        eventId = "evt-crash", type = type, tsClient = "2026-12-16T00:00:00.000Z", seq = 1L,
        attrs = kotlinx.serialization.json.Json.parseToJsonElement("""
            {"crash_type":"exception",
             "name":"edts.klikidm.android.feature_splash.databinding.ProfileLoadingException",
             "reason":"token $jwt for 08123456789 at edts.klikidm.android.feature_splash.databinding.ActivitySplashBinding",
             "is_fatal":true,
             "app_packages":["edts.klikidm.android","edts.klikidm.dev.android","edts.poinkusdk_internal.analytics_module.reporting_core"],
             "threads":[{"index":0,"crashed":true,"name":"OkHttp https://api.example.com/users/a@b.com",
               "frames":[
                 {"index":0,"object_name":"edts.klikidm.android.feature_splash.databinding.ActivitySplashBinding","is_app":true,"symbol_name":"inflate","file":"ActivitySplashBinding.java","line":12},
                 {"index":1,"object_name":"androidx.work.impl.constraints.controllers.ConstraintController${'$'}track${'$'}1","is_app":false,"symbol_name":"invokeSuspend","file":"ConstraintController.kt","line":3},
                 {"index":2,"object_name":"com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService","is_app":false,"symbol_name":"onStartJob","file":"JobInfoSchedulerService.java","line":7},
                 {"index":3,"object_name":"libnative_crypto.so","is_app":true,"symbol_name":"_ZN6crypto10RingBufferILm1099511627776EE4pushEv","file":"/data/app/~~kM3vQ9xA2bT8yR5wL1nE0g==/com.bankexample.mobilebanking_superapp.production_release-Zp4XcV7bN2mQ8sW1eR6tYu==/lib/arm64/libnative_crypto.so","line":0}
               ]}],
             "breadcrumbs":"[{\"message\":\"login a@b.com\"}]"}
        """.trimIndent()) as kotlinx.serialization.json.JsonObject,
        ctx = EventContext()
    )

    private fun frames(e: Event) = (e.attrs.getValue("threads") as kotlinx.serialization.json.JsonArray)[0]
        .let { it as kotlinx.serialization.json.JsonObject }.getValue("frames") as kotlinx.serialization.json.JsonArray

    private fun field(frame: kotlinx.serialization.json.JsonElement, key: String) =
        (frame as kotlinx.serialization.json.JsonObject).getValue(key).jsonPrimitive.content

    @Test fun `a crash keeps its frames' class, method and file names whole`() {
        // Each name below is one the patterns would cut — otherwise this test proves nothing.
        for (n in listOf(
            "edts.klikidm.android.feature_splash.databinding.ActivitySplashBinding",
            "androidx.work.impl.constraints.controllers.ConstraintController\$track\$1",
            "com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService",
            "edts.klikidm.android.feature_splash.databinding.ProfileLoadingException",
            "edts.poinkusdk_internal.analytics_module.reporting_core",
            nativeFile,
            nativeSymbol
        )) assertTrue(n, Scrubber.redact(n).contains("[REDACTED]"))

        val scrubbed = Scrubber.scrubEvent(crashEvent())

        val f = frames(scrubbed)
        assertEquals("edts.klikidm.android.feature_splash.databinding.ActivitySplashBinding", field(f[0], "object_name"))
        assertEquals("androidx.work.impl.constraints.controllers.ConstraintController\$track\$1", field(f[1], "object_name"))
        assertEquals("com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService", field(f[2], "object_name"))
        assertEquals("inflate", field(f[0], "symbol_name"))
        assertEquals("ActivitySplashBinding.java", field(f[0], "file"))
        assertEquals(nativeFile, field(f[3], "file"))
        assertEquals(nativeSymbol, field(f[3], "symbol_name"))   // mangled C++, a template argument of 13 digits   // a tombstone's mapped file, package with three long segments
        assertEquals("edts.klikidm.android.feature_splash.databinding.ProfileLoadingException", scrubbed.attrs.getValue("name").jsonPrimitive.content)
        assertEquals(
            listOf("edts.klikidm.android", "edts.klikidm.dev.android", "edts.poinkusdk_internal.analytics_module.reporting_core"),
            (scrubbed.attrs.getValue("app_packages") as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content }
        )
    }

    @Test fun `a crash still scrubs its reason, thread names and breadcrumbs`() {
        val scrubbed = Scrubber.scrubEvent(crashEvent())

        val reason = scrubbed.attrs.getValue("reason").jsonPrimitive.content
        assertFalse(reason, reason.contains("eyJhbGci") || reason.contains("08123456789"))
        val thread = (scrubbed.attrs.getValue("threads") as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonObject
        assertEquals("OkHttp https://api.example.com/users/[REDACTED]", thread.getValue("name").jsonPrimitive.content)
        assertFalse(scrubbed.attrs.getValue("breadcrumbs").jsonPrimitive.content.contains("a@b.com"))
    }

    @Test fun `the exemption is for crash events only - the same names in an error event are scrubbed`() {
        val scrubbed = Scrubber.scrubEvent(crashEvent(type = EventType.ERROR))

        assertTrue(field(frames(scrubbed)[0], "object_name").contains("[REDACTED]"))
        assertTrue(scrubbed.attrs.getValue("name").jsonPrimitive.content.contains("[REDACTED]"))
    }

    @Test fun `a code-name field of an unexpected shape is scrubbed, not passed`() {
        val event = Event(
            eventId = "evt-odd", type = EventType.CRASH, tsClient = "2026-12-16T00:00:00.000Z", seq = 1L,
            attrs = buildJsonObject {
                put("name", buildJsonObject { put("email", "a@b.com") })
                put("threads", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject { put("frames", kotlinx.serialization.json.buildJsonArray {
                        add(buildJsonObject { put("symbol_name", buildJsonObject { put("phone", "08123456789") }) })
                    }) })
                })
            },
            ctx = EventContext()
        )
        val s = Scrubber.scrubEvent(event).attrs.toString()
        assertFalse(s, s.contains("a@b.com") || s.contains("08123456789"))
    }
}
