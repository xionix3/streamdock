# Eigene Klassen behalten ihre Namen, damit Fehlerberichte lesbar sind (der Code ist ohnehin offen); gekürzt wird weiterhin
-keep,allowshrinking,allowoptimization class at.streamdock.** { *; }

# OkHttp / Okio
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
