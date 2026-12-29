package org.aerovision.hub

import android.accounts.AccountManager
import android.app.admin.DevicePolicyManager
import android.content.pm.PackageManager
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/** Opt-in read-only Android management preflight. No account names, credentials or role changes. */
@RunWith(AndroidJUnit4::class)
class ManagedWifiEligibilityTest {
    @Test fun managementReceiverIsOptInAndOnlyInARemovableTestBuild() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val receiver = context.packageManager.getReceiverInfo(ComponentName(context, HubDeviceAdmin::class.java),
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.GET_META_DATA)
        assertEquals(BuildConfig.MANAGED_WIFI_SETUP, receiver.enabled)
        assertEquals(BuildConfig.MANAGED_WIFI_SETUP, context.applicationInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        assertEquals("android.permission.BIND_DEVICE_ADMIN", receiver.permission)
    }
    @Test fun provisionedOwnerCanOfferWifiControlsWithoutChangingTheNetwork() {
        assumeTrue("Requires managedNetworkCheck=true",
            InstrumentationRegistry.getArguments().getString("managedNetworkCheck") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(true, context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName))
        instrumentation.runOnMainSync {
            val capabilities = AndroidProvisioningWifi(context).capabilities()
            assertEquals("Permissions/location must be ready for the phone test", true, capabilities.scan)
            assertEquals(true, capabilities.configure)
            val link = AndroidProvisioningWifi(context).link()
            assertEquals("Wi-Fi should be connected for this bench check", WifiLinkState.CONNECTED, link.state)
            link.ssid?.let { assertEquals(true, WifiProvisioning.validSsid(it)) }
        }
    }
    @Test fun reportAccountCompatibilityWithoutChangingOwnershipOrLicensing() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires managedEligibility=true", args.getString("managedEligibility") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val accounts = context.getSystemService(AccountManager::class.java)
        val policy = context.getSystemService(DevicePolicyManager::class.java)
        val expected = args.getString("expectedSystemAccounts")?.toIntOrNull() ?: -1
        val before = policy.isDeviceOwnerApp(context.packageName)
        instrumentation.uiAutomation.adoptShellPermissionIdentity()
        val report = try {
            val visible = accounts.accounts
            val rows = visible.map { account ->
                fun feature(name: String): Boolean? = runCatching {
                    accounts.hasFeatures(account, arrayOf(name), null, null).getResult(10, TimeUnit.SECONDS)
                }.getOrNull()
                JSONObject().put("provider", account.type)
                    .put("owner_allowed", feature("android.account.DEVICE_OR_PROFILE_OWNER_ALLOWED") ?: JSONObject.NULL)
                    .put("owner_disallowed", feature("android.account.DEVICE_OR_PROFILE_OWNER_DISALLOWED") ?: JSONObject.NULL)
            }
            JSONObject().put("device_admin_feature", context.packageManager.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN))
                .put("expected_system_account_count", expected).put("visible_account_count", visible.size)
                .put("account_visibility_complete", expected >= 0 && visible.size == expected)
                .put("all_accounts_compatible", expected >= 0 && visible.size == expected &&
                    rows.all { it.opt("owner_allowed") == true && it.opt("owner_disallowed") == false })
                .put("accounts", JSONArray(rows)).put("already_device_owner", before)
        } finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
        File(context.filesDir, "wifi-owner-eligibility.json").writeText(report.toString(2))
        assertEquals("Read-only preflight changed ownership", before, policy.isDeviceOwnerApp(context.packageName))
    }
}
