# Security & Public Boundary Policy

This repository (`ywtzdev/taxi-platform`) is the **public architecture, product showcase, and engineering case study** for **Call Me Taxi** and **Mingalarpar Taxi**.

## What is deliberately NOT published here

- Full Android application or backend production source trees (maintained in private repositories).
- Credentials, API keys, FCM service accounts, signing keystores, `.env` files, or certificates.
- Server IP addresses, private hostnames, deployment secrets, or backup/monitoring scripts.
- Customer, driver, or staff personally identifiable information (names, phone numbers, vehicle plates, wallet balances, trip coordinates, or database dumps).

All numbers reported in this repository (latencies, order totals, test counts, parity audits, restore timings) are aggregate operational measurements and identify no individual.

## Platform Security Model

The security architecture of the live platform itself—Argon2id passcode hashing, hashed session tokens, per-session fencing, Cloudflare Authenticated Origin Pulls (mTLS), HMAC-signed cross-company federation, permanent phone-ban registry, and read-only admin SQL roles—is documented in [case-studies/callme/docs/SECURITY_DESIGN.md](case-studies/callme/docs/SECURITY_DESIGN.md).

## Reporting a Concern

If you believe sensitive data was inadvertently included in any public document here, please open a private GitHub Security Advisory on this repository or reach out directly via [cloudbytz.io](https://www.cloudbytz.io). Do not open a public issue.
