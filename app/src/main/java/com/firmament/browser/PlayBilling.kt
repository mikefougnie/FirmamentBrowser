package com.firmament.browser

import android.app.Activity
import android.content.Context
import android.os.Build
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * Firmament Premium through Google Play: a monthly and a yearly subscription and a lifetime
 * one-time purchase. Used only when the app was installed from Google Play (Play's rules require
 * its own billing there); copies from anywhere else use licence keys (see [Premium]).
 *
 * The product IDs must match the ones created in Play Console (see PLAY-SETUP.txt).
 * Entitlement is checked on device each launch: active subscription or lifetime purchase = Premium.
 */
object PlayBilling {
    const val MONTHLY = "premium_monthly"
    const val YEARLY = "premium_yearly"
    const val LIFETIME = "premium_lifetime"

    class Plan(val id: String, val title: String, val price: String, val details: ProductDetails, val offerToken: String?)

    private var client: BillingClient? = null
    private var app: Context? = null
    @Volatile var plans: List<Plan> = emptyList(); private set

    /** True when this copy came from Google Play (so Play Billing must be used for Premium). */
    fun fromPlay(c: Context): Boolean = when (BuildConfig.STORE) {
        "play" -> true
        "github" -> false
        else -> runCatching {
            val pm = c.packageManager
            val installer = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(c.packageName).installingPackageName
                            else @Suppress("DEPRECATION") pm.getInstallerPackageName(c.packageName)
            installer == "com.android.vending" || installer == "com.google.android.feedback"
        }.getOrDefault(false)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("premium", Context.MODE_PRIVATE)
    /** The last answer from Play (kept so Premium works offline between checks). */
    fun entitled(c: Context) = prefs(c).getBoolean("play", false)
    private fun setEntitled(c: Context, on: Boolean) {
        val was = entitled(c)
        prefs(c).edit().putBoolean("play", on).putString("playProduct", if (on) prefs(c).getString("playProduct", "") else "").apply()
        if (was != on) Premium.changed()
    }

    fun start(c: Context) {
        if (client != null || !fromPlay(c)) return
        app = c.applicationContext
        val bc = BillingClient.newBuilder(c.applicationContext)
            .setListener { result, purchases -> if (result.responseCode == BillingClient.BillingResponseCode.OK) purchases?.forEach { handle(it) } }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
        client = bc
        bc.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(r: BillingResult) {
                if (r.responseCode != BillingClient.BillingResponseCode.OK) return
                refresh(); loadPlans()
            }
            override fun onBillingServiceDisconnected() {}
        })
    }

    /** Ask Play what this account owns; Premium follows the answer. */
    fun refresh(done: ((Boolean) -> Unit)? = null) {
        val bc = client ?: return done?.invoke(false) ?: Unit
        val c = app ?: return
        var owned = false; var pending = 2; var ok = true
        fun finish() { if (--pending == 0) { if (ok) setEntitled(c, owned); done?.invoke(owned) } }
        for (type in listOf(BillingClient.ProductType.SUBS, BillingClient.ProductType.INAPP)) {
            bc.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { r, list ->
                if (r.responseCode != BillingClient.BillingResponseCode.OK) ok = false
                list.forEach { p ->
                    if (p.purchaseState == Purchase.PurchaseState.PURCHASED && p.products.any { it in setOf(MONTHLY, YEARLY, LIFETIME) }) {
                        owned = true; prefs(c).edit().putString("playProduct", p.products.first()).apply()
                        acknowledge(p)
                    }
                }
                finish()
            }
        }
    }

    private fun handle(p: Purchase) {
        val c = app ?: return
        if (p.purchaseState != Purchase.PurchaseState.PURCHASED) {
            if (p.purchaseState == Purchase.PurchaseState.PENDING)
                MainActivity.instance?.notice("Your purchase is pending. Premium unlocks as soon as Google Play confirms the payment.", true)
            return
        }
        prefs(c).edit().putString("playProduct", p.products.firstOrNull() ?: "").apply()
        acknowledge(p)
        setEntitled(c, true)
        MainActivity.instance?.notice("Firmament Premium unlocked. Thank you!", true)
    }

    /** Play refunds purchases that aren't acknowledged within 3 days. */
    private fun acknowledge(p: Purchase) {
        if (p.isAcknowledged) return
        client?.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) { }
    }

    private fun loadPlans() {
        val bc = client ?: return
        val found = java.util.concurrent.ConcurrentHashMap<String, Plan>()
        var pending = 2
        fun done() { if (--pending == 0) plans = listOf(MONTHLY, YEARLY, LIFETIME).mapNotNull { found[it] } }
        fun q(type: String, ids: List<String>) = QueryProductDetailsParams.newBuilder().setProductList(ids.map {
            QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(type).build()
        }).build()
        bc.queryProductDetailsAsync(q(BillingClient.ProductType.SUBS, listOf(MONTHLY, YEARLY))) { _, res ->
            res.productDetailsList.forEach { pd ->
                val offer = pd.subscriptionOfferDetails?.firstOrNull()
                val price = offer?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice ?: ""
                val per = if (pd.productId == YEARLY) "/year" else "/month"
                found[pd.productId] = Plan(pd.productId, if (pd.productId == YEARLY) "Yearly" else "Monthly", "$price$per", pd, offer?.offerToken)
            }
            done()
        }
        bc.queryProductDetailsAsync(q(BillingClient.ProductType.INAPP, listOf(LIFETIME))) { _, res ->
            res.productDetailsList.forEach { pd ->
                val offer = pd.oneTimePurchaseOfferDetailsList?.firstOrNull()
                found[pd.productId] = Plan(pd.productId, "Lifetime", "${offer?.formattedPrice ?: ""} once", pd, offer?.offerToken)
            }
            done()
        }
    }

    fun buy(a: Activity, plan: Plan) {
        val bc = client ?: return
        val p = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(plan.details)
        plan.offerToken?.let { p.setOfferToken(it) }
        bc.launchBillingFlow(a, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(p.build())).build())
    }

    /** Play's own page for managing (or cancelling) the subscription. */
    fun manageUrl(c: Context): String {
        val sku = prefs(c).getString("playProduct", "") ?: ""
        return if (sku == LIFETIME || sku.isBlank()) "https://play.google.com/store/account/orderhistory"
               else "https://play.google.com/store/account/subscriptions?sku=$sku&package=${c.packageName}"
    }
    fun ownsLifetime(c: Context) = prefs(c).getString("playProduct", "") == LIFETIME
}
