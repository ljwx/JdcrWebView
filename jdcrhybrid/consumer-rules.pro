# WebView calls these methods by their JavaScript names.
-keepattributes RuntimeVisibleAnnotations
-keepclassmembers class com.jdcr.hybrid.android.bridge.JsInterfaceTransport$Endpoint {
    @android.webkit.JavascriptInterface <methods>;
}
