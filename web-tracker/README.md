# QuantPulse 24/7 Free Cloud Paper-Tracker

This folder runs **QuantPulse's 4-system scanner (`S1`–`S4`)** in the cloud **every 15 minutes**, keeps a permanent trade log with no 200-trade cap, streams **live crypto spot prices** right in your browser (with live open-trade PnL), and deploys the Black & Gold dashboard directly to **GitHub Pages** — **100% free with no credit card or extra signups**.

It is already wired to live cleanly inside **`askari2222/Quantpulse`** without modifying your Android app or its `main.yml` APK workflow.

> **Important:** This is a **paper-trading tracker** (simulated performance net of fees/slippage). It does **not** place real-money orders or use brokerage/exchange API keys.

---

## Setup for `askari2222/Quantpulse` (3 Quick Steps)

### 1. Push from AI Studio to GitHub
Use AI Studio's **Push to GitHub** button to push this workspace to **`askari2222/Quantpulse`**. This adds:
- `.github/workflows/quantpulse-web-tracker.yml` *(runs every 15 min + deploys dashboard; separate from `main.yml`)*
- `web-tracker/scripts/` *(zero-dependency Node 20 scanner)*
- `web-tracker/docs/` *(Black & Gold web dashboard + `data/state.json`)*

### 2. Enable Permissions & GitHub Pages (One-Time)
1. **Workflow permissions:** Open **Settings → Actions → General → Workflow permissions**, select **Read and write permissions**, and click **Save**.
2. **GitHub Pages:** Open **Settings → Pages → Build and deployment → Source**, and choose **GitHub Actions** (not "Deploy from a branch").

### 3. Run Your First Scan
1. Open the **Actions** tab → **QuantPulse 24/7 Web Tracker** → **Run workflow**.
2. Wait ~1–2 minutes for both **`scan`** and **`deploy`** jobs to turn green.
3. Open your live dashboard:
   **`https://askari2222.github.io/Quantpulse/`**

On your phone, open that link in Chrome/Safari and tap **Add to Home Screen** so it opens like an app.

---

## Optional: Free Telegram Alerts
1. Message **`@BotFather`** on Telegram → `/newbot` → copy your **Bot Token**.
2. Message **`@userinfobot`** to get your numeric **Chat ID**.
3. In GitHub, open **Settings → Secrets and variables → Actions → New repository secret**, and add:
   - `TELEGRAM_BOT_TOKEN`
   - `TELEGRAM_CHAT_ID`

*(Never paste tokens into any file.)*

---

## Quick Settings
- **Toggle S2 Inversion:** Open `web-tracker/scripts/scan.mjs` and change `INVERT_S2 = true;` to `false` if you want raw S2 signals again.
- **Add/remove symbols:** Edit `CRYPTO_PAIRS` or `STOCK_PAIRS` in `web-tracker/scripts/scan.mjs`.
- **Change scan frequency:** Edit `'7,22,37,52 * * * *'` in `.github/workflows/quantpulse-web-tracker.yml` (off-peak minutes avoid queue drops).
- **If GitHub's free schedule ever skips runs:** GitHub's built-in cron can delay or skip runs under load. You can trigger the same workflow on exact 15-minute intervals for free using [cron-job.org](https://cron-job.org) (POST to GitHub's `workflow_dispatch` endpoint with a fine-grained token scoped only to **Actions: Read & write** on this repo).
- **Note on future AI Studio pushes:** Since GitHub Actions saves live trade history into `web-tracker/docs/data/state.json` on GitHub, be careful not to overwrite that file when pushing future changes from AI Studio.
