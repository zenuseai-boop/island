# AndroidIsland v2

Includes both the **updated interactive HTML preview** (`androidisland_interactive_preview-v2.html`) and the **Git-ready Android Kotlin project** with GitHub Actions APK build workflow.

## What's Fixed in v2
1. **Smooth Step Sliders:** Replaced mid-drag frame cancellations with a persistent animation loop (`StepSliderView.kt` & HTML canvas) and anchored press halo.
2. **Compact Volume Island:** Shrunk from `262x52dp` to a sleek `188x34dp` pill with live horizontal scrubbing.
3. **Two-Way Drag & Drop Clipboard:** Drag text/images **into** the top Island to save them, and drag cards **out** to apps (with automatic Accessibility Auto-Paste & `ACTION_SEND` Share Intent fallback for unsupported apps).
4. **Sequential Blur Notification + Universal Corner Radius:** Notifications animate in sequence (**Avatar → App Badge → Sender → Message → Time/Dot**) with blur-in choreography, and the unified **Corner radius (`4–38 dp`)** applies to every island box including expanded notification and clipboard.

## Build APK via GitHub Actions
Push this folder to a GitHub repository — `.github/workflows/build-apk.yml` automatically sets up JDK 17 + Gradle 8.9 and uploads `AndroidIsland-v2-debug-apk`.
