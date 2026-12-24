package com.auralis

import android.content.Context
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

/** Premium is bought once through Google Play. What Play last said is remembered, so it also works offline. */
internal class Premium(private val app: MainActivity, private val changed: () -> Unit) {
    private val saved = app.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private var product: ProductDetails? = null

    val owned: Boolean get() = saved.getBoolean(OWNED, false)
    val price: String? get() = product?.oneTimePurchaseOfferDetails?.formattedPrice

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

    /** Asks Play what this account owns; a refunded purchase is no longer in the answer. */
    fun restore(tell: Boolean = false) {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        client.queryPurchasesAsync(params) { result, purchases ->
            app.runOnUiThread {
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    if (tell) app.toast("Google Play could not be reached")
                } else {
                    val mine = purchases.filter { isPremium(it) }
                    mine.forEach { acknowledge(it) }
                    set(mine.isNotEmpty())
                    if (tell) app.toast(if (mine.isEmpty()) "No premium purchase found" else "Premium restored")
                }
            }
        }
    }

    fun buy() {
        val details = product
        if (details == null) {
            app.toast("Premium is not available right now. Try again in a moment.")
            connect()
            return
        }
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details)
        details.oneTimePurchaseOfferDetails?.offerToken?.takeIf { it.isNotEmpty() }?.let { item.setOfferToken(it) }
        client.launchBillingFlow(app, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build())
    }

    private fun isPremium(purchase: Purchase) =
        PRODUCT in purchase.products && purchase.purchaseState == Purchase.PurchaseState.PURCHASED

    private fun take(purchase: Purchase) {
        if (!isPremium(purchase)) return
        acknowledge(purchase)
        app.runOnUiThread { set(true) }
    }

    /** Play gives the money back if a purchase is not acknowledged within three days. */
    private fun acknowledge(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()) { }
    }

    private fun set(value: Boolean) {
        if (app.isDestroyed || value == owned) return
        saved.edit().putBoolean(OWNED, value).apply()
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
    }
}
