# Security Policy

## Scope

This repository is a **synthetic-data demo / reference implementation** for an enterprise operations platform.
The demo accounts (`demo_*`, password `demo-only`) and Compose default passwords are for local use only and are
not production credentials.

## Reporting a vulnerability

Please do **not** open a public issue containing exploit details, credentials, or personal data.
Use GitHub's private vulnerability reporting for this repository (Security → Report a vulnerability), or contact
the maintainer privately. Include:

- affected commit / component,
- reproduction steps or a minimal proof of concept,
- impact assessment and any suggested fix.

Secrets accidentally committed to a fork should be rotated immediately; rotating the credential is more important
than deleting the commit.

## Hardening checklist for deployments

- Replace all demo/default passwords and disable demo accounts.
- Enable HTTPS, secure session cookies, and restrict CORS origins.
- Use a dedicated least-privilege MySQL user; never expose MySQL/Redis publicly.
- Set `Idempotency-Key` enforcement and rate limits for your traffic profile.
- Keep model/provider API keys in environment variables; never commit `.env`.
