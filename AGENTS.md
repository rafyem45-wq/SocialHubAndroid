# SocialHub Android
- Kotlin + Jetpack Compose + Gradle Kotlin DSL. Each platform = android.webkit.WebView via AndroidView.
- Account isolation: androidx.webkit Profiles (ProfileStore.getOrCreateProfile + WebViewCompat.setProfile).
  Check WebViewFeature.MULTI_PROFILE first; set profile BEFORE loading any URL.
- WebViews stay alive when switching platforms (no reload).
- Builds happen on GitHub Actions (.github/workflows/build.yml), not locally.
- Small steps only. Do not add features not requested. Do not rewrite working files.
