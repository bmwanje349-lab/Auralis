# Releasing Auralis

Debug builds come from CI on every push. A store release must be signed with a key only you hold.

1. Create a keystore once and back it up somewhere safe. If you lose it you can never update the app.

   ```bash
   keytool -genkeypair -v -keystore auralis-release.jks -alias auralis \
     -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Build a signed release (the keystore stays on your machine, never in git):

   ```bash
   export AURALIS_KEYSTORE=/path/to/auralis-release.jks
   export AURALIS_KEYSTORE_PASSWORD=...
   export AURALIS_KEY_ALIAS=auralis
   export AURALIS_KEY_PASSWORD=...
   gradle assembleRelease      # APK for direct distribution
   gradle bundleRelease        # AAB for Google Play
   ```

3. Raise `versionCode` in `app/build.gradle` for every release you upload.

Before selling: replace or license anything derived from third-party apps (see the fidelity document), and add a privacy policy URL to the store listing.

## Ads

Every build shows Google's test ads unless a release is built with your own AdMob IDs:

```bash
export AURALIS_ADMOB_APP_ID=ca-app-pub-XXXXXXXXXXXXXXXX~NNNNNNNNNN
export AURALIS_ADMOB_BANNER_ID=ca-app-pub-XXXXXXXXXXXXXXXX/NNNNNNNNNN
export AURALIS_ADMOB_REWARDED_ID=ca-app-pub-XXXXXXXXXXXXXXXX/NNNNNNNNNN
gradle bundleRelease
```

Set all three before uploading. Never tap your own live ads. Set up the consent message in AdMob under
Privacy & messaging, and declare ads and the advertising ID in Play Console.

## Premium

In Play Console create a one-time product with the ID `premium`, set its price and activate it.
Purchases only work in a build installed from a Play testing track.
