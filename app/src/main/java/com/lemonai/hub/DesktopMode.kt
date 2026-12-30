package com.lemonai.hub

import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * "Desktop site", as in Chrome. The name of the browser alone is not enough for that: it also tells
 * sites in a second way that it runs on a phone, and it lays pages out as narrow as the phone is.
 */
object DesktopMode {
    private const val WIDTH = 1280

    /** The version of the browser that is really there. Sites turn very old ones away. */
    fun versionIn(agent: String) = Regex("Chrome/(\\d+)").find(agent)?.groupValues?.get(1) ?: "131"

    fun agent(version: String) = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0 Safari/537.36"

    /** Gives the page the width of a computer screen, whatever the page itself asks for. */
    const val WIDE_JS = """(() => {
  if (window.top !== window) return;
  const wanted = 'width=$WIDTH';
  const widen = () => {
    const all = [...document.querySelectorAll('meta[name=viewport]')];
    if (!all.length && document.head) {
      const meta = document.createElement('meta');
      meta.name = 'viewport';
      meta.content = wanted;
      document.head.appendChild(meta);
    }
    for (const meta of all) if (!(meta.content + ',').startsWith(wanted + ',')) meta.content = wanted;
  };
  widen();
  new MutationObserver(widen).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['content'] });
})();"""

    /** What sites are told besides the name of the browser: a computer, not a phone. */
    fun metadata(version: String): UserAgentMetadata {
        fun brand(name: String, major: String) = UserAgentMetadata.BrandVersion.Builder().setBrand(name).setMajorVersion(major).setFullVersion("$major.0.0.0").build()
        return UserAgentMetadata.Builder()
            .setBrandVersionList(listOf(brand("Chromium", version), brand("Google Chrome", version), brand("Not A(Brand", "99")))
            .setFullVersion("$version.0.0.0").setPlatform("Linux").setPlatformVersion("").setArchitecture("x86").setBitness(64)
            .setModel("").setMobile(false).build()
    }

    /** Before the first page is loaded. [sites] are the origins that get the wide page. */
    fun use(web: WebView, context: Context, sites: Set<String>) {
        val version = versionIn(runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty())
        web.settings.userAgentString = agent(version)
        // Old versions of Android's browser know neither. They stay as they were.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            WebSettingsCompat.setUserAgentMetadata(web.settings, metadata(version))
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(web, WIDE_JS, sites)
    }
}
