package com.auralis

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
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
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/** What the subscription costs, and the free time before it when this account may still have it. */
internal class Plan(val token: String, val price: String, val period: String, val freeFor: String?)

/**
 * Premium comes from Google Play, either bought once or as a subscription that starts with a free trial. What Play
 * last said is remembered, so it also works offline.
 */
internal class Premium(private val app: MainActivity, private val changed: () -> Unit) {
    private val saved = app.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private var product: ProductDetails? = null
    private var monthly: ProductDetails? = null

    /** Premium comes from a subscription, which the listener can manage or cancel in Google Play. */
    val subscribed: Boolean get() = saved.getBoolean(SUBSCRIBED, false)

    /**
     * The offer to show. Once Play has answered it is Play's own, in the currency the listener will be charged in,
     * and it has a free trial only for an account that may still have one. Until then it is the list price in USD.
     */
    val plan: Plan get() = playPlan() ?: LIST_PLAN

    private fun playPlan(): Plan? {
        val offers = monthly?.subscriptionOfferDetails.orEmpty()
        val offer = offers.firstOrNull { o -> o.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L } }
            ?: offers.firstOrNull() ?: return null
        val phases = offer.pricingPhases.pricingPhaseList
        val paid = phases.lastOrNull { it.priceAmountMicros > 0L } ?: return null
        val free = phases.firstOrNull { it.priceAmountMicros == 0L }?.let { PlanPeriod.words(it.billingPeriod) }
        return Plan(offer.offerToken, paid.formattedPrice, paid.billingPeriod, free)
    }

    val owned: Boolean get() = saved.getBoolean(OWNED, false)
    val price: String get() = product?.oneTimePurchaseOfferDetails?.formattedPrice ?: LIST_ONCE

    private val client = BillingClient.newBuilder(app.applicationContext)
        .setListener { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) purchases?.forEach { take(it) }
        }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    fun connect() = client.startConnection(object : BillingClientStateListener {
        override fun onBillingSetupFinished(result: BillingResult) {
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return
            loadProduct()
            loadPlan()
            restore()
        }

        override fun onBillingServiceDisconnected() = Unit
    })

    private fun loadProduct() {
        val wanted = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRODUCT).setProductType(BillingClient.ProductType.INAPP).build()
        client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(wanted)).build()) { _, found ->
            app.runOnUiThread { product = found.productDetailsList.firstOrNull() }
        }
    }

    private fun loadPlan() {
        val wanted = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(SUBSCRIPTION).setProductType(BillingClient.ProductType.SUBS).build()
        client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(wanted)).build()) { _, found ->
            app.runOnUiThread {
                monthly = found.productDetailsList.firstOrNull()
                if (!app.isDestroyed) app.listsChanged()  // the Library pill may need other words
            }
        }
    }

    /** Opens Google Play's sheet for the subscription, with the free trial when [plan] has one. */
    fun subscribe() {
        val details = monthly
        val offer = playPlan()
        if (details == null || offer == null) {
            unavailable()
            return
        }
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).setOfferToken(offer.token)
        client.launchBillingFlow(app, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build())
    }

    fun unavailable() {
        app.toast("Premium is not available right now. Try again in a moment.")
        connect()
    }

    fun manage() {
        val page = "https://play.google.com/store/account/subscriptions?sku=$SUBSCRIPTION&package=${app.packageName}"
        runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
    }

    /** Asks Play what this account owns; a refunded purchase is no longer in the answer. */
    fun restore(tell: Boolean = false) {
        // Both kinds must answer: with only one, a paying listener could be taken for one who is not.
        query(BillingClient.ProductType.INAPP, tell) { once ->
            query(BillingClient.ProductType.SUBS, tell) { running ->
                val mine = (once + running).filter { isPremium(it) }
                mine.forEach { acknowledge(it) }
                set(mine.isNotEmpty(), running.any { isPremium(it) })
                if (tell) app.toast(if (mine.isEmpty()) "No premium purchase found" else "Premium restored")
            }
        }
    }

    private fun query(type: String, tell: Boolean, answer: (List<Purchase>) -> Unit) {
        val params = QueryPurchasesParams.newBuilder().setProductType(type).build()
        client.queryPurchasesAsync(params) { result, purchases ->
            app.runOnUiThread {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) answer(purchases)
                else if (tell) app.toast("Google Play could not be reached")
            }
        }
    }

    fun buy() {
        val details = product
        if (details == null) {
            unavailable()
            return
        }
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details)
        details.oneTimePurchaseOfferDetails?.offerToken?.takeIf { it.isNotEmpty() }?.let { item.setOfferToken(it) }
        client.launchBillingFlow(app, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build())
    }

    private fun isPremium(purchase: Purchase) =
        (PRODUCT in purchase.products || SUBSCRIPTION in purchase.products) && purchase.purchaseState == Purchase.PurchaseState.PURCHASED &&
            signedByPlay(purchase)

    /**
     * True when Google Play signed the purchase with this app's licence key. Builds without the key (debug and
     * fast) skip the check; a release build cannot be made without it.
     */
    private fun signedByPlay(purchase: Purchase): Boolean {
        if (BuildConfig.PLAY_KEY.isEmpty()) return true
        return runCatching {
            val key = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(Base64.decode(BuildConfig.PLAY_KEY, Base64.DEFAULT)))
            Signature.getInstance("SHA1withRSA").run {
                initVerify(key)
                update(purchase.originalJson.toByteArray(Charsets.UTF_8))
                verify(Base64.decode(purchase.signature, Base64.DEFAULT))
            }
        }.getOrDefault(false)
    }

    private fun take(purchase: Purchase) {
        if (!isPremium(purchase)) return
        acknowledge(purchase)
        app.runOnUiThread { set(true, subscribed || SUBSCRIPTION in purchase.products) }
    }

    /** Play gives the money back if a purchase is not acknowledged within three days. */
    private fun acknowledge(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) { }
    }

    private fun set(value: Boolean, bySubscription: Boolean) {
        if (app.isDestroyed || (value == owned && bySubscription == subscribed)) return
        saved.edit().putBoolean(OWNED, value).putBoolean(SUBSCRIBED, bySubscription).apply()
        changed()
    }

    fun destroy() = client.endConnection()

    companion object {
        /** What Play last said, for code that has no window, such as the player. */
        fun isOwned(context: Context): Boolean =
            context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getBoolean(OWNED, false)

        private const val STORE = "auralis.premium"
        private const val PRODUCT = "premium"
        private const val OWNED = "owned"
        private const val SUBSCRIBED = "subscribed"
        /** The subscription's product ID in Play Console. */
        private const val SUBSCRIPTION = "premium_monthly"
        /** The prices to set in Play Console; change both places together. */
        private const val LIST_ONCE = "US\$4.99"
        private val LIST_PLAN = Plan("", "US\$0.99", "P1M", "1 month")
    }
}
