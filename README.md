# ADHD Daily Living Schedule

A mobile-first, self-hosted interactive hourly daily living schedule designed for ADHD daily routines (non-working / home life), with live alerts, micro-steps, a task timer, brain dump parking lot, and one-tap `.ics` calendar export for lock-screen phone notifications.

## Deploy in Portainer

1. Open **Portainer** → **Stacks** → **Add stack**.
2. Name the stack `adhd-daily-schedule`.
3. Select **Repository** as the build method.
4. Paste this repository's HTTPS URL.
5. Leave **Compose path** as `docker-compose.yml`.
6. Click **Deploy the stack**.
7. Open `http://<your-server-ip>:8085` on your phone or computer.

> **Tip for phone PWA & push alerts:** For **Add to Home Screen** and browser pop-up notifications, expose port `8085` over **HTTPS** (e.g. Nginx Proxy Manager, Caddy, Tailscale Serve, or Cloudflare Tunnel). Even over plain `http://`, in-app alert banners, gentle chimes, and **Phone Calendar (.ics)** export work right away.
