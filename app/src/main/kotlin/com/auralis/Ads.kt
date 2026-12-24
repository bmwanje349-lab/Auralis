package com.auralis

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/** One banner above the mini player. Nothing is asked for until the consent rules allow it. */
internal class Ads(private val app: MainActivity) {
    val view = FrameLayout(app).apply { visibility = View.GONE }
    private val consent = UserMessagingPlatform.getConsentInformation(app)
    private var banner: AdView? = null
    private var started = false
    private var ready = false
    private var wanted = false
    private var rewarded: RewardedAd? = null
    private var loading = false

    val privacyOptionsRequired: Boolean
        get() = consent.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

    fun start() {
        consent.requestConsentInfoUpdate(app, ConsentRequestParameters.Builder().build(), {
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(app) { startSdk() }
        }, { startSdk() })
        // The answer from an earlier run is enough to start at once.
        startSdk()
    }

    private fun startSdk() {
        if (started || app.isDestroyed || !consent.canRequestAds()) return
        started = true
        Thread {
            MobileAds.initialize(app.applicationContext) {}
            app.runOnUiThread {
                if (!app.isDestroyed) {
                    ready = true
                    update()
                    loadRewarded()
                }
            }
        }.start()
    }

    fun show(on: Boolean) {
        wanted = on
        update()
    }

    fun update() {
        val on = wanted && ready && !app.premium.owned
        view.visibility = if (on) View.VISIBLE else View.GONE
        if (on && banner == null) load()
        if (on) banner?.resume() else banner?.pause()
    }

    private fun load() {
        val screen = app.resources.displayMetrics
        val width = (screen.widthPixels / screen.density).toInt()
        val ad = AdView(app)
        ad.adUnitId = BuildConfig.ADMOB_BANNER
        ad.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(app, width))
        view.addView(ad, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        ad.loadAd(AdRequest.Builder().build())
        banner = ad
    }

    fun loadRewarded() {
        if (!ready || loading || rewarded != null || app.premium.owned) return
        loading = true
        RewardedAd.load(app, BuildConfig.ADMOB_REWARDED, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                loading = false
                rewarded = ad
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                loading = false
            }
        })
    }

    /** [onEarned] runs after the ad is closed, and only if it was watched far enough to count. */
    fun showRewarded(onEarned: () -> Unit) {
        val ad = rewarded
        if (ad == null) {
            loadRewarded()
            app.toast("The ad is not ready yet. Check your internet and try again in a moment.")
            return
        }
        rewarded = null
        var earned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                loadRewarded()
                if (earned && !app.isDestroyed) onEarned()
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                loadRewarded()
                app.toast("The ad could not be shown. Try again.")
            }
        }
        ad.show(app) { earned = true }
    }

    fun showPrivacyOptions() = UserMessagingPlatform.showPrivacyOptionsForm(app) {}

    fun destroy() {
        banner?.destroy()
        banner = null
    }
}
