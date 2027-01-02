// planetvpn_breakdown.js — Ami recipe for PLANET VPN (com.freevpnplanet 8.6.7).
//
// What this recipe does:
//   1. Captures the live VLESS+REALITY V2Ray config to the event log
//      (so you can plug the server credentials into any V2Ray client).
//   2. Blocks every 3rd-party ad load path we've seen: AdMob interstitial,
//      app-open, rewarded, BaseAdView, AdLoader (banner), Unity Ads.
//   3. Constructs a fake `IapEntitlement` and spoofs `Encore.currentEntitlement()`
//      to return it — makes the internal SDK see a "premium" user.
//
// Known limits of v1:
//   - UI is partly state-cached; the upsell card may still show until a
//     configuration change / dx_hot_reload. The V2Ray session time cap is
//     enforced server-side, so time limit cannot be bypassed from the client
//     alone — you'd need to reconnect to rotate sessions.
//   - First-party banner placements that are inlined in the Compose tree
//     may not be covered by BaseAdView hook.
//
// Load from the host:
//   dx_load path=mcp-server/recipes/planetvpn_breakdown.js target=com.freevpnplanet
//
// Tested live on:
//   Infinix GT 30 Pro (X6873), Android 16, JingMatrix Vector 2.2 + LSPosed API 102.
//   com.freevpnplanet 8.6.7, PID verified via `dx_targets`.

log("planetvpn_breakdown: loaded @ pid=" + $pid + " pkg=" + $pkg);

// ------------------------------------------------------------ V2Ray config capture

hook({
  class: "libv2ray.CoreController",
  method: "startLoop",
  params: ["java.lang.String", "int"],
  action: "log",
  log_args: true,
  hook_id: "capture_v2ray_config"
});
log("planetvpn_breakdown: v2ray startLoop capture armed");

// ------------------------------------------------------------ Ads

var AD_LOAD_HOOKS = [
  ["com.google.android.gms.ads.interstitial.InterstitialAd", "load", "kill_interstitial"],
  ["com.google.android.gms.ads.appopen.AppOpenAd",            "load", "kill_appopen"],
  ["com.google.android.gms.ads.rewarded.RewardedAd",          "load", "kill_rewarded"],
  ["com.google.android.gms.ads.BaseAdView",                   "loadAd", "kill_baseadview"],
  ["com.google.android.gms.ads.AdLoader",                     "loadAd", "kill_adloader"]
];

for (var i = 0; i < AD_LOAD_HOOKS.length; i++) {
  var h = AD_LOAD_HOOKS[i];
  try {
    hook({
      class: h[0],
      method: h[1],
      action: "spoof",
      return_json: "null",
      hook_id: h[2]
    });
  } catch (e) {
    log("planetvpn_breakdown: ad hook " + h[2] + " failed: " + e);
  }
}

// ------------------------------------------------------------ Premium spoof

var fakeEntitlement = null;
try {
  var cl = Packages.android.app.ActivityThread.currentApplication().getClassLoader();
  var IapClass = cl.loadClass("com.encorekit.encore.IapEntitlement");
  var ctors = IapClass.getDeclaredConstructors();
  for (var ci = 0; ci < ctors.length; ci++) {
    var ps = ctors[ci].getParameterTypes();
    if (+ps.length == 3) {
      var ok = true;
      for (var j = 0; j < 3; j++) {
        if (String(ps[j].getName()) != "java.lang.String") { ok = false; break; }
      }
      if (ok) {
        ctors[ci].setAccessible(true);
        fakeEntitlement = ctors[ci].newInstance(
          "com.freevpnplanet.premium_monthly",
          "premium_offer_ami",
          "premium_base_monthly"
        );
        log("planetvpn_breakdown: fake IapEntitlement = " + fakeEntitlement);
        break;
      }
    }
  }
} catch (e) {
  log("planetvpn_breakdown: IapEntitlement build failed: " + e);
}

if (fakeEntitlement !== null) {
  hook({
    class: "com.encorekit.encore.Encore",
    method: "currentEntitlement",
    after: function (inv) {
      inv.replace(fakeEntitlement);
    },
    hook_id: "spoof_current_entitlement"
  });
}

hook({
  class: "com.encorekit.encore.core.canonical.user.UserAttributes",
  method: "getSubscriptionTier",
  action: "spoof",
  return_json: "\"premium\"",
  hook_id: "spoof_subscription_tier"
});

hook({
  class: "com.encorekit.encore.Encore",
  method: "isClaimEnabled",
  action: "spoof",
  return_json: "true",
  hook_id: "spoof_claim_enabled"
});

log("planetvpn_breakdown: recipe done — " +
    (fakeEntitlement !== null ? "premium spoof armed" : "premium spoof disabled (no IapEntitlement)"));
