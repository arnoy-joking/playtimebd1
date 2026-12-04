# PlayTime Flix — Cloudstream Extension Repository

Cloudstream 3 VOD provider for **PlayTime Flix** (`http://flix.playtimebd.live`).

---

## Quick Setup on GitHub (Zero Configuration)

This repository includes a fully automated GitHub Actions workflow (`.github/workflows/build.yml`) that **automatically creates the `builds` branch**, compiles `PlayTimeFlixProvider.cs3`, and generates `repo.json` & `plugins.json` using your GitHub repository name — no manual file edits required.

### Option A — Push with Git (Recommended)

1. Create a new **Public** repository on GitHub (for example, `PlayTimeFlix`).
2. Extract `PlayTimeFlix-GitHub.zip`, open a terminal inside the `PlayTimeFlix-GitHub` folder, and push:

```bash
git init
git branch -M main
git add -A
git commit -m "Initial commit: PlayTime Flix Cloudstream provider"
git remote add origin https://github.com/<YOUR_USERNAME>/<YOUR_REPO>.git
git push -u origin main
```

3. Open the **Actions** tab on your GitHub repository and wait ~1–2 minutes for **Build Cloudstream Plugin** to turn green.
   - *(If Actions are disabled on a brand-new account, click **Enable Actions** in the Actions tab and press **Run workflow**.)*

### Option B — Upload via GitHub Web Interface

1. Create a new **Public** repository on GitHub and click **uploading an existing file**.
2. Drag and drop **all contents** inside `PlayTimeFlix-GitHub/` (make sure hidden folders are visible so `.github/workflows/build.yml` and `.gitignore` are included) and click **Commit changes**.
3. Wait for the **Actions** build to finish.

---

## Adding to Cloudstream

Once the GitHub Actions workflow finishes, add **either** of these URLs in **Cloudstream → Settings → Extensions → Add Repository**:

```text
https://raw.githubusercontent.com/<YOUR_USERNAME>/<YOUR_REPO>/builds/repo.json
```

*(Direct plugin list URL also works:)*
```text
https://raw.githubusercontent.com/<YOUR_USERNAME>/<YOUR_REPO>/builds/plugins.json
```

> **Note:** Make sure your repository is **Public** so Cloudstream can fetch `repo.json`, `plugins.json`, and `PlayTimeFlixProvider.cs3` from `raw.githubusercontent.com`. Also ensure you are connected to a network/ISP that can reach `http://flix.playtimebd.live`.

### Instant Offline Sideload (Optional)

A pre-compiled plugin binary is also bundled at `prebuilt/PlayTimeFlixProvider.cs3` if you want to copy it directly onto an Android phone or Android TV without waiting for GitHub Actions.

---

## Local Build & Test Commands

Requires **JDK 17** and **Android SDK (API 35)**:

```bash
# Run unit tests and build .cs3 + plugins.json
./gradlew testDebugUnitTest make makePluginsJson

# Deploy over ADB to a connected Android device/TV
./gradlew PlayTimeFlixProvider:deployWithAdb
```
